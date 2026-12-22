package com.syncengine.collaboration.session;

import com.syncengine.collaboration.model.DocumentKey;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService.SnapshotCapture;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.OperationStatus;
import com.syncengine.crdt.processor.OperationProcessor.ProcessingOutcome;
import com.syncengine.crdt.serializer.DocumentSerializer;
import com.syncengine.crdt.service.CrdtDocumentSession;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Thread-safe per-document collaboration container holding the authoritative in-memory
 * Phase 8 {@link CrdtDocumentSession}, bound participant connection->replica mappings,
 * and monotonic server mutation counter. Synchronized per document so unrelated files
 * never contend on a global lock.
 */
public final class CollaborativeDocumentSession {

	private final DocumentKey key;
	private CrdtDocumentSession crdtSession;
	private final DocumentSerializer serializer;
	private final Map<String, String> subscriberReplicaIds = new LinkedHashMap<>();
	private long serverSequence = 0L;
	private long fileRevision;

	public CollaborativeDocumentSession(
			DocumentKey key,
			String initialContent,
			long fileRevision,
			DocumentSerializer serializer) {
		this.key = key;
		this.serializer = serializer;
		this.fileRevision = fileRevision;
		this.crdtSession = CrdtDocumentSession.create(key.fileId(), "server-" + key.fileId());
		if (initialContent != null && !initialContent.isEmpty()) {
			this.crdtSession.insert(0, initialContent);
			this.serverSequence = this.crdtSession.getTotalElementCount();
		}
	}

	public CollaborativeDocumentSession(
			DocumentKey key,
			CrdtDocumentSession recoveredCrdtSession,
			long initialServerSequence,
			long fileRevision,
			DocumentSerializer serializer) {
		this.key = key;
		this.crdtSession = Objects.requireNonNull(recoveredCrdtSession, "recoveredCrdtSession must not be null");
		this.serializer = serializer;
		this.serverSequence = Math.max(0L, initialServerSequence);
		this.fileRevision = fileRevision;
	}

	public DocumentKey getKey() {
		return key;
	}

	public synchronized SyncSnapshotData registerParticipant(
			String connectionId,
			String assignedReplicaId) {
		subscriberReplicaIds.put(connectionId, assignedReplicaId);
		String snapshotJson = serializer.exportJson(crdtSession);
		return new SyncSnapshotData(
				key.fileId(),
				key.workspaceId(),
				assignedReplicaId,
				snapshotJson,
				serverSequence,
				fileRevision,
				subscriberReplicaIds.size());
	}

	public synchronized boolean isParticipant(String connectionId) {
		return subscriberReplicaIds.containsKey(connectionId);
	}

	public synchronized void removeParticipant(String connectionId) {
		subscriberReplicaIds.remove(connectionId);
	}

	public synchronized int getParticipantCount() {
		return subscriberReplicaIds.size();
	}

	public synchronized Set<String> getOtherParticipantConnectionIds(String excludedConnectionId) {
		return subscriberReplicaIds.keySet().stream()
				.filter(id -> !id.equals(excludedConnectionId))
				.collect(java.util.stream.Collectors.toUnmodifiableSet());
	}

	public synchronized OperationApplicationOutcome applyClientOperation(
			String senderConnectionId,
			CrdtOperation operation) {
		return applyClientOperation(senderConnectionId, null, operation);
	}

	public synchronized OperationApplicationOutcome applyClientOperation(
			String senderConnectionId,
			String authenticatedUserId,
			CrdtOperation operation) {
		validateParticipantAndOperation(senderConnectionId, authenticatedUserId, operation);

		ProcessingOutcome outcome = crdtSession.processor().processWithAppliedOperations(operation);
		OperationStatus status = outcome.result().status();
		if (status == OperationStatus.REJECTED) {
			throw new WebSocketProtocolException(
					"INVALID_CRDT_OPERATION",
					outcome.result().reason(),
					true,
					true);
		}
		if (status == OperationStatus.APPLIED) {
			serverSequence += outcome.appliedOperations().size();
		}
		Set<String> targets = getOtherParticipantConnectionIds(senderConnectionId);
		return new OperationApplicationOutcome(
				status,
				outcome.appliedOperations(),
				serverSequence,
				targets,
				outcome.result().cascadedPendingApplied());
	}

