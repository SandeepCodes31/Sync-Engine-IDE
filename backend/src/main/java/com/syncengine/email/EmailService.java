package com.syncengine.email;

/**
 * Outbound transactional email delivery abstraction.
 */
public interface EmailService {

	EmailSendResult sendEmail(
			String toEmail,
			String toName,
			String subject,
			String htmlContent,
			String textContent);
}
