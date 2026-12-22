package com.syncengine.execution.model;

/**
 * Lifecycle states tracked for every asynchronous sandbox execution job.
 */
public enum ExecutionStatus {
	QUEUED,
	STARTING,
	COMPILING,
	RUNNING,
	COMPLETED,
	COMPILATION_ERROR,
	RUNTIME_ERROR,
	TIMEOUT,
	CANCELLED,
	FAILED;

	public boolean isTerminal() {
		return this == COMPLETED
				|| this == COMPILATION_ERROR
				|| this == RUNTIME_ERROR
				|| this == TIMEOUT
				|| this == CANCELLED
				|| this == FAILED;
	}
}
