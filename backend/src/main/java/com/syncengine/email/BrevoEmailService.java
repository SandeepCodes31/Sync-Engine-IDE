package com.syncengine.email;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Brevo Transactional Email API v3 implementation using {@code POST /v3/smtp/email}
 * and non-destructive transactional authentication checks via {@code GET /v3/smtp/templates}.
 */
@Service
public class BrevoEmailService implements EmailService {

	private static final Logger log = LoggerFactory.getLogger(BrevoEmailService.class);
	private static final String TRANSACTIONAL_SEND_PATH = "/v3/smtp/email";
	private static final String TRANSACTIONAL_CHECK_PATH = "/v3/smtp/templates?limit=1&offset=0";

	private final BrevoProperties properties;
	private final ObjectMapper objectMapper;
	private final HttpClient httpClient;

	@Autowired
	public BrevoEmailService(BrevoProperties properties, ObjectMapper objectMapper) {
		this(
				properties,
				objectMapper,
				HttpClient.newBuilder()
						.connectTimeout(Duration.ofMillis(properties.connectTimeoutMs()))
						.build());
	}

	BrevoEmailService(BrevoProperties properties, ObjectMapper objectMapper, HttpClient httpClient) {
		this.properties = properties;
		this.objectMapper = objectMapper;
		this.httpClient = httpClient;
	}

	@Override
	public EmailSendResult sendEmail(
			String toEmail,
			String toName,
			String subject,
			String htmlContent,
			String textContent) {
		if (!properties.enabled()) {
			return EmailSendResult.failed("FAILED", "Transactional email delivery is disabled.", false);
		}
		if (properties.apiKey().isBlank()) {
			return EmailSendResult.failed("FAILED", "Email delivery is not configured (BREVO_API_KEY missing).", false);
		}
		if (properties.isSmtpKeyFormat()) {
			log.warn(
					"Brevo configuration mismatch: SMTP key (xsmtpsib-) supplied instead of Brevo REST API v3 key (xkeysib-)");
			return EmailSendResult.failed(
					"FAILED",
					"BREVO_API_KEY appears to be a Brevo SMTP key (xsmtpsib-...). Replace it with a Brevo REST API v3 key (xkeysib-...) under SMTP & API -> API Keys.",
					false);
		}
		if (properties.looksMasked()) {
			return EmailSendResult.failed(
					"FAILED",
					"BREVO_API_KEY appears to be masked or truncated. Generate a new key in Brevo and copy the full unmasked string.",
					false);
		}
		if (properties.senderEmail().isBlank()) {
			return EmailSendResult.failed(
					"FAILED",
					"Email delivery is not configured (BREVO_SENDER_EMAIL missing).",
					false);
		}
		if (toEmail == null || toEmail.isBlank()) {
			return EmailSendResult.failed("FAILED", "Recipient email address is required.", false);
		}

		String recipientDomain = extractDomain(toEmail);
		String endpoint = properties.baseUrl() + TRANSACTIONAL_SEND_PATH;
		try {
			Map<String, Object> sender = new LinkedHashMap<>();
			sender.put("name", properties.senderName());
			sender.put("email", properties.senderEmail());

			Map<String, Object> recipient = new LinkedHashMap<>();
			recipient.put("email", toEmail.trim());
			if (toName != null && !toName.isBlank()) {
				recipient.put("name", toName.trim());
			}

			Map<String, Object> body = new LinkedHashMap<>();
			body.put("sender", sender);
			body.put("to", List.of(recipient));
			body.put("subject", subject);
			body.put("htmlContent", htmlContent);
			if (textContent != null && !textContent.isBlank()) {
				body.put("textContent", textContent);
			}

			String jsonPayload = objectMapper.writeValueAsString(body);
			HttpRequest request = HttpRequest.newBuilder()
					.uri(URI.create(endpoint))
					.timeout(Duration.ofMillis(properties.readTimeoutMs()))
					.header("api-key", properties.apiKey())
					.header("content-type", "application/json")
					.header("accept", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(jsonPayload, StandardCharsets.UTF_8))
					.build();

			HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			int status = response.statusCode();
			String requestId = extractRequestId(response);

			if (status >= 200 && status < 300) {
				String messageId = extractField(response.body(), "messageId");
				log.info(
						"Brevo transactional email sent endpoint={} domain={} status={} messageId={} brevoRequestId={}",
						TRANSACTIONAL_SEND_PATH,
						recipientDomain,
						status,
						messageId,
						requestId);
				return EmailSendResult.ok(messageId);
			}

			ProviderErrorInfo errorInfo = parseProviderError(response.body());
			log.warn(
					"Brevo email delivery failed endpoint={} domain={} status={} code={} detail={} brevoRequestId={} keyFormat={}",
					TRANSACTIONAL_SEND_PATH,
					recipientDomain,
					status,
					errorInfo.code(),
					errorInfo.message(),
					requestId,
					properties.keyFormatSummary());

			if (status == 401 || status == 403) {
				return EmailSendResult.failed(
						"FAILED",
						buildAuthFailureMessage(status, errorInfo, requestId),
						false);
			}
			if (status == 400) {
				String msg = errorInfo.message().isBlank()
						? "Brevo rejected the email request (HTTP 400). Verify BREVO_SENDER_EMAIL and recipient address."
						: buildSenderOrValidationMessage(errorInfo);
				return EmailSendResult.failed("FAILED", msg, false);
			}
			if (status == 402) {
				return EmailSendResult.failed(
						"FAILED",
						appendDetail("Brevo email sending quota or credit limit reached (HTTP 402).", errorInfo),
						false);
			}
			if (status == 429) {
				return EmailSendResult.failed(
						"FAILED",
						appendDetail("Brevo rate limit reached (HTTP 429). Please try again shortly.", errorInfo),
						true);
			}
			return EmailSendResult.failed(
					"FAILED",
					appendDetail("Brevo email service error (HTTP " + status + "). Please try again.", errorInfo),
					status >= 500);
		} catch (HttpTimeoutException ex) {
			log.warn("Brevo email delivery timed out endpoint={} domain={}", TRANSACTIONAL_SEND_PATH, recipientDomain);
			return EmailSendResult.failed(
					"FAILED",
					"Email delivery timed out while contacting Brevo. Please try resending.",
					true);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return EmailSendResult.failed("FAILED", "Email delivery was interrupted.", true);
		} catch (IOException ex) {
			log.warn(
					"Brevo email network I/O error endpoint={} domain={} reason={}",
					TRANSACTIONAL_SEND_PATH,
					recipientDomain,
					ex.getMessage());
			return EmailSendResult.failed(
					"FAILED",
					"Unable to reach Brevo email service. Please try resending.",
					true);
		} catch (Exception ex) {
			log.warn(
					"Unexpected Brevo email failure endpoint={} domain={} type={}",
					TRANSACTIONAL_SEND_PATH,
					recipientDomain,
					ex.getClass().getSimpleName());
			return EmailSendResult.failed(
					"FAILED",
					"Failed to dispatch invitation email cleanly.",
					true);
		}
	}

