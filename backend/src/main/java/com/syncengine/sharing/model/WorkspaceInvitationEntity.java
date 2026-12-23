package com.syncengine.sharing.model;

import com.syncengine.model.WorkspaceRole;
import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Durable MongoDB invitation record governing pending and historical workspace collaboration invites.
 */
@Document(collection = "workspace_invitations")
@CompoundIndexes({
	@CompoundIndex(
			name = "idx_inv_workspace_status_created",
			def = "{'workspaceId': 1, 'status': 1, 'createdAt': -1}"),
	@CompoundIndex(
			name = "idx_inv_invitee_status_created",
			def = "{'inviteeUserId': 1, 'status': 1, 'createdAt': -1}"),
	@CompoundIndex(
			name = "idx_inv_workspace_invitee_status",
			def = "{'workspaceId': 1, 'inviteeUserId': 1, 'status': 1}"),
	@CompoundIndex(
			name = "idx_inv_workspace_email_status",
			def = "{'workspaceId': 1, 'inviteeEmail': 1, 'status': 1}"),
	@CompoundIndex(
			name = "idx_inv_email_status_created",
			def = "{'inviteeEmail': 1, 'status': 1, 'createdAt': -1}")
})
public class WorkspaceInvitationEntity {

	@Id
	private String id;

	@Indexed
	private String workspaceId;

	private String workspaceName;
	private String inviterUserId;
	private String inviterUsername;

	@Indexed
	private String inviteeUserId;

	private String inviteeUsername;

	@Indexed
	private String inviteeEmail;

	private WorkspaceInvitationType invitationType = WorkspaceInvitationType.DIRECT_USER;
	private WorkspaceRole role;
	private WorkspaceInvitationStatus status;
	private String personalMessage;

	@Indexed(unique = true, sparse = true)
	private String tokenHash;

	private boolean reusable;
	private int useCount;
	private boolean emailSent;
	private Instant emailSentAt;
	private String emailDeliveryStatus = "NOT_APPLICABLE";
	private String emailError;
	private int resendCount;
	private Instant lastSentAt;
	private Instant createdAt;
	private Instant expiresAt;
	private Instant respondedAt;

	public WorkspaceInvitationEntity() {
	}

	public WorkspaceInvitationEntity(
			String workspaceId,
			String workspaceName,
			String inviterUserId,
			String inviterUsername,
			String inviteeUserId,
			String inviteeUsername,
			String inviteeEmail,
			WorkspaceRole role,
			WorkspaceInvitationStatus status,
			Instant createdAt,
			Instant expiresAt) {
		this.workspaceId = workspaceId;
		this.workspaceName = workspaceName;
		this.inviterUserId = inviterUserId;
		this.inviterUsername = inviterUsername;
		this.inviteeUserId = inviteeUserId;
		this.inviteeUsername = inviteeUsername;
		this.inviteeEmail = inviteeEmail;
		this.role = role;
		this.status = status;
		this.createdAt = createdAt;
		this.expiresAt = expiresAt;
	}

	public String getId() {
		return id;
	}

	public void setId(String id) {
		this.id = id;
	}

	public String getWorkspaceId() {
		return workspaceId;
	}

	public void setWorkspaceId(String workspaceId) {
		this.workspaceId = workspaceId;
	}

	public String getWorkspaceName() {
		return workspaceName;
	}

	public void setWorkspaceName(String workspaceName) {
		this.workspaceName = workspaceName;
	}

	public String getInviterUserId() {
		return inviterUserId;
	}

	public void setInviterUserId(String inviterUserId) {
		this.inviterUserId = inviterUserId;
	}

	public String getInviterUsername() {
		return inviterUsername;
	}

	public void setInviterUsername(String inviterUsername) {
		this.inviterUsername = inviterUsername;
	}

	public String getInviteeUserId() {
		return inviteeUserId;
	}

	public void setInviteeUserId(String inviteeUserId) {
		this.inviteeUserId = inviteeUserId;
	}

	public String getInviteeUsername() {
		return inviteeUsername;
	}

	public void setInviteeUsername(String inviteeUsername) {
		this.inviteeUsername = inviteeUsername;
	}

	public String getInviteeEmail() {
		return inviteeEmail;
	}

	public void setInviteeEmail(String inviteeEmail) {
		this.inviteeEmail = inviteeEmail;
	}

	public WorkspaceRole getRole() {
		return role;
	}

	public void setRole(WorkspaceRole role) {
		this.role = role;
	}

	public WorkspaceInvitationStatus getStatus() {
		return status;
	}

	public void setStatus(WorkspaceInvitationStatus status) {
		this.status = status;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public void setCreatedAt(Instant createdAt) {
		this.createdAt = createdAt;
	}

	public Instant getExpiresAt() {
		return expiresAt;
	}

	public void setExpiresAt(Instant expiresAt) {
		this.expiresAt = expiresAt;
	}

	public Instant getRespondedAt() {
		return respondedAt;
	}

	public void setRespondedAt(Instant respondedAt) {
		this.respondedAt = respondedAt;
	}

	public WorkspaceInvitationType getInvitationType() {
		return invitationType;
	}

	public void setInvitationType(WorkspaceInvitationType invitationType) {
		this.invitationType = invitationType;
	}

	public String getPersonalMessage() {
		return personalMessage;
	}

	public void setPersonalMessage(String personalMessage) {
		this.personalMessage = personalMessage;
	}

	public String getTokenHash() {
		return tokenHash;
	}

	public void setTokenHash(String tokenHash) {
		this.tokenHash = tokenHash;
	}

	public boolean isReusable() {
		return reusable;
	}

	public void setReusable(boolean reusable) {
		this.reusable = reusable;
	}

	public int getUseCount() {
		return useCount;
	}

	public void setUseCount(int useCount) {
		this.useCount = useCount;
	}

	public boolean isEmailSent() {
		return emailSent;
	}

	public void setEmailSent(boolean emailSent) {
		this.emailSent = emailSent;
	}

	public Instant getEmailSentAt() {
		return emailSentAt;
	}

	public void setEmailSentAt(Instant emailSentAt) {
		this.emailSentAt = emailSentAt;
	}

	public String getEmailDeliveryStatus() {
		return emailDeliveryStatus;
	}

	public void setEmailDeliveryStatus(String emailDeliveryStatus) {
		this.emailDeliveryStatus = emailDeliveryStatus;
	}

	public String getEmailError() {
		return emailError;
	}

	public void setEmailError(String emailError) {
		this.emailError = emailError;
	}

	public int getResendCount() {
		return resendCount;
	}

	public void setResendCount(int resendCount) {
		this.resendCount = resendCount;
	}

	public Instant getLastSentAt() {
		return lastSentAt;
	}

	public void setLastSentAt(Instant lastSentAt) {
		this.lastSentAt = lastSentAt;
	}
}
