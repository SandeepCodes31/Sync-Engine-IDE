package com.syncengine.collaboration.service;

import com.syncengine.activity.service.WorkspaceActivityService;
import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.collaboration.model.DocumentKey;
import com.syncengine.collaboration.persistence.service.RgaAsyncPersistenceCoordinator;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService.PersistenceOutcome;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService.RecoveredDocumentState;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService.SnapshotCapture;
import com.syncengine.collaboration.session.CollaborativeDocumentSession;
import com.syncengine.collaboration.session.CollaborativeDocumentSession.BatchOperationApplicationOutcome;
import com.syncengine.collaboration.session.CollaborativeDocumentSession.OperationApplicationOutcome;
import com.syncengine.collaboration.session.CollaborativeDocumentSession.RestorationOutcome;
import com.syncengine.collaboration.session.CollaborativeDocumentSession.SyncSnapshotData;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.OperationStatus;
import com.syncengine.crdt.serializer.DocumentSerializer;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.redis.event.DistributedEventEnvelope;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.publisher.RedisEventPublisher;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.revision.service.DocumentRevisionService;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.protocol.WsPayloads.DocumentOperationPayload;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.service.WebSocketMessageSender;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Manages active collaborative document sessions on top of Phase 8's RGA engine,
 * Phase 9's {@link RoomManager}, and Phase 13's {@link RgaPersistenceService}.
 */
@Service
public class DocumentCollaborationManager {

	private final Map<String, CollaborativeDocumentSession> sessionsByKey = new ConcurrentHashMap<>();
	private final Map<String, Set<String>> documentKeysByConnection = new ConcurrentHashMap<>();

	private final RoomManager roomManager;
	private final WorkspaceFileRepository workspaceFileRepository;
	private final DocumentSerializer documentSerializer;
	private ObjectProvider<WebSocketMessageSender> messageSenderProvider;
	private ObjectProvider<ObjectMapper> objectMapperProvider;
	private ObjectProvider<RgaPersistenceService> persistenceServiceProvider;
	private ObjectProvider<RgaAsyncPersistenceCoordinator> asyncPersistenceProvider;
	private ObjectProvider<DocumentRevisionService> revisionServiceProvider;
	private ObjectProvider<RedisEventPublisher> redisEventPublisherProvider;
	private ObjectProvider<SyncPerformanceMetrics> syncPerformanceMetricsProvider;
	private ObjectProvider<WorkspaceActivityService> activityServiceProvider;

	public DocumentCollaborationManager(
			RoomManager roomManager,
			WorkspaceFileRepository workspaceFileRepository,
			DocumentSerializer documentSerializer) {
		this.roomManager = roomManager;
		this.workspaceFileRepository = workspaceFileRepository;
		this.documentSerializer = documentSerializer;
	}

	@Autowired(required = false)
	public void setMessageSenderProvider(ObjectProvider<WebSocketMessageSender> messageSenderProvider) {
		this.messageSenderProvider = messageSenderProvider;
	}

	@Autowired(required = false)
	public void setObjectMapperProvider(ObjectProvider<ObjectMapper> objectMapperProvider) {
		this.objectMapperProvider = objectMapperProvider;
	}

	@Autowired(required = false)
	public void setPersistenceServiceProvider(ObjectProvider<RgaPersistenceService> persistenceServiceProvider) {
		this.persistenceServiceProvider = persistenceServiceProvider;
	}

	@Autowired(required = false)
	public void setRevisionServiceProvider(ObjectProvider<DocumentRevisionService> revisionServiceProvider) {
		this.revisionServiceProvider = revisionServiceProvider;
	}

	@Autowired(required = false)
	public void setRedisEventPublisherProvider(ObjectProvider<RedisEventPublisher> redisEventPublisherProvider) {
		this.redisEventPublisherProvider = redisEventPublisherProvider;
	}

