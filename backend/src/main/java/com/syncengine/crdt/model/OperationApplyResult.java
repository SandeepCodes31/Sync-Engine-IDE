package com.syncengine.crdt.model;

/**
 * Structured result returned by {@code OperationProcessor} and {@code CustomCrdtEngineService}
 * when an operation is processed, buffered for missing dependencies, deduplicated, or rejected.
 */
public record OperationApplyResult(
		String operationId,
		OperationStatus status,
		String reason,
		int cascadedPendingApplied) {

	public static OperationApplyResult applied(String operationId, int cascadedPendingApplied) {
		return new OperationApplyResult(operationId, OperationStatus.APPLIED, null, cascadedPendingApplied);
	}

	public static OperationApplyResult duplicateIgnored(String operationId) {
		return new OperationApplyResult(operationId, OperationStatus.DUPLICATE_IGNORED, "Operation already applied", 0);
	}

	public static OperationApplyResult pendingDependency(String operationId, String missingDependency) {
		return new OperationApplyResult(
				operationId,
				OperationStatus.PENDING_DEPENDENCY,
				"Waiting for causal dependency: " + missingDependency,
				0);
	}

	public static OperationApplyResult rejected(String operationId, String reason) {
		return new OperationApplyResult(operationId, OperationStatus.REJECTED, reason, 0);
	}
}
