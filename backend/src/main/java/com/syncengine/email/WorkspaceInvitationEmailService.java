package com.syncengine.email;

import com.syncengine.model.WorkspaceRole;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.springframework.stereotype.Service;

/**
 * Formats and dispatches workspace collaboration invitation emails via {@link EmailService}.
 */
@Service
public class WorkspaceInvitationEmailService {

	private static final String SUBJECT = "You've been invited to collaborate on a Sync Engine workspace";
	private static final DateTimeFormatter EXPIRY_FORMAT =
			DateTimeFormatter.ofPattern("MMM d, yyyy 'at' HH:mm 'UTC'").withZone(ZoneOffset.UTC);

	private final EmailService emailService;
	private final BrevoProperties properties;

	public WorkspaceInvitationEmailService(EmailService emailService, BrevoProperties properties) {
		this.emailService = emailService;
		this.properties = properties;
	}

	public String buildAcceptUrl(String rawToken) {
		String encodedToken = URLEncoder.encode(rawToken, StandardCharsets.UTF_8);
		return properties.publicAppUrl() + "/invitations/accept?token=" + encodedToken;
	}

	public EmailSendResult sendWorkspaceInvitationEmail(
			String recipientEmail,
			String recipientName,
			String inviterUsername,
			String workspaceName,
			WorkspaceRole role,
			String personalMessage,
			String rawToken,
			Instant expiresAt) {
		String acceptUrl = buildAcceptUrl(rawToken);
		String roleLabel = formatRoleLabel(role);
		String expiryLabel = expiresAt != null ? EXPIRY_FORMAT.format(expiresAt) : "7 days";

		String safeInviter = escapeHtml(inviterUsername != null ? inviterUsername : "A Sync Engine collaborator");
		String safeWorkspace = escapeHtml(workspaceName != null ? workspaceName : "Sync Engine Workspace");
		String safeRole = escapeHtml(roleLabel);
		String safeExpiry = escapeHtml(expiryLabel);
		String safeUrl = escapeHtml(acceptUrl);
		String trimmedMessage = personalMessage == null ? "" : personalMessage.trim();
		String messageBlockHtml = trimmedMessage.isBlank()
				? ""
				: "<div style=\"margin:16px 0;padding:12px 14px;border-left:3px solid #38bdf8;background-color:#0f172a;color:#e2e8f0;font-size:13px;line-height:1.5;border-radius:4px;\">"
						+ "<div style=\"font-size:11px;text-transform:uppercase;letter-spacing:0.06em;color:#94a3b8;margin-bottom:4px;\">Message from @"
						+ safeInviter + "</div>"
						+ escapeHtml(trimmedMessage)
						+ "</div>";

		String html = """
				<!doctype html>
				<html lang="en">
				<body style="margin:0;padding:24px;background-color:#0b0d11;color:#f1f5f9;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;">
				  <div style="max-width:560px;margin:0 auto;background-color:#151922;border:1px solid #232936;border-radius:10px;padding:28px;">
				    <div style="font-size:12px;font-weight:700;letter-spacing:0.08em;text-transform:uppercase;color:#38bdf8;margin-bottom:10px;">
				      Sync Engine
				    </div>
				    <h1 style="margin:0 0 12px;font-size:20px;line-height:1.3;color:#f8fafc;">
				      Workspace collaboration invitation
				    </h1>
				    <p style="margin:0 0 14px;font-size:14px;line-height:1.6;color:#cbd5e1;">
				      <strong>@%s</strong> invited you to collaborate on the workspace <strong>%s</strong> as <strong>%s</strong>.
				    </p>
				    %s
				    <div style="margin:22px 0;">
				      <a href="%s" style="display:inline-block;background-color:#0284c7;color:#ffffff;text-decoration:none;font-size:14px;font-weight:600;padding:11px 20px;border-radius:6px;">
				        Accept Invitation
				      </a>
				    </div>
				    <p style="margin:0 0 8px;font-size:12px;line-height:1.5;color:#94a3b8;">
				      Access is only granted after you sign in (or create an account with this email) and accept the invitation.
				    </p>
				    <p style="margin:0 0 12px;font-size:12px;line-height:1.5;color:#94a3b8;">
				      This invitation expires on <strong>%s</strong>.
				    </p>
				    <p style="margin:0;font-size:11px;line-height:1.5;color:#64748b;word-break:break-all;">
				      If the button does not work, open this link in your browser:<br />
				      <a href="%s" style="color:#38bdf8;">%s</a>
				    </p>
				  </div>
				</body>
				</html>
				""".formatted(
				safeInviter,
				safeWorkspace,
				safeRole,
				messageBlockHtml,
				safeUrl,
				safeExpiry,
				safeUrl,
				safeUrl);

		String textMessage = trimmedMessage.isBlank() ? "" : "\nMessage: \"" + trimmedMessage + "\"\n";
		String text = """
				Sync Engine — Workspace Collaboration Invitation

				@%s invited you to collaborate on "%s" as %s.
				%s
				Open this link to sign in (or create an account) and accept the invitation:
				%s

				This invitation expires on %s.
				""".formatted(
				inviterUsername != null ? inviterUsername : "A Sync Engine collaborator",
				workspaceName != null ? workspaceName : "Sync Engine Workspace",
				roleLabel,
				textMessage,
				acceptUrl,
				expiryLabel);

		return emailService.sendEmail(recipientEmail, recipientName, SUBJECT, html, text);
	}

	public BrevoDiagnosticResult verifyEmailServiceConnectivity() {
		return emailService.verifyConnectivity();
	}

	private static String formatRoleLabel(WorkspaceRole role) {
		if (role == null) {
			return "Editor (Member)";
		}
		return switch (role) {
			case OWNER -> "Owner";
			case ADMIN -> "Admin";
			case MEMBER -> "Editor (Member)";
			case VIEWER -> "Viewer (Read-Only)";
		};
	}

	private static String escapeHtml(String value) {
		if (value == null) {
			return "";
		}
		return value
				.replace("&", "&amp;")
				.replace("<", "&lt;")
				.replace(">", "&gt;")
				.replace("\"", "&quot;")
				.replace("'", "&#39;");
	}
}
