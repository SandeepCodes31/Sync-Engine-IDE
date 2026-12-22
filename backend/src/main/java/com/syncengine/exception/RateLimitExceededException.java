package com.syncengine.exception;

/**
 * Raised when a client exceeds a security or abuse-prevention rate limit (HTTP 429).
 */
public class RateLimitExceededException extends RuntimeException {

	public RateLimitExceededException(String message) {
		super(message);
	}
}