	/**
	 * Performs a read-only authenticated check against {@code GET /v3/smtp/templates?limit=1&offset=0}
	 * (which accepts restricted API keys scoped to Transactional email) without sending any email
	 * and without ever exposing the raw API key.
	 */
	@Override
	public BrevoDiagnosticResult verifyConnectivity() {
		boolean keyConfigured = !properties.apiKey().isBlank();
		boolean senderConfigured = !properties.senderEmail().isBlank();
		String keyFormat = properties.keyFormatSummary();

		if (!properties.enabled()) {
			return new BrevoDiagnosticResult(
					false,
					keyConfigured,
					senderConfigured,
					false,
					"DISABLED",
					null,
					keyFormat,
					TRANSACTIONAL_CHECK_PATH,
					null,
					null,
					null,
					"Set BREVO_ENABLED=true in backend environment variables.");
		}
		if (!keyConfigured) {
			return new BrevoDiagnosticResult(
					true,
					false,
					senderConfigured,
					false,
					"MISSING_API_KEY",
					null,
					keyFormat,
					TRANSACTIONAL_CHECK_PATH,
					null,
					null,
					null,
					"Configure BREVO_API_KEY with a valid Brevo REST API v3 key (xkeysib-...).");
		}
		if (properties.isSmtpKeyFormat()) {
			return new BrevoDiagnosticResult(
					true,
					true,
					senderConfigured,
					false,
					"INVALID_KEY_TYPE",
					null,
					keyFormat,
					TRANSACTIONAL_CHECK_PATH,
					null,
					null,
					null,
					"Detected an SMTP key (xsmtpsib-...). REST /v3/smtp/email requires a Brevo API v3 key (xkeysib-...).");
		}
		if (properties.looksMasked()) {
			return new BrevoDiagnosticResult(
					true,
					true,
					senderConfigured,
					false,
					"MASKED_KEY",
					null,
					keyFormat,
					TRANSACTIONAL_CHECK_PATH,
					null,
					null,
					null,
					"Detected masked key characters. Generate a fresh API key in Brevo and copy the complete value.");
		}

		String endpoint = properties.baseUrl() + TRANSACTIONAL_CHECK_PATH;
		try {
			HttpRequest request = HttpRequest.newBuilder()
					.uri(URI.create(endpoint))
					.timeout(Duration.ofMillis(properties.readTimeoutMs()))
					.header("api-key", properties.apiKey())
					.header("accept", "application/json")
					.GET()
					.build();

			HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			int status = response.statusCode();
			String requestId = extractRequestId(response);

			if (status >= 200 && status < 300) {
				log.info(
						"Brevo connectivity check succeeded endpoint={} status={} brevoRequestId={} senderConfigured={}",
						TRANSACTIONAL_CHECK_PATH,
						status,
						requestId,
						senderConfigured);
				return new BrevoDiagnosticResult(
						true,
						true,
						senderConfigured,
						true,
						senderConfigured ? "AUTHENTICATED" : "SENDER_MISSING",
						status,
						keyFormat,
						TRANSACTIONAL_CHECK_PATH,
						null,
						null,
						requestId,
						senderConfigured
								? "Brevo API authentication succeeded."
								: "Brevo authentication succeeded, but BREVO_SENDER_EMAIL is missing.");
			}

			ProviderErrorInfo errorInfo = parseProviderError(response.body());
			log.warn(
					"Brevo connectivity check failed endpoint={} status={} code={} detail={} brevoRequestId={} keyFormat={}",
					TRANSACTIONAL_CHECK_PATH,
					status,
					errorInfo.code(),
					errorInfo.message(),
					requestId,
					keyFormat);

			String diagStatus = switch (status) {
				case 401 -> "UNAUTHORIZED";
				case 403 -> "FORBIDDEN";
				case 429 -> "RATE_LIMITED";
				default -> "PROVIDER_ERROR";
			};
			String hint = (status == 401 || status == 403)
					? buildAuthFailureMessage(status, errorInfo, requestId)
					: appendDetail("Brevo API check returned HTTP " + status + ".", errorInfo);

			return new BrevoDiagnosticResult(
					true,
					true,
					senderConfigured,
					false,
					diagStatus,
					status,
					keyFormat,
					TRANSACTIONAL_CHECK_PATH,
					errorInfo.code().isBlank() ? null : errorInfo.code(),
					errorInfo.message().isBlank() ? null : errorInfo.message(),
					requestId,
					hint);
		} catch (HttpTimeoutException ex) {
			log.warn("Brevo connectivity check timed out endpoint={}", TRANSACTIONAL_CHECK_PATH);
			return new BrevoDiagnosticResult(
					true,
					true,
					senderConfigured,
					false,
					"TIMEOUT",
					null,
					keyFormat,
					TRANSACTIONAL_CHECK_PATH,
					null,
					ex.getMessage(),
					null,
					"Timed out connecting to Brevo API.");
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return new BrevoDiagnosticResult(
					true,
					true,
					senderConfigured,
					false,
					"INTERRUPTED",
					null,
					keyFormat,
					TRANSACTIONAL_CHECK_PATH,
					null,
					null,
					null,
					"Brevo connectivity check was interrupted.");
		} catch (IOException ex) {
			log.warn("Brevo connectivity check I/O error endpoint={} reason={}", TRANSACTIONAL_CHECK_PATH, ex.getMessage());
			return new BrevoDiagnosticResult(
					true,
					true,
					senderConfigured,
					false,
					"NETWORK_ERROR",
					null,
					keyFormat,
					TRANSACTIONAL_CHECK_PATH,
					null,
					ex.getMessage(),
					null,
					"Network error reaching Brevo API (" + properties.baseUrl() + ").");
		}
	}

