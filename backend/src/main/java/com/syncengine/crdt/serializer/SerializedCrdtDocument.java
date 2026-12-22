package com.syncengine.crdt.serializer;

import com.syncengine.crdt.model.CrdtElement;
import com.syncengine.crdt.model.CrdtOperation;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Serializable JSON snapshot of a custom RGA CRDT document, including ordered elements
 * (with tombstones), replica Lamport counter, version vector, applied op log, and pending ops.
 */
public record SerializedCrdtDocument(
		int schemaVersion,
		String documentId,
		String replicaId,
		long localCounter,
		Map<String, Long> versionVector,
		Set<String> appliedOperationIds,
		List<CrdtElement> elements,
		List<CrdtOperation> pendingOperations) {

	public static final int CURRENT_SCHEMA_VERSION = 1;
}
