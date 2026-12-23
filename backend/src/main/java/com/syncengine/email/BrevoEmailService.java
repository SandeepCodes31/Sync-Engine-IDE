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
 * Brevo Transactional Email API v3 implementation using {@code POST /v3/smtp/email}.
 */
@Service
public class BrevoEmailService implements EmailService {

	private static final Logger log = LoggerFactory.getLogger(BrevoEmailService.class);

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
					.uri(URI.create(properties.baseUrl() + "/v3/smtp/email"))
					.timeout(Duration.ofMillis(properties.readTimeoutMs()))
					.header("api-key", properties.apiKey())
					.header("content-type", "application/json")
					.header("accept", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(jsonPayload, StandardCharsets.UTF_8))
					.build();

			HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			int status = response.statusCode();
			if (status >= 200 && status < 300) {
				String messageId = extractField(response.body(), "messageId");
				log.info("Brevo invitation email sent domain={} status={} messageId={}", recipientDomain, status, messageId);
				return EmailSendResult.ok(messageId);
			}

			String providerDetail = sanitizeProviderError(response.body());
			log.warn(
					"Brevo email delivery failed domain={} status={} detail={}",
					recipientDomain,
					status,
					providerDetail);

			if (status == 401 || status == 403) {
				return EmailSendResult.failed(
						"FAILED",
						"Brevo authentication failed (HTTP " + status + "). Verify BREVO_API_KEY configuration.",
						false);
			}
			if (status == 400) {
				String msg = providerDetail.isBlank()
						? "Brevo rejected the email request (HTTP 400). Verify BREVO_SENDER_EMAIL and recipient address."
						: "Brevo rejected the email request: " + providerDetail;
				return EmailSendResult.failed("FAILED", msg, false);
			}
			if (status == 402) {
				return EmailSendResult.failed(
						"FAILED",
						"Brevo email sending quota reached (HTTP 402).",
						false);
			}
			if (status == 429) {
				return EmailSendResult.failed(
						"FAILED",
						"Brevo rate limit reached (HTTP 429). Please try again shortly.",
						true);
			}
			return EmailSendResult.failed(
					"FAILED",
					"Brevo email service error (HTTP " + status + "). Please try again.",
					status >= 500);
		} catch (HttpTimeoutException ex) {
			log.warn("Brevo email delivery timed out domain={}", recipientDomain);
			return EmailSendResult.failed(
					"FAILED",
					"Email delivery timed out while contacting Brevo. Please try resending.",
					true);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return EmailSendResult.failed("FAILED", "Email delivery was interrupted.", true);
		} catch (IOException ex) {
			log.warn("Brevo email network I/O error domain={} reason={}", recipientDomain, ex.getMessage());
			return EmailSendResult.failed(
					"FAILED",
					"Unable to reach Brevo email service. Please try resending.",
					true);
		} catch (Exception ex) {
			log.warn("Unexpected Brevo email failure domain={} type={}", recipientDomain, ex.getClass().getSimpleName());
			return EmailSendResult.failed(
					"FAILED",
					"Failed to dispatch invitation email cleanly.",
					true);
		}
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

	private String sanitizeProviderError(String body) {
		String raw = extractField(body, "message");
		if (raw == null) {
			raw = extractField(body, "code");
		}
		if (raw == null) {
			return "";
		}
		String trimmed = raw.trim();
		if (trimmed.length() > 160) {
			return trimmed.substring(0, 160);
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
}
