package com.syncengine.crdt.service;

import com.syncengine.crdt.document.CrdtDocument;
import com.syncengine.crdt.model.CrdtElement;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.ElementId;
import com.syncengine.crdt.model.OperationApplyResult;
import com.syncengine.crdt.model.ReplicaStateSnapshot;
import com.syncengine.crdt.processor.OperationProcessor;
import com.syncengine.crdt.replica.ReplicaManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Thread-safe per-document wrapper pairing a {@link CrdtDocument}, {@link ReplicaManager},
 * and {@link OperationProcessor}.
 */
public final class CrdtDocumentSession {

	private final CrdtDocument document;
	private final ReplicaManager replicaManager;
	private final OperationProcessor processor;

	public CrdtDocumentSession(
			CrdtDocument document,
			ReplicaManager replicaManager,
			OperationProcessor processor) {
		this.document = Objects.requireNonNull(document, "document must not be null");
		this.replicaManager = Objects.requireNonNull(replicaManager, "replicaManager must not be null");
		this.processor = Objects.requireNonNull(processor, "processor must not be null");
	}

	public static CrdtDocumentSession create(String documentId, String replicaId) {
		CrdtDocument document = new CrdtDocument(documentId);
		ReplicaManager replica = new ReplicaManager(documentId, replicaId);
		OperationProcessor processor = new OperationProcessor(document, replica);
		return new CrdtDocumentSession(document, replica, processor);
	}

	public CrdtDocument document() {
		return document;
	}

	public ReplicaManager replicaManager() {
		return replicaManager;
	}

	public OperationProcessor processor() {
		return processor;
	}

	public synchronized List<CrdtOperation> insert(int visibleIndex, String text) {
		Objects.requireNonNull(text, "Inserted text must not be null");
		if (text.isEmpty()) {
			return List.of();
		}

		ElementId predecessorId = document.findPredecessorIdAtVisibleIndex(visibleIndex);
		List<CrdtOperation> generated = new ArrayList<>(text.length());
		for (int i = 0; i < text.length(); i++) {
			String unit = String.valueOf(text.charAt(i));
			long predCounter = predecessorId != null ? predecessorId.getCounter() : 0L;
			ElementId newId = replicaManager.nextElementId(predCounter);
			String opId = replicaManager.createOperationId(newId);
			CrdtOperation op = CrdtOperation.insert(
					opId,
					document.getDocumentId(),
					newId,
					predecessorId,
					unit);
			processor.process(op);
			generated.add(op);
			predecessorId = newId;
		}
		return List.copyOf(generated);
	}

	public synchronized List<CrdtOperation> delete(int visibleIndex, int length) {
		if (length < 0) {
			throw new IllegalArgumentException("Delete length must be non-negative: " + length);
		}
		if (length == 0) {
			return List.of();
		}

		List<ElementId> targets = document.findVisibleElementIds(visibleIndex, length);
		List<CrdtOperation> generated = new ArrayList<>(targets.size());
		for (ElementId targetId : targets) {
			ElementId clockId = replicaManager.nextElementId(targetId.getCounter());
			String opId = replicaManager.createOperationId(clockId);
			CrdtOperation op = CrdtOperation.delete(
					opId,
					document.getDocumentId(),
					clockId,
					targetId);
			processor.process(op);
			generated.add(op);
		}
		return List.copyOf(generated);
	}

	public synchronized OperationApplyResult applyOperation(CrdtOperation operation) {
		return processor.process(operation);
	}

	public synchronized List<OperationApplyResult> applyOperations(List<CrdtOperation> operations) {
		return processor.processAll(operations);
	}

	public synchronized String getVisibleText() {
		return document.getVisibleText();
	}

	public synchronized int getVisibleLength() {
		return document.getVisibleLength();
	}

	public synchronized int getTotalElementCount() {
		return document.getTotalElementCount();
	}

	public synchronized List<CrdtElement> getDocumentState() {
		return document.getElementsSnapshot();
	}

	public synchronized List<CrdtOperation> getPendingOperations() {
		return processor.getPendingOperationsSnapshot();
	}

	public synchronized ReplicaStateSnapshot getReplicaState() {
		return replicaManager.snapshot();
	}
}
