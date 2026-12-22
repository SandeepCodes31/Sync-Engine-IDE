package com.syncengine.crdt.model;

import java.util.Map;

/**
 * Read-only snapshot of a replica's logical clock and causal progress vector.
 */
public record ReplicaStateSnapshot(
		String documentId,
		String replicaId,
		long localCounter,
		Map<String, Long> versionVector,
		int appliedOperationCount) {
}