	public synchronized BatchOperationApplicationOutcome applyClientOperationBatch(
			String senderConnectionId,
			String authenticatedUserId,
			List<CrdtOperation> operations) {
		if (operations == null || operations.isEmpty()) {
			return new BatchOperationApplicationOutcome(
					List.of(),
					List.of(),
					List.of(),
					serverSequence,
					getOtherParticipantConnectionIds(senderConnectionId),
					0);
		}
		for (CrdtOperation operation : operations) {
			validateParticipantAndOperation(senderConnectionId, authenticatedUserId, operation);
		}

		List<CrdtOperation> allApplied = new java.util.ArrayList<>(operations.size());
		List<OperationReceipt> nonAppliedReceipts = new java.util.ArrayList<>();
		List<String> primaryAppliedOperationIds = new java.util.ArrayList<>(operations.size());
		int totalCascaded = 0;

		for (CrdtOperation operation : operations) {
			ProcessingOutcome outcome = crdtSession.processor().processWithAppliedOperations(operation);
			OperationStatus status = outcome.result().status();
			if (status == OperationStatus.REJECTED) {
				nonAppliedReceipts.add(new OperationReceipt(
						operation.operationId(),
						OperationStatus.REJECTED,
						serverSequence,
						0,
						outcome.result().reason()));
				continue;
			}
			if (status == OperationStatus.APPLIED) {
				serverSequence += outcome.appliedOperations().size();
				totalCascaded += outcome.result().cascadedPendingApplied();
				allApplied.addAll(outcome.appliedOperations());
				for (CrdtOperation appliedOp : outcome.appliedOperations()) {
					if (appliedOp.operationId().equals(operation.operationId())) {
						primaryAppliedOperationIds.add(appliedOp.operationId());
					}
				}
			} else {
				nonAppliedReceipts.add(new OperationReceipt(
						operation.operationId(),
						status,
						serverSequence,
						outcome.result().cascadedPendingApplied(),
						status == OperationStatus.DUPLICATE_IGNORED
								? "Duplicate operation already recorded"
								: "Buffered awaiting causal predecessor resolution"));
			}
		}

		Set<String> targets = getOtherParticipantConnectionIds(senderConnectionId);
		return new BatchOperationApplicationOutcome(
				primaryAppliedOperationIds,
				allApplied,
				nonAppliedReceipts,
				serverSequence,
				targets,
				totalCascaded);
	}

	private void validateParticipantAndOperation(
			String senderConnectionId,
			String authenticatedUserId,
			CrdtOperation operation) {
		String boundReplicaId = subscriberReplicaIds.get(senderConnectionId);
		if (boundReplicaId == null) {
			throw new WebSocketProtocolException(
					"NOT_SUBSCRIBED_TO_DOCUMENT",
					"Synchronize with the document before sending operations",
					true,
					true);
		}
		if (!operation.documentId().equals(key.fileId())) {
			throw new WebSocketProtocolException(
					"DOCUMENT_ID_MISMATCH",
					"Operation documentId does not match target document",
					false,
					true);
		}
		String opReplicaId = operation.elementId().getReplicaId();
		boolean ownsBoundReplica = opReplicaId.equals(boundReplicaId);
		boolean ownsUserOfflineReplica = authenticatedUserId != null
				&& !authenticatedUserId.isBlank()
				&& opReplicaId.startsWith("u-" + authenticatedUserId + "-");
		if (!ownsBoundReplica && !ownsUserOfflineReplica) {
			throw new WebSocketProtocolException(
					"REPLICA_IDENTITY_MISMATCH",
					"Operation replicaId does not match authenticated connection replica",
					false,
					true);
		}
	}

	/**
	 * Applies a CRDT operation arriving from a peer backend instance over Redis Pub/Sub
	 * using the full Phase 8 RGA processor (idempotent & causal-order safe) and returns
	 * local WebSocket connection IDs subscribed to this document.
	 */
	public synchronized OperationApplicationOutcome applyRemoteInstanceOperation(CrdtOperation operation) {
		if (!operation.documentId().equals(key.fileId())) {
			return new OperationApplicationOutcome(
					OperationStatus.REJECTED,
					List.of(),
					serverSequence,
					Set.of(),
					0);
		}
		ProcessingOutcome outcome = crdtSession.processor().processWithAppliedOperations(operation);
		OperationStatus status = outcome.result().status();
		if (status == OperationStatus.APPLIED) {
			serverSequence += outcome.appliedOperations().size();
		}
		Set<String> localTargets = Set.copyOf(subscriberReplicaIds.keySet());
		return new OperationApplicationOutcome(
				status,
				outcome.appliedOperations(),
				serverSequence,
				localTargets,
				outcome.result().cascadedPendingApplied());
	}

