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
			def = "{'workspaceId': 1, 'inviteeUserId': 1, 'status': 1}")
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
	private String inviteeEmail;
	private WorkspaceRole role;
	private WorkspaceInvitationStatus status;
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
}
