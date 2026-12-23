package com.syncengine.email;

/**
 * Non-sensitive diagnostic snapshot from checking Brevo API authentication and connectivity.
 */
public record BrevoDiagnosticResult(
		boolean enabled,
		boolean apiKeyConfigured,
		boolean senderEmailConfigured,
		boolean authenticated,
		String status,
		Integer httpStatus,
		String keyFormat,
		String endpointChecked,
		String providerCode,
		String providerMessage,
		String requestId,
		String actionableHint) {
}
