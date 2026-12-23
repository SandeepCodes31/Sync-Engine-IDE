package com.syncengine.email;

import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Authoritative configuration properties for Brevo Transactional Email API v3.
 */
@ConfigurationProperties(prefix = "app.email.brevo")
public record BrevoProperties(
		@DefaultValue("true") boolean enabled,
		@DefaultValue("") String apiKey,
		@DefaultValue("https://api.brevo.com") String baseUrl,
		@DefaultValue("") String senderEmail,
		@DefaultValue("Sync Engine") String senderName,
		@DefaultValue("http://localhost:5173") String publicAppUrl,
		@DefaultValue("5000") int connectTimeoutMs,
		@DefaultValue("10000") int readTimeoutMs) {

	@ConstructorBinding
	public BrevoProperties {
		baseUrl = normalizeBaseUrl(baseUrl);
		senderName = senderName == null || senderName.isBlank() ? "Sync Engine" : stripWrappingQuotes(senderName.trim());
		senderEmail = senderEmail == null ? "" : stripWrappingQuotes(senderEmail.trim());
		apiKey = sanitizeApiKey(apiKey);
		publicAppUrl = normalizeAppUrl(publicAppUrl);
		connectTimeoutMs = connectTimeoutMs <= 0 ? 5000 : connectTimeoutMs;
		readTimeoutMs = readTimeoutMs <= 0 ? 10000 : readTimeoutMs;
	}

	public boolean hasCredentials() {
		return enabled && !apiKey.isBlank() && !senderEmail.isBlank();
	}

	public String apiV3BaseUrl() {
		return baseUrl + "/v3";
	}

	public boolean isSmtpKeyFormat() {
		return apiKey.toLowerCase(Locale.ROOT).startsWith("xsmtpsib-");
	}

	public boolean looksMasked() {
		return apiKey.contains("****") || apiKey.contains("...");
	}

	/**
	 * Returns a non-sensitive summary of the configured key type without exposing secret material.
	 */
	public String keyFormatSummary() {
		if (apiKey.isBlank()) {
			return "MISSING";
		}
		if (isSmtpKeyFormat()) {
			return "SMTP_KEY_FORMAT (xsmtpsib-)";
		}
		if (looksMasked()) {
			return "MASKED_KEY";
		}
		if (apiKey.toLowerCase(Locale.ROOT).startsWith("xkeysib-")) {
			return "BREVO_V3_API_KEY";
		}
		return "CUSTOM_OR_UNKNOWN_FORMAT";
	}

	/**
	 * Strips surrounding quotes, accidental header prefixes, and whitespace/control characters
	 * caused by environment-variable UI copy/paste errors.
	 */
	static String sanitizeApiKey(String raw) {
		if (raw == null) {
			return "";
		}
		String cleaned = stripInvisibleAndWhitespace(raw);
		cleaned = stripWrappingQuotes(cleaned);
		cleaned = stripInvisibleAndWhitespace(cleaned);

		String lower = cleaned.toLowerCase(Locale.ROOT);
		if (lower.startsWith("api-key:")) {
			cleaned = stripInvisibleAndWhitespace(cleaned.substring("api-key:".length()));
		} else if (lower.startsWith("bearer ")) {
			cleaned = stripInvisibleAndWhitespace(cleaned.substring("bearer ".length()));
		}
		cleaned = stripWrappingQuotes(cleaned);
		return stripInvisibleAndWhitespace(cleaned);
	}

	private static String stripInvisibleAndWhitespace(String value) {
		StringBuilder sb = new StringBuilder(value.length());
		for (int i = 0; i < value.length(); i++) {
			char ch = value.charAt(i);
			if (Character.isWhitespace(ch) || Character.isISOControl(ch)
					|| ch == '\uFEFF' || ch == '\u200B' || ch == '\u200C' || ch == '\u200D') {
				continue;
			}
			sb.append(ch);
		}
		return sb.toString();
	}

	private static String stripWrappingQuotes(String value) {
		String result = value;
		while (result.length() >= 2
				&& ((result.startsWith("\"") && result.endsWith("\""))
						|| (result.startsWith("'") && result.endsWith("'")))) {
			result = result.substring(1, result.length() - 1).trim();
		}
		return result;
	}

	private static String normalizeBaseUrl(String raw) {
		if (raw == null || raw.isBlank()) {
			return "https://api.brevo.com";
		}
		String result = stripWrappingQuotes(raw.trim());
		result = trimTrailingSlashes(result);
		if (result.toLowerCase(Locale.ROOT).endsWith("/v3")) {
			result = result.substring(0, result.length() - 3);
			result = trimTrailingSlashes(result);
		}
		return result.isBlank() ? "https://api.brevo.com" : result;
	}

	private static String normalizeAppUrl(String raw) {
		if (raw == null || raw.isBlank()) {
			return "http://localhost:5173";
		}
		return trimTrailingSlashes(stripWrappingQuotes(raw.trim()));
	}

	private static String trimTrailingSlashes(String value) {
		String result = value;
		while (result.endsWith("/")) {
			result = result.substring(0, result.length() - 1);
		}
		return result;
	}
}
