package com.syncengine.email;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for Brevo transactional email delivery and invitation URL generation.
 */
@ConfigurationProperties(prefix = "app.email.brevo")
public record BrevoProperties(
		boolean enabled,
		String apiKey,
		String baseUrl,
		String senderEmail,
		String senderName,
		String publicAppUrl,
		int connectTimeoutMs,
		int readTimeoutMs) {

	public BrevoProperties {
		baseUrl = baseUrl == null || baseUrl.isBlank() ? "https://api.brevo.com" : trimTrailingSlashes(baseUrl.trim());
		senderName = senderName == null || senderName.isBlank() ? "Sync Engine" : senderName.trim();
		senderEmail = senderEmail == null ? "" : senderEmail.trim();
		apiKey = apiKey == null ? "" : apiKey.trim();
		publicAppUrl = publicAppUrl == null || publicAppUrl.isBlank()
				? "http://localhost:5173"
				: trimTrailingSlashes(publicAppUrl.trim());
		connectTimeoutMs = connectTimeoutMs <= 0 ? 5000 : connectTimeoutMs;
		readTimeoutMs = readTimeoutMs <= 0 ? 10000 : readTimeoutMs;
	}

	public boolean hasCredentials() {
		return enabled && !apiKey.isBlank() && !senderEmail.isBlank();
	}

	private static String trimTrailingSlashes(String value) {
		String result = value;
		while (result.endsWith("/")) {
			result = result.substring(0, result.length() - 1);
		}
		return result;
	}
}