	@Autowired(required = false)
	public void setAsyncPersistenceProvider(ObjectProvider<RgaAsyncPersistenceCoordinator> asyncPersistenceProvider) {
		this.asyncPersistenceProvider = asyncPersistenceProvider;
	}

	@Autowired(required = false)
	public void setSyncPerformanceMetricsProvider(ObjectProvider<SyncPerformanceMetrics> provider) {
		this.syncPerformanceMetricsProvider = provider;
	}

	@Autowired(required = false)
	public void setActivityServiceProvider(ObjectProvider<WorkspaceActivityService> provider) {
		this.activityServiceProvider = provider;
	}

	public SyncSnapshotData subscribeAndSync(
			String connectionId,
			String userId,
			String workspaceId,
			String fileId,
			String requestedReplicaId) {
		DocumentKey key = new DocumentKey(workspaceId, fileId);
		requireRoomMembership(connectionId, workspaceId);

		WorkspaceFile file = requireAuthorizedFile(workspaceId, fileId);
		RgaPersistenceService persistence = resolvePersistenceService();
		CollaborativeDocumentSession session = sessionsByKey.computeIfAbsent(
				key.asKey(),
				ignored -> createInitialOrRecoveredSession(key, file, persistence));

		// Server binds replica identity strictly to connectionId or verified user-scoped offline prefix
		String boundReplicaId = resolveSafeReplicaId(connectionId, userId, requestedReplicaId);
		documentKeysByConnection
				.computeIfAbsent(connectionId, ignored -> ConcurrentHashMap.newKeySet())
				.add(key.asKey());

		return session.registerParticipant(connectionId, boundReplicaId);
	}

	public AsyncBatchContext applyClientOperationsForAsyncPersistence(
			String connectionId,
			String userId,
			String workspaceId,
			String fileId,
			List<CrdtOperation> operations) {
		Objects.requireNonNull(operations, "operations must not be null");
		DocumentKey key = new DocumentKey(workspaceId, fileId);
		requireRoomMembership(connectionId, workspaceId);

		CollaborativeDocumentSession session = sessionsByKey.get(key.asKey());
		if (session == null) {
			throw new WebSocketProtocolException(
					"DOCUMENT_NOT_INITIALIZED",
					"Open and synchronize the document before submitting operations",
					true,
					true);
		}
		long startedNanos = System.nanoTime();
		BatchOperationApplicationOutcome outcome =
				session.applyClientOperationBatch(connectionId, userId, operations);
		SyncPerformanceMetrics metrics =
				syncPerformanceMetricsProvider != null ? syncPerformanceMetricsProvider.getIfAvailable() : null;
		if (metrics != null) {
			metrics.recordCrdtProcessNanos(System.nanoTime() - startedNanos, operations.size());
		}
		return new AsyncBatchContext(outcome, session::captureSnapshot, session::getVisibleText);
	}

	public void enqueueAsyncPersistence(
			String workspaceId,
			String fileId,
			List<CrdtOperation> operations,
			Supplier<SnapshotCapture> snapshotSupplier,
			Supplier<String> visibleTextSupplier,
			String userId,
			String connectionId,
			Consumer<PersistenceOutcome> onComplete) {
		if (operations == null || operations.isEmpty()) {
			onComplete.accept(PersistenceOutcome.noOp());
			return;
		}
		RgaAsyncPersistenceCoordinator coordinator =
				asyncPersistenceProvider != null ? asyncPersistenceProvider.getIfAvailable() : null;
		if (coordinator != null) {
			coordinator.enqueueBatch(
					workspaceId,
					fileId,
					operations,
					snapshotSupplier,
					visibleTextSupplier,
					userId,
					connectionId,
					onComplete);
			return;
		}

		// Direct synchronous fallback for standalone unit tests without async coordinator bean
		RgaPersistenceService persistence = resolvePersistenceService();
		if (persistence == null) {
			onComplete.accept(PersistenceOutcome.noOp());
			return;
		}
		PersistenceOutcome persisted = persistence.persistAcceptedOperations(
				workspaceId,
				fileId,
				operations,
				snapshotSupplier,
				userId,
				connectionId);
		if (persisted.durable() && persisted.newlyPersistedCount() > 0) {
			if (revisionServiceProvider != null) {
				revisionServiceProvider.ifAvailable(rev -> rev.onPersistedOperations(
						workspaceId,
						fileId,
						userId,
						persisted.newlyPersistedCount(),
						persisted.latestPersistedSequence(),
						persisted.snapshotVersion(),
						visibleTextSupplier));
			}
			if (activityServiceProvider != null) {
				activityServiceProvider.ifAvailable(act -> act.recordPersistedDocumentEdits(
						workspaceId,
						fileId,
						userId,
						persisted.newlyPersistedCount()));
			}
		}
		onComplete.accept(persisted);
	}

