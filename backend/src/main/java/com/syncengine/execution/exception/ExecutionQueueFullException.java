package com.syncengine.execution.exception;

/**
 * Raised when execution queue capacity or per-user submission rate limits are exceeded.
 */
public class ExecutionQueueFullException extends RuntimeException {

	public ExecutionQueueFullException(String message) {
		super(message);
	}
}
