package com.syncengine.email;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.ObjectMapper;

/**
 * Live authenticated connectivity check against Brevo API v3 executed only when
 * {@code BREVO_API_KEY} is explicitly supplied through runtime environment variables.
 * Uses a read-only transactional check ({@code GET /v3/smtp/templates}) and never logs the secret.
 */
@EnabledIfEnvironmentVariable(named = "BREVO_API_KEY", matches = ".+")
class BrevoLiveConnectivityTest {

	@Test
	void verifiesConfiguredBrevoKeyWithoutSendingRealEmail() {
		String apiKey = System.getenv("BREVO_API_KEY");
		String senderEmail = System.getenv("BREVO_SENDER_EMAIL");
		BrevoProperties props = new BrevoProperties(
				true,
				apiKey,
				System.getenv("BREVO_BASE_URL"),
				senderEmail,
				System.getenv("BREVO_SENDER_NAME"),
				System.getenv("APP_PUBLIC_URL"),
				5000,
				10000);
		BrevoEmailService service = new BrevoEmailService(props, new ObjectMapper());
		BrevoDiagnosticResult result = service.verifyConnectivity();
		assertThat(result.authenticated()).isTrue();
		assertThat(result.httpStatus()).isBetween(200, 299);
	}
}