	public record AsyncBatchContext(
			BatchOperationApplicationOutcome outcome,
			Supplier<SnapshotCapture> snapshotSupplier,
			Supplier<String> visibleTextSupplier) {
	}

	public OperationApplicationOutcome processClientOperation(
			String connectionId,
			String workspaceId,
			String fileId,
			CrdtOperation operation) {
		return processClientOperation(connectionId, null, workspaceId, fileId, operation);
	}

	public OperationApplicationOutcome processClientOperation(
			String connectionId,
			String userId,
			String workspaceId,
			String fileId,
			CrdtOperation operation) {
		Objects.requireNonNull(operation, "operation must not be null");
		DocumentKey key = new DocumentKey(workspaceId, fileId);
		requireRoomMembership(connectionId, workspaceId);

		CollaborativeDocumentSession session = sessionsByKey.get(key.asKey());
		if (session == null) {
			throw new WebSocketProtocolException(
					"DOCUMENT_NOT_INITIALIZED",
					"Open and synchronize the document before submitting operations",
					true,
					true);
		}
		OperationApplicationOutcome outcome = session.applyClientOperation(connectionId, userId, operation);

		RgaPersistenceService persistence = resolvePersistenceService();
		if (persistence != null
				&& outcome.status() == OperationStatus.APPLIED
				&& !outcome.appliedOperations().isEmpty()) {
			PersistenceOutcome persisted = persistence.persistAcceptedOperations(
					workspaceId,
					fileId,
					outcome.appliedOperations(),
					session::captureSnapshot,
					userId,
					connectionId);
			if (persisted.durable() && persisted.newlyPersistedCount() > 0) {
				if (revisionServiceProvider != null) {
					revisionServiceProvider.ifAvailable(rev -> rev.onPersistedOperations(
							workspaceId,
							fileId,
							userId,
							persisted.newlyPersistedCount(),
							persisted.latestPersistedSequence(),
							persisted.snapshotVersion(),
							session::getVisibleText));
				}
				if (activityServiceProvider != null) {
					activityServiceProvider.ifAvailable(act -> act.recordPersistedDocumentEdits(
							workspaceId,
							fileId,
							userId,
							persisted.newlyPersistedCount()));
				}
			}
			return new OperationApplicationOutcome(
					outcome.status(),
					outcome.appliedOperations(),
					outcome.serverSequence(),
					outcome.targetConnectionIds(),
					outcome.cascadedCount(),
					persisted.durable(),
					persisted.snapshotVersion(),
					persisted.errorMessage());
		}

		return outcome;
	}

	private CollaborativeDocumentSession createInitialOrRecoveredSession(
			DocumentKey key,
			WorkspaceFile file,
			RgaPersistenceService persistence) {
		if (persistence != null) {
			RecoveredDocumentState recovered = persistence.recoverDocumentSession(file);
			return new CollaborativeDocumentSession(
					key,
					recovered.crdtSession(),
					recovered.serverSequence(),
					recovered.fileRevision(),
					documentSerializer);
		}
		return new CollaborativeDocumentSession(
				key,
				file.getContent(),
				file.getRevision(),
				documentSerializer);
	}