	private String buildAuthFailureMessage(int status, ProviderErrorInfo errorInfo, String requestId) {
		String lowerMsg = errorInfo.message().toLowerCase(Locale.ROOT);
		String lowerCode = errorInfo.code().toLowerCase(Locale.ROOT);
		String reqSuffix = requestId != null && !requestId.isBlank() ? " [ref: " + requestId + "]" : "";

		if (lowerMsg.contains("ip") || lowerMsg.contains("authorized") && lowerMsg.contains("address")) {
			return "Brevo blocked this server's IP address (HTTP " + status + ": "
					+ errorInfo.message()
					+ "). Disable IP blocking or whitelist Render's outbound IPs in Brevo -> Security -> Authorized IPs."
					+ reqSuffix;
		}
		if (lowerMsg.contains("key not found") || "unauthorized".equals(lowerCode) && lowerMsg.isBlank()) {
			return "Brevo rejected BREVO_API_KEY (HTTP " + status
					+ (errorInfo.message().isBlank() ? "" : ": " + errorInfo.message())
					+ "). Ensure BREVO_API_KEY is an active unmasked REST API v3 key (xkeysib-...) without quotes, check Brevo Security -> Authorized IPs, and verify the account is activated."
					+ reqSuffix;
		}
		if (status == 403 || lowerMsg.contains("permission") || lowerMsg.contains("scope") || lowerMsg.contains("access denied")) {
			return "Brevo denied permission for this API key (HTTP " + status
					+ (errorInfo.message().isBlank() ? "" : ": " + errorInfo.message())
					+ "). Ensure restricted key grants 'Transactional email -> All' and check account compliance/IP security settings."
					+ reqSuffix;
		}

		StringBuilder msg = new StringBuilder("Brevo authentication failed (HTTP ").append(status);
		if (!errorInfo.code().isBlank()) {
			msg.append(", code=").append(errorInfo.code());
		}
		msg.append(")");
		if (!errorInfo.message().isBlank()) {
			msg.append(": ").append(errorInfo.message());
		} else {
			msg.append(". Verify BREVO_API_KEY, IP security settings, and account status in Brevo.");
		}
		msg.append(reqSuffix);
		return msg.toString();
	}

