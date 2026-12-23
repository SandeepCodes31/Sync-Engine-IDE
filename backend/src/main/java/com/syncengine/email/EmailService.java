package com.syncengine.email;

/**
 * Outbound transactional email delivery and safe connectivity verification abstraction.
 */
public interface EmailService {

	EmailSendResult sendEmail(
			String toEmail,
			String toName,
			String subject,
			String htmlContent,
			String textContent);

	default BrevoDiagnosticResult verifyConnectivity() {
		return new BrevoDiagnosticResult(
				true,
				true,
				true,
				true,
				"OK",
				200,
				"MOCK_OR_CUSTOM",
				"in-memory",
				null,
				null,
				null,
				"Email service ready.");
	}
}
