package com.syncengine.email;

/**
 * Result of attempting a transactional email delivery through an outbound mail provider.
 */
public record EmailSendResult(
		boolean sent,
		String messageId,
		String deliveryStatus,
		String errorMessage,
		boolean retryable) {

	public static EmailSendResult ok(String messageId) {
		return new EmailSendResult(true, messageId, "SENT", null, false);
	}

	public static EmailSendResult failed(String deliveryStatus, String errorMessage, boolean retryable) {
		return new EmailSendResult(false, null, deliveryStatus, errorMessage, retryable);
	}
}