	private static String buildSenderOrValidationMessage(ProviderErrorInfo errorInfo) {
		String lower = errorInfo.message().toLowerCase(Locale.ROOT);
		if (lower.contains("sender") || lower.contains("valid")) {
			return "Brevo sender/request validation failed (HTTP 400): " + errorInfo.message();
		}
		return "Brevo rejected the email request (HTTP 400): " + errorInfo.message();
	}

	private static String appendDetail(String base, ProviderErrorInfo errorInfo) {
		if (errorInfo.message().isBlank()) {
			return base;
		}
		return base + " Provider detail: " + errorInfo.message();
	}

	private String extractRequestId(HttpResponse<?> response) {
		return response.headers().firstValue("sib-request-id")
				.or(() -> response.headers().firstValue("cf-ray"))
				.orElse(null);
	}

	private ProviderErrorInfo parseProviderError(String body) {
		String code = sanitizeField(extractField(body, "code"), 64);
		String message = sanitizeField(extractField(body, "message"), 200);
		return new ProviderErrorInfo(code, message);
	}

	private String extractField(String body, String fieldName) {
		if (body == null || body.isBlank()) {
			return null;
		}
		try {
			JsonNode root = objectMapper.readTree(body);
			JsonNode node = root.get(fieldName);
			return node != null && !node.isNull() ? node.asText() : null;
		} catch (Exception ignored) {
			return null;
		}
	}

	private static String sanitizeField(String value, int maxLength) {
		if (value == null) {
			return "";
		}
		String trimmed = value.trim();
		if (trimmed.contains("xkeysib-") || trimmed.contains("xsmtpsib-")) {
			return "[redacted provider response]";
		}
		if (trimmed.length() > maxLength) {
			return trimmed.substring(0, maxLength);
		}
		return trimmed;
	}

	private static String extractDomain(String email) {
		if (email == null) {
			return "unknown";
		}
		int atIdx = email.indexOf('@');
		if (atIdx < 0 || atIdx == email.length() - 1) {
			return "unknown";
		}
		return email.substring(atIdx + 1).trim().toLowerCase(Locale.ROOT);
	}

	private record ProviderErrorInfo(String code, String message) {
	}
}
