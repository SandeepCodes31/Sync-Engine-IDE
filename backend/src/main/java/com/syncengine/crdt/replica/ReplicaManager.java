package com.syncengine.crdt.replica;

import com.syncengine.crdt.model.ElementId;
import com.syncengine.crdt.model.ReplicaStateSnapshot;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Tracks a replica's Lamport logical counter, deduplication log of applied operation IDs,
 * and per-replica maximum observed counter (version vector) for a single document.
 */
public final class ReplicaManager {

	private final String documentId;
	private final String replicaId;
	private long localCounter;
	private final Set<String> appliedOperationIds;
	private final Map<String, Long> versionVector;

	public ReplicaManager(String documentId, String replicaId) {
		if (documentId == null || documentId.isBlank()) {
			throw new IllegalArgumentException("documentId must not be blank");
		}
		if (replicaId == null || replicaId.isBlank()) {
			throw new IllegalArgumentException("replicaId must not be blank");
		}
		if (replicaId.length() > ElementId.MAX_REPLICA_ID_LENGTH) {
			throw new IllegalArgumentException(
					"replicaId exceeds max length of " + ElementId.MAX_REPLICA_ID_LENGTH);
		}
		this.documentId = documentId;
		this.replicaId = replicaId;
		this.localCounter = 0L;
		this.appliedOperationIds = new HashSet<>();
		this.versionVector = new HashMap<>();
		this.versionVector.put(replicaId, 0L);
	}

	private ReplicaManager(
			String documentId,
			String replicaId,
			long localCounter,
			Set<String> appliedOperationIds,
			Map<String, Long> versionVector) {
		this.documentId = documentId;
		this.replicaId = replicaId;
		this.localCounter = localCounter;
		this.appliedOperationIds = new HashSet<>(appliedOperationIds);
		this.versionVector = new HashMap<>(versionVector);
		this.versionVector.putIfAbsent(replicaId, localCounter);
	}

	public static ReplicaManager restore(
			String documentId,
			String replicaId,
			long localCounter,
			Set<String> appliedOperationIds,
			Map<String, Long> versionVector) {
		if (localCounter < 0) {
			throw new IllegalArgumentException("localCounter must be non-negative");
		}
		Objects.requireNonNull(appliedOperationIds, "appliedOperationIds must not be null");
		Objects.requireNonNull(versionVector, "versionVector must not be null");
		return new ReplicaManager(documentId, replicaId, localCounter, appliedOperationIds, versionVector);
	}

	public String getDocumentId() {
		return documentId;
	}

	public String getReplicaId() {
		return replicaId;
	}

	public long getLocalCounter() {
		return localCounter;
	}

	/**
	 * Allocates the next strictly increasing Lamport {@link ElementId} for a local operation.
	 * If a {@code dependencyFloorCounter} is provided (e.g., predecessor element counter),
	 * guarantees the allocated counter strictly exceeds it.
	 */
	public ElementId nextElementId(long dependencyFloorCounter) {
		if (localCounter == Long.MAX_VALUE || dependencyFloorCounter == Long.MAX_VALUE) {
			throw new IllegalStateException("Logical clock counter overflow");
		}
		localCounter = Math.max(localCounter, dependencyFloorCounter) + 1L;
		recordVersionVector(replicaId, localCounter);
		return new ElementId(localCounter, replicaId);
	}

	public String createOperationId(ElementId clockId) {
		return clockId.getReplicaId() + ":" + clockId.getCounter();
	}

	public boolean isApplied(String operationId) {
		return appliedOperationIds.contains(operationId);
	}

	public void markApplied(String operationId, ElementId opClockId) {
		appliedOperationIds.add(operationId);
		if (opClockId.getCounter() > localCounter) {
			localCounter = opClockId.getCounter();
		}
		recordVersionVector(opClockId.getReplicaId(), opClockId.getCounter());
		recordVersionVector(replicaId, localCounter);
	}

	private void recordVersionVector(String sourceReplicaId, long counter) {
		versionVector.merge(sourceReplicaId, counter, Math::max);
	}

	public Set<String> getAppliedOperationIdsSnapshot() {
		return Collections.unmodifiableSet(new HashSet<>(appliedOperationIds));
	}

	public Map<String, Long> getVersionVectorSnapshot() {
		return Collections.unmodifiableMap(new HashMap<>(versionVector));
	}

	public ReplicaStateSnapshot snapshot() {
		return new ReplicaStateSnapshot(
				documentId,
				replicaId,
				localCounter,
				getVersionVectorSnapshot(),
				appliedOperationIds.size());
	}
}
