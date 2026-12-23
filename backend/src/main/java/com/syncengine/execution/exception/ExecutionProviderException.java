package com.syncengine.execution.exception;

import org.springframework.http.HttpStatus;

/**
 * Sanitized exception thrown when communication with an external execution provider fails
 * or configuration/rate limits prevent safe execution. Never stores provider credentials.
 */
public class ExecutionProviderException extends RuntimeException {

	private final HttpStatus suggestedStatus;
	private final boolean retryable;

	public ExecutionProviderException(String message, HttpStatus suggestedStatus, boolean retryable) {
		super(message);
		this.suggestedStatus = suggestedStatus != null ? suggestedStatus : HttpStatus.SERVICE_UNAVAILABLE;
		this.retryable = retryable;
	}

	public ExecutionProviderException(String message, HttpStatus suggestedStatus) {
		this(message, suggestedStatus, false);
	}

	public HttpStatus suggestedStatus() {
		return suggestedStatus;
	}

	public boolean isRetryable() {
		return retryable;
	}
}