	private RgaPersistenceService resolvePersistenceService() {
		return persistenceServiceProvider != null ? persistenceServiceProvider.getIfAvailable() : null;
	}

	/**
	 * Applies a CRDT operation received from a peer backend instance over Redis Pub/Sub
	 * and delivers any newly applied/cascaded operations to local document subscribers.
	 */
	public void handleDistributedOperation(DistributedEventEnvelope envelope) {
		if (envelope == null || envelope.roomId() == null || envelope.documentId() == null) {
			return;
		}
		DocumentKey key = new DocumentKey(envelope.roomId(), envelope.documentId());
		CollaborativeDocumentSession session = sessionsByKey.get(key.asKey());
		if (session == null) {
			return;
		}

		ObjectMapper mapper = objectMapperProvider != null ? objectMapperProvider.getIfAvailable() : null;
		WebSocketMessageSender sender = messageSenderProvider != null ? messageSenderProvider.getIfAvailable() : null;
		Object rawOps = envelope.payload().get("operations");
		Object rawOp = envelope.payload().get("operation");
		if (mapper == null || (rawOp == null && rawOps == null)) {
			return;
		}

		List<CrdtOperation> incomingOps = new ArrayList<>();
		if (rawOps instanceof List<?> rawList) {
			for (Object item : rawList) {
				CrdtOperation converted = mapper.convertValue(item, CrdtOperation.class);
				if (converted != null && key.fileId().equals(converted.documentId())) {
					incomingOps.add(converted);
				}
			}
		} else if (rawOp != null) {
			CrdtOperation operation = mapper.convertValue(rawOp, CrdtOperation.class);
			if (operation != null && key.fileId().equals(operation.documentId())) {
				incomingOps.add(operation);
			}
		}
		if (incomingOps.isEmpty()) {
			return;
		}

		List<CrdtOperation> allApplied = new ArrayList<>(incomingOps.size());
		long latestSeq = session.getServerSequence();
		Set<String> localTargets = Set.of();
		for (CrdtOperation operation : incomingOps) {
			OperationApplicationOutcome outcome = session.applyRemoteInstanceOperation(operation);
			if (outcome.status() == OperationStatus.APPLIED && !outcome.appliedOperations().isEmpty()) {
				allApplied.addAll(outcome.appliedOperations());
				latestSeq = Math.max(latestSeq, outcome.serverSequence());
				localTargets = outcome.targetConnectionIds();
			}
		}
		if (allApplied.isEmpty() || sender == null) {
			return;
		}

		for (CrdtOperation appliedOp : allApplied) {
			String originConnectionId = appliedOp.elementId().getReplicaId();
			WsEnvelope outbound = sender.createEnvelope(
					WsMessageType.DOCUMENT_OPERATION,
					envelope.roomId(),
					envelope.eventId(),
					new DocumentOperationPayload(
							key.fileId(),
							appliedOp.operationId(),
							appliedOp.type().name(),
							appliedOp,
							originConnectionId,
							envelope.userId(),
							latestSeq));
			for (String localTargetId : localTargets) {
				sender.sendToConnectionId(localTargetId, outbound);
			}
		}
	}

	public void unsubscribeDocument(String connectionId, String workspaceId, String fileId) {
		DocumentKey key = new DocumentKey(workspaceId, fileId);
		String keyStr = key.asKey();
		CollaborativeDocumentSession session = sessionsByKey.get(keyStr);
		if (session != null) {
			session.removeParticipant(connectionId);
		}
		Set<String> connDocs = documentKeysByConnection.get(connectionId);
		if (connDocs != null) {
			connDocs.remove(keyStr);
			if (connDocs.isEmpty()) {
				documentKeysByConnection.remove(connectionId, connDocs);
			}
		}
	}

	public void removeConnectionFromAllDocuments(String connectionId) {
		if (connectionId == null) {
			return;
		}
		Set<String> keys = documentKeysByConnection.remove(connectionId);
		if (keys == null || keys.isEmpty()) {
			return;
		}
		for (String key : keys) {
			CollaborativeDocumentSession session = sessionsByKey.get(key);
			if (session != null) {
				session.removeParticipant(connectionId);
			}
		}
	}

