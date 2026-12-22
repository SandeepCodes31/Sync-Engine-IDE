package com.syncengine.chat.exception;

/**
 * Thrown when a user exceeds the per-workspace chat message rate limit.
 */
public class ChatRateLimitException extends RuntimeException {

	public ChatRateLimitException(String message) {
		super(message);
	}
}
