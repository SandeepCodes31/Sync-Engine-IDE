package com.syncengine.crdt.serializer;

import com.syncengine.crdt.document.CrdtDocument;
import com.syncengine.crdt.model.CrdtElement;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.processor.OperationProcessor;
import com.syncengine.crdt.replica.ReplicaManager;
import com.syncengine.crdt.service.CrdtDocumentSession;
import java.util.Objects;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Serializes and deserializes {@link CrdtDocumentSession} state cleanly to/from JSON,
 * preserving RGA element order, tombstones, causal identifiers, replica counters, and pending queues.
 */
@Component
public final class DocumentSerializer {

	private final ObjectMapper objectMapper;

	public DocumentSerializer(ObjectMapper objectMapper) {
		this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
	}

	public SerializedCrdtDocument toSnapshot(CrdtDocumentSession session) {
		Objects.requireNonNull(session, "session must not be null");
		ReplicaManager replica = session.replicaManager();
		return new SerializedCrdtDocument(
				SerializedCrdtDocument.CURRENT_SCHEMA_VERSION,
				session.document().getDocumentId(),
				replica.getReplicaId(),
				replica.getLocalCounter(),
				replica.getVersionVectorSnapshot(),
				replica.getAppliedOperationIdsSnapshot(),
				session.document().getElementsSnapshot(),
				session.processor().getPendingOperationsSnapshot());
	}

	public String exportJson(CrdtDocumentSession session) {
		try {
			return objectMapper.writeValueAsString(toSnapshot(session));
		} catch (RuntimeException ex) {
			throw new IllegalStateException(
					"Failed to serialize CRDT document " + session.document().getDocumentId(), ex);
		}
	}

	public CrdtDocumentSession importJson(String serializedJson) {
		if (serializedJson == null || serializedJson.isBlank()) {
			throw new IllegalArgumentException("Serialized CRDT payload must not be blank");
		}
		SerializedCrdtDocument snapshot;
		try {
			snapshot = objectMapper.readValue(serializedJson, SerializedCrdtDocument.class);
		} catch (RuntimeException ex) {
			throw new IllegalArgumentException("Invalid serialized CRDT document JSON", ex);
		}
		return fromSnapshot(snapshot);
	}

	public CrdtDocumentSession fromSnapshot(SerializedCrdtDocument snapshot) {
		Objects.requireNonNull(snapshot, "snapshot must not be null");
		if (snapshot.schemaVersion() != SerializedCrdtDocument.CURRENT_SCHEMA_VERSION) {
			throw new IllegalArgumentException(
					"Unsupported serialized CRDT schemaVersion: " + snapshot.schemaVersion());
		}
		if (snapshot.documentId() == null || snapshot.documentId().isBlank()) {
			throw new IllegalArgumentException("Serialized CRDT documentId must not be blank");
		}
		if (snapshot.replicaId() == null || snapshot.replicaId().isBlank()) {
			throw new IllegalArgumentException("Serialized CRDT replicaId must not be blank");
		}

		CrdtDocument document = new CrdtDocument(snapshot.documentId());
		if (snapshot.elements() != null) {
			for (CrdtElement element : snapshot.elements()) {
				document.appendSerializedElement(element);
			}
		}
		document.validateRestoredStructure();

		ReplicaManager replica = ReplicaManager.restore(
				snapshot.documentId(),
				snapshot.replicaId(),
				snapshot.localCounter(),
				snapshot.appliedOperationIds() != null ? snapshot.appliedOperationIds() : java.util.Set.of(),
				snapshot.versionVector() != null ? snapshot.versionVector() : java.util.Map.of());

		OperationProcessor processor = new OperationProcessor(document, replica);
		if (snapshot.pendingOperations() != null && !snapshot.pendingOperations().isEmpty()) {
			for (CrdtOperation pendingOp : snapshot.pendingOperations()) {
				processor.process(pendingOp);
			}
		}
		return new CrdtDocumentSession(document, replica, processor);
	}
}