	public void removeConnectionFromWorkspace(String connectionId, String workspaceId) {
		if (connectionId == null || workspaceId == null) {
			return;
		}
		Set<String> keys = documentKeysByConnection.get(connectionId);
		if (keys == null || keys.isEmpty()) {
			return;
		}
		String prefix = workspaceId + ":";
		keys.removeIf(key -> {
			if (!key.startsWith(prefix)) {
				return false;
			}
			CollaborativeDocumentSession session = sessionsByKey.get(key);
			if (session != null) {
				session.removeParticipant(connectionId);
			}
			return true;
		});
		if (keys.isEmpty()) {
			documentKeysByConnection.remove(connectionId, keys);
		}
	}

	public void evictDocumentSession(String workspaceId, String fileId) {
		String keyStr = workspaceId + ":" + fileId;
		CollaborativeDocumentSession removed = sessionsByKey.remove(keyStr);
		if (removed != null) {
			documentKeysByConnection.values().forEach(set -> set.remove(keyStr));
		}
	}

	public void evictWorkspaceSessions(String workspaceId) {
		String prefix = workspaceId + ":";
		sessionsByKey.keySet().removeIf(k -> k.startsWith(prefix));
		documentKeysByConnection.values().forEach(set -> set.removeIf(k -> k.startsWith(prefix)));
	}

	public Optional<String> getAuthoritativeVisibleText(String workspaceId, String fileId) {
		CollaborativeDocumentSession session = sessionsByKey.get(workspaceId + ":" + fileId);
		return session != null ? Optional.of(session.getVisibleText()) : Optional.empty();
	}

	public Optional<Long> getAuthoritativeServerSequence(String workspaceId, String fileId) {
		CollaborativeDocumentSession session = sessionsByKey.get(workspaceId + ":" + fileId);
		return session != null ? Optional.of(session.getServerSequence()) : Optional.empty();
	}

	public ServerRestorationResult restoreDocumentContent(
			WorkspaceFile file,
			String targetContent,
			String actorUserId) {
		Objects.requireNonNull(file, "file must not be null");
		if (asyncPersistenceProvider != null) {
			asyncPersistenceProvider.ifAvailable(coord -> coord.flushDocument(file.getWorkspaceId(), file.getId(), 5_000L));
		}
		DocumentKey key = new DocumentKey(file.getWorkspaceId(), file.getId());
		RgaPersistenceService persistence = resolvePersistenceService();
		CollaborativeDocumentSession session = sessionsByKey.computeIfAbsent(
				key.asKey(),
				ignored -> createInitialOrRecoveredSession(key, file, persistence));

		String preRestoreSnapshotJson = session.captureSnapshot().snapshotJson();
		long preRestoreSeq = session.getServerSequence();

		RestorationOutcome restoration = session.applyServerRestoration(targetContent);
		long persistedSnapVersion = 0L;
		long resultingSequence = restoration.serverSequence();

		if (persistence != null && !restoration.operations().isEmpty()) {
			PersistenceOutcome outcome = persistence.persistAcceptedOperations(
					file.getWorkspaceId(),
					file.getId(),
					restoration.operations(),
					session::captureSnapshot,
					actorUserId,
					"server-restore-" + file.getId());
			if (!outcome.durable()) {
				session.replaceCrdtStateForRollback(preRestoreSnapshotJson, preRestoreSeq);
				throw new DataAccessResourceFailureException(
						"Failed to durably persist restored document state: " + outcome.errorMessage());
			}
			persistedSnapVersion = outcome.snapshotVersion();
			resultingSequence = Math.max(resultingSequence, outcome.latestPersistedSequence());
		}

		return new ServerRestorationResult(
				restoration.operations(),
				resultingSequence,
				persistedSnapVersion,
				restoration.resultingVisibleText());
	}

