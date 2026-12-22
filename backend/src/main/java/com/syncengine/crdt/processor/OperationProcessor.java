package com.syncengine.crdt.processor;

import com.syncengine.crdt.document.CrdtDocument;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.CrdtOperationType;
import com.syncengine.crdt.model.ElementId;
import com.syncengine.crdt.model.OperationApplyResult;
import com.syncengine.crdt.model.OperationStatus;
import com.syncengine.crdt.replica.ReplicaManager;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Deterministic operation validation, deduplication, dependency buffering,
 * and execution coordinator for a single {@link CrdtDocument} and {@link ReplicaManager}.
 */
public final class OperationProcessor {

	public static final int MAX_PENDING_OPERATIONS = 10_000;

	private final CrdtDocument document;
	private final ReplicaManager replicaManager;
	private final Map<String, CrdtOperation> pendingOperations;

	public OperationProcessor(CrdtDocument document, ReplicaManager replicaManager) {
		this.document = Objects.requireNonNull(document, "document must not be null");
		this.replicaManager = Objects.requireNonNull(replicaManager, "replicaManager must not be null");
		if (!document.getDocumentId().equals(replicaManager.getDocumentId())) {
			throw new IllegalArgumentException("Document and ReplicaManager documentId mismatch");
		}
		this.pendingOperations = new LinkedHashMap<>();
	}

	public record ProcessingOutcome(
			OperationApplyResult result,
			List<CrdtOperation> appliedOperations) {
	}

	/**
	 * Validates and applies a CRDT operation, returning both the summary outcome and the ordered
	 * list of newly applied operations (including any drained pending operations).
	 */
	public ProcessingOutcome processWithAppliedOperations(CrdtOperation operation) {
		if (operation == null) {
			return new ProcessingOutcome(
					OperationApplyResult.rejected(null, "Operation must not be null"),
					List.of());
		}
		if (!document.getDocumentId().equals(operation.documentId())) {
			return new ProcessingOutcome(
					OperationApplyResult.rejected(
							operation.operationId(),
							"Document ID mismatch: expected " + document.getDocumentId()
									+ ", got " + operation.documentId()),
					List.of());
		}
		if (replicaManager.isApplied(operation.operationId())) {
			return new ProcessingOutcome(
					OperationApplyResult.duplicateIgnored(operation.operationId()),
					List.of());
		}
		if (pendingOperations.containsKey(operation.operationId())) {
			return new ProcessingOutcome(
					OperationApplyResult.pendingDependency(
							operation.operationId(), describeMissingDependency(operation)),
					List.of());
		}

		OperationApplyResult immediateOutcome = tryExecute(operation);
		if (immediateOutcome.status() == OperationStatus.PENDING_DEPENDENCY) {
			if (pendingOperations.size() >= MAX_PENDING_OPERATIONS) {
				return new ProcessingOutcome(
						OperationApplyResult.rejected(
								operation.operationId(),
								"Pending operation buffer exceeded limit of " + MAX_PENDING_OPERATIONS),
						List.of());
			}
			pendingOperations.put(operation.operationId(), operation);
			return new ProcessingOutcome(immediateOutcome, List.of());
		}
		if (immediateOutcome.status() == OperationStatus.APPLIED) {
			List<CrdtOperation> applied = new ArrayList<>();
			applied.add(operation);
			if (operation.type() == CrdtOperationType.INSERT) {
				int cascaded = drainPendingOperations(applied);
				return new ProcessingOutcome(
						OperationApplyResult.applied(operation.operationId(), cascaded),
						List.copyOf(applied));
			}
			return new ProcessingOutcome(immediateOutcome, List.copyOf(applied));
		}
		return new ProcessingOutcome(immediateOutcome, List.of());
	}

	/**
	 * Validates and applies a CRDT operation, or buffers it when causal dependencies
	 * are not yet present in the local document.
	 */
	public OperationApplyResult process(CrdtOperation operation) {
		return processWithAppliedOperations(operation).result();
	}

	public List<OperationApplyResult> processAll(List<CrdtOperation> operations) {
		if (operations == null) {
			return List.of();
		}
		List<OperationApplyResult> results = new ArrayList<>(operations.size());
		for (CrdtOperation op : operations) {
			results.add(process(op));
		}
		return List.copyOf(results);
	}

	public List<CrdtOperation> getPendingOperationsSnapshot() {
		return List.copyOf(pendingOperations.values());
	}

	private OperationApplyResult tryExecute(CrdtOperation operation) {
		if (operation.type() == CrdtOperationType.INSERT) {
			return tryExecuteInsert(operation);
		}
		return tryExecuteDelete(operation);
	}

	private OperationApplyResult tryExecuteInsert(CrdtOperation operation) {
		if (document.containsElement(operation.elementId())) {
			return OperationApplyResult.rejected(
					operation.operationId(),
					"Duplicate elementId from distinct operation: " + operation.elementId());
		}

		ElementId predecessorId = operation.predecessorId();
		if (predecessorId != null && !document.containsElement(predecessorId)) {
			return OperationApplyResult.pendingDependency(
					operation.operationId(), "predecessor " + predecessorId);
		}
		if (predecessorId != null && operation.elementId().getCounter() <= predecessorId.getCounter()) {
			return OperationApplyResult.rejected(
					operation.operationId(),
					"Invalid causal clock: element counter "
							+ operation.elementId().getCounter()
							+ " must exceed predecessor counter "
							+ predecessorId.getCounter());
		}

		document.insertElement(operation.elementId(), predecessorId, operation.content());
		replicaManager.markApplied(operation.operationId(), operation.elementId());
		return OperationApplyResult.applied(operation.operationId(), 0);
	}

	private OperationApplyResult tryExecuteDelete(CrdtOperation operation) {
		ElementId targetId = operation.targetElementId();
		if (!document.containsElement(targetId)) {
			return OperationApplyResult.pendingDependency(
					operation.operationId(), "target element " + targetId);
		}

		document.tombstoneElement(targetId);
		replicaManager.markApplied(operation.operationId(), operation.elementId());
		return OperationApplyResult.applied(operation.operationId(), 0);
	}

	private int drainPendingOperations(List<CrdtOperation> appliedOut) {
		int appliedCount = 0;
		boolean progressed = true;
		while (progressed && !pendingOperations.isEmpty()) {
			progressed = false;
			Iterator<Map.Entry<String, CrdtOperation>> iterator = pendingOperations.entrySet().iterator();
			while (iterator.hasNext()) {
				CrdtOperation pending = iterator.next().getValue();
				if (replicaManager.isApplied(pending.operationId())) {
					iterator.remove();
					continue;
				}
				OperationApplyResult result = tryExecute(pending);
				if (result.status() == OperationStatus.APPLIED) {
					iterator.remove();
					appliedOut.add(pending);
					appliedCount++;
					progressed = true;
				} else if (result.status() == OperationStatus.REJECTED) {
					iterator.remove();
				}
			}
		}
		return appliedCount;
	}

	private String describeMissingDependency(CrdtOperation op) {
		if (op.type() == CrdtOperationType.INSERT) {
			return "predecessor " + op.predecessorId();
		}
		return "target element " + op.targetElementId();
	}
}
