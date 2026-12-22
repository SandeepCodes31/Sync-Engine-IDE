package com.syncengine.execution.exception;

/**
 * Raised when the isolated execution sandbox or required language container is unavailable.
 */
public class ExecutionUnavailableException extends RuntimeException {

	public ExecutionUnavailableException(String message) {
		super(message);
	}
}