	public void broadcastServerRestoration(
			String workspaceId,
			String fileId,
			String actorUserId,
			List<CrdtOperation> operations,
			long serverSequence) {
		if (operations == null || operations.isEmpty()) {
			return;
		}
		String keyStr = new DocumentKey(workspaceId, fileId).asKey();
		CollaborativeDocumentSession session = sessionsByKey.get(keyStr);
		WebSocketMessageSender sender = messageSenderProvider != null ? messageSenderProvider.getIfAvailable() : null;
		String originConnectionId = "server-restore-" + fileId;

		Set<String> localTargets = session != null ? session.getAllParticipantConnectionIds() : Set.of();
		for (CrdtOperation op : operations) {
			if (sender != null && !localTargets.isEmpty()) {
				WsEnvelope outbound = sender.createEnvelope(
						WsMessageType.DOCUMENT_OPERATION,
						workspaceId,
						null,
						new DocumentOperationPayload(
								fileId,
								op.operationId(),
								op.type().name(),
								op,
								originConnectionId,
								actorUserId,
								serverSequence));
				for (String targetConnId : localTargets) {
					sender.sendToConnectionId(targetConnId, outbound);
				}
			}
			if (redisEventPublisherProvider != null) {
				redisEventPublisherProvider.ifAvailable(publisher -> publisher.publish(
						DistributedEventType.CRDT_OPERATION,
						workspaceId,
						fileId,
						actorUserId,
						originConnectionId,
						Map.of(
								"documentId", fileId,
								"operationId", op.operationId(),
								"operationType", op.type().name(),
								"operation", op,
								"senderConnectionId", originConnectionId,
								"senderUserId", actorUserId != null ? actorUserId : "system",
								"serverSequence", serverSequence)));
			}
		}
	}

	public record ServerRestorationResult(
			List<CrdtOperation> generatedOperations,
			long serverSequence,
			long snapshotVersion,
			String resultingText) {
	}

	public void notifyFileRevisionSaved(String workspaceId, String fileId, long revision) {
		CollaborativeDocumentSession session = sessionsByKey.get(workspaceId + ":" + fileId);
		if (session != null) {
			session.updateFileRevision(revision);
		}
	}

	public int getActiveSessionCount() {
		return sessionsByKey.size();
	}

	public void requireRoomMembership(String connectionId, String workspaceId) {
		if (!roomManager.isConnectionInRoom(connectionId, workspaceId)) {
			throw new WebSocketProtocolException(
					"NOT_IN_ROOM",
					"Join workspace room before synchronizing documents",
					true,
					true);
		}
	}

	private WorkspaceFile requireAuthorizedFile(String workspaceId, String fileId) {
		WorkspaceFile file = workspaceFileRepository.findByIdAndWorkspaceId(fileId, workspaceId)
				.orElseThrow(() -> new WebSocketProtocolException(
						"DOCUMENT_NOT_FOUND",
						"Requested file was not found in workspace",
						false,
						true));
		if (file.getType() != WorkspaceFileType.FILE) {
			throw new WebSocketProtocolException(
					"INVALID_DOCUMENT_TYPE",
					"Folders cannot be opened as collaborative documents",
					false,
					true);
		}
		return file;
	}

	private static final Pattern USER_REPLICA_PATTERN =
			Pattern.compile("^u-[a-zA-Z0-9_-]+-[a-zA-Z0-9_-]{4,64}$");

	private String resolveSafeReplicaId(String connectionId, String userId, String requestedReplicaId) {
		if (requestedReplicaId != null
				&& userId != null
				&& !userId.isBlank()
				&& requestedReplicaId.startsWith("u-" + userId + "-")
				&& USER_REPLICA_PATTERN.matcher(requestedReplicaId).matches()) {
			return requestedReplicaId;
		}
		if (requestedReplicaId != null && !requestedReplicaId.isBlank()
				&& requestedReplicaId.equals(connectionId)) {
			return requestedReplicaId;
		}
		return connectionId;
	}
}
