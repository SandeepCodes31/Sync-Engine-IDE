package com.syncengine.crdt.service;

import com.syncengine.crdt.model.CrdtElement;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.OperationApplyResult;
import com.syncengine.crdt.model.ReplicaStateSnapshot;
import com.syncengine.crdt.serializer.DocumentSerializer;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * Public facade for Sync Engine's custom RGA (Replicated Growable Array) CRDT engine.
 *
 * <p>Manages isolated in-memory {@link CrdtDocumentSession} instances by {@code documentId}.
 * Deliberately decoupled from WebSocket transport (Phase 9) and MongoDB CRDT persistence (Phase 13)
 * so the sequence CRDT core remains pure, deterministic, and independently verifiable.
 */
@Service
public class CustomCrdtEngineService {

	private final Map<String, CrdtDocumentSession> documents = new ConcurrentHashMap<>();
	private final DocumentSerializer serializer;

	public CustomCrdtEngineService(DocumentSerializer serializer) {
		this.serializer = Objects.requireNonNull(serializer, "serializer must not be null");
	}

	public CrdtDocumentSession createDocument(String documentId, String replicaId) {
		CrdtDocumentSession session = CrdtDocumentSession.create(documentId, replicaId);
		CrdtDocumentSession existing = documents.putIfAbsent(documentId, session);
		if (existing != null) {
			throw new IllegalStateException("CRDT document already exists: " + documentId);
		}
		return session;
	}

	public CrdtDocumentSession getOrCreateDocument(String documentId, String replicaId) {
		return documents.computeIfAbsent(
				documentId,
				id -> CrdtDocumentSession.create(id, replicaId));
	}

	public boolean hasDocument(String documentId) {
		return documentId != null && documents.containsKey(documentId);
	}

	public void removeDocument(String documentId) {
		if (documentId != null) {
			documents.remove(documentId);
		}
	}

	public List<CrdtOperation> insert(String documentId, int visibleIndex, String text) {
		return requireSession(documentId).insert(visibleIndex, text);
	}

	public List<CrdtOperation> delete(String documentId, int visibleIndex, int length) {
		return requireSession(documentId).delete(visibleIndex, length);
	}

	public OperationApplyResult applyOperation(CrdtOperation operation) {
		Objects.requireNonNull(operation, "operation must not be null");
		return requireSession(operation.documentId()).applyOperation(operation);
	}

	public List<OperationApplyResult> applyOperations(List<CrdtOperation> operations) {
		if (operations == null || operations.isEmpty()) {
			return List.of();
		}
		List<OperationApplyResult> results = new java.util.ArrayList<>(operations.size());
		for (CrdtOperation op : operations) {
			if (op == null) {
				results.add(OperationApplyResult.rejected(null, "Operation must not be null"));
				continue;
			}
			CrdtDocumentSession session = documents.get(op.documentId());
			if (session == null) {
				results.add(OperationApplyResult.rejected(
						op.operationId(), "Unknown CRDT document: " + op.documentId()));
				continue;
			}
			results.add(session.applyOperation(op));
		}
		return List.copyOf(results);
	}

	public String getVisibleText(String documentId) {
		return requireSession(documentId).getVisibleText();
	}

	public int getVisibleLength(String documentId) {
		return requireSession(documentId).getVisibleLength();
	}

	public int getTotalElementCount(String documentId) {
		return requireSession(documentId).getTotalElementCount();
	}

	public List<CrdtElement> getDocumentState(String documentId) {
		return requireSession(documentId).getDocumentState();
	}

	public List<CrdtOperation> getPendingOperations(String documentId) {
		return requireSession(documentId).getPendingOperations();
	}

	public ReplicaStateSnapshot getReplicaState(String documentId) {
		return requireSession(documentId).getReplicaState();
	}

	public String exportDocument(String documentId) {
		CrdtDocumentSession session = requireSession(documentId);
		synchronized (session) {
			return serializer.exportJson(session);
		}
	}

	public CrdtDocumentSession importDocument(String serializedJson) {
		CrdtDocumentSession imported = serializer.importJson(serializedJson);
		documents.put(imported.document().getDocumentId(), imported);
		return imported;
	}

	private CrdtDocumentSession requireSession(String documentId) {
		if (documentId == null || documentId.isBlank()) {
			throw new IllegalArgumentException("documentId must not be blank");
		}
		CrdtDocumentSession session = documents.get(documentId);
		if (session == null) {
			throw new IllegalArgumentException("CRDT document not found: " + documentId);
		}
		return session;
	}
}