	public synchronized void updateFileRevision(long revision) {
		this.fileRevision = revision;
	}

	public synchronized String getVisibleText() {
		return crdtSession.getVisibleText();
	}

	public synchronized long getServerSequence() {
		return serverSequence;
	}

	public synchronized SnapshotCapture captureSnapshot() {
		return new SnapshotCapture(
				serializer.exportJson(crdtSession),
				crdtSession.getTotalElementCount(),
				crdtSession.getVisibleLength());
	}

	public synchronized Set<String> getAllParticipantConnectionIds() {
		return Set.copyOf(subscriberReplicaIds.keySet());
	}

	public synchronized RestorationOutcome applyServerRestoration(String targetContent) {
		String safeTarget = targetContent != null ? targetContent : "";
		String current = crdtSession.getVisibleText();
		if (current.equals(safeTarget)) {
			return new RestorationOutcome(
					List.of(),
					serverSequence,
					Set.copyOf(subscriberReplicaIds.keySet()),
					current);
		}

		int prefix = 0;
		int maxPrefix = Math.min(current.length(), safeTarget.length());
		while (prefix < maxPrefix && current.charAt(prefix) == safeTarget.charAt(prefix)) {
			prefix++;
		}

		int suffix = 0;
		int maxSuffix = Math.min(current.length() - prefix, safeTarget.length() - prefix);
		while (suffix < maxSuffix
				&& current.charAt(current.length() - 1 - suffix)
						== safeTarget.charAt(safeTarget.length() - 1 - suffix)) {
			suffix++;
		}

		int deleteLen = current.length() - prefix - suffix;
		String insertSlice = safeTarget.substring(prefix, safeTarget.length() - suffix);

		List<CrdtOperation> ops = new java.util.ArrayList<>();
		if (deleteLen > 0) {
			ops.addAll(crdtSession.delete(prefix, deleteLen));
		}
		if (!insertSlice.isEmpty()) {
			ops.addAll(crdtSession.insert(prefix, insertSlice));
		}
		if (!ops.isEmpty()) {
			serverSequence += ops.size();
		}
		return new RestorationOutcome(
				List.copyOf(ops),
				serverSequence,
				Set.copyOf(subscriberReplicaIds.keySet()),
				crdtSession.getVisibleText());
	}

	public synchronized void replaceCrdtStateForRollback(String snapshotJson, long previousSequence) {
		if (snapshotJson != null && !snapshotJson.isBlank()) {
			this.crdtSession = serializer.importJson(snapshotJson);
			this.serverSequence = previousSequence;
		}
	}

	public record RestorationOutcome(
			List<CrdtOperation> operations,
			long serverSequence,
			Set<String> targetConnectionIds,
			String resultingVisibleText) {
	}

	public record SyncSnapshotData(
			String documentId,
			String workspaceId,
			String replicaId,
			String snapshotJson,
			long serverSequence,
			long fileRevision,
			int participantCount) {
	}

	public record OperationReceipt(
			String operationId,
			OperationStatus status,
			long serverSequence,
			int cascadedCount,
			String note) {
	}

	public record BatchOperationApplicationOutcome(
			List<String> primaryAppliedOperationIds,
			List<CrdtOperation> appliedOperations,
			List<OperationReceipt> nonAppliedReceipts,
			long serverSequence,
			Set<String> targetConnectionIds,
			int cascadedCount) {
	}

	public record OperationApplicationOutcome(
			OperationStatus status,
			List<CrdtOperation> appliedOperations,
			long serverSequence,
			Set<String> targetConnectionIds,
			int cascadedCount,
			boolean durablyPersisted,
			long persistedSnapshotVersion,
			String persistenceError) {

		public OperationApplicationOutcome(
				OperationStatus status,
				List<CrdtOperation> appliedOperations,
				long serverSequence,
				Set<String> targetConnectionIds,
				int cascadedCount) {
			this(
					status,
					appliedOperations,
					serverSequence,
					targetConnectionIds,
					cascadedCount,
					status == OperationStatus.APPLIED || status == OperationStatus.DUPLICATE_IGNORED,
					0L,
					null);
		}
	}
}
