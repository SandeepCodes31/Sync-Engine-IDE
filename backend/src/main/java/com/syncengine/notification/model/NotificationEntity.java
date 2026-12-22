package com.syncengine.notification.model;

import com.syncengine.model.WorkspaceRole;
import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Durable user-scoped notification record stored in MongoDB and pushed over WebSocket/Redis.
 */
@Document(collection = "notifications")
@CompoundIndexes({
	@CompoundIndex(
			name = "idx_notif_recipient_created",
			def = "{'recipientUserId': 1, 'createdAt': -1}"),
	@CompoundIndex(
			name = "idx_notif_recipient_read_created",
			def = "{'recipientUserId': 1, 'read': 1, 'createdAt': -1}")
})
public class NotificationEntity {

	@Id
	private String id;

	@Indexed
	private String recipientUserId;

	private NotificationType type;
	private String title;
	private String message;

	@Indexed
	private String workspaceId;

	private String workspaceName;
	private String invitationId;
	private String actorUserId;
	private String actorUsername;
	private WorkspaceRole role;
	private boolean read;
	private Instant readAt;
	private Instant createdAt;

	public NotificationEntity() {
	}

	public NotificationEntity(
			String recipientUserId,
			NotificationType type,
			String title,
			String message,
			String workspaceId,
			String workspaceName,
			String invitationId,
			String actorUserId,
			String actorUsername,
			WorkspaceRole role,
			Instant createdAt) {
		this.recipientUserId = recipientUserId;
		this.type = type;
		this.title = title;
		this.message = message;
		this.workspaceId = workspaceId;
		this.workspaceName = workspaceName;
		this.invitationId = invitationId;
		this.actorUserId = actorUserId;
		this.actorUsername = actorUsername;
		this.role = role;
		this.read = false;
		this.createdAt = createdAt;
	}

	public String getId() {
		return id;
	}

	public void setId(String id) {
		this.id = id;
	}

	public String getRecipientUserId() {
		return recipientUserId;
	}

	public void setRecipientUserId(String recipientUserId) {
		this.recipientUserId = recipientUserId;
	}

	public NotificationType getType() {
		return type;
	}

	public void setType(NotificationType type) {
		this.type = type;
	}

	public String getTitle() {
		return title;
	}

	public void setTitle(String title) {
		this.title = title;
	}

	public String getMessage() {
		return message;
	}

	public void setMessage(String message) {
		this.message = message;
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

	public String getInvitationId() {
		return invitationId;
	}

	public void setInvitationId(String invitationId) {
		this.invitationId = invitationId;
	}

	public String getActorUserId() {
		return actorUserId;
	}

	public void setActorUserId(String actorUserId) {
		this.actorUserId = actorUserId;
	}

	public String getActorUsername() {
		return actorUsername;
	}

	public void setActorUsername(String actorUsername) {
		this.actorUsername = actorUsername;
	}

	public WorkspaceRole getRole() {
		return role;
	}

	public void setRole(WorkspaceRole role) {
		this.role = role;
	}

	public boolean isRead() {
		return read;
	}

	public void setRead(boolean read) {
		this.read = read;
	}

	public Instant getReadAt() {
		return readAt;
	}

	public void setReadAt(Instant readAt) {
		this.readAt = readAt;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public void setCreatedAt(Instant createdAt) {
		this.createdAt = createdAt;
	}
}
