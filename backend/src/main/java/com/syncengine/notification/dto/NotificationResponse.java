package com.syncengine.notification.dto;

import com.syncengine.model.WorkspaceRole;
import com.syncengine.notification.model.NotificationEntity;
import com.syncengine.notification.model.NotificationType;
import java.time.Instant;

public record NotificationResponse(
		String id,
		NotificationType type,
		String title,
		String message,
		String workspaceId,
		String workspaceName,
		String invitationId,
		String actorUserId,
		String actorUsername,
		WorkspaceRole role,
		boolean read,
		Instant readAt,
		Instant createdAt) {

	public static NotificationResponse from(NotificationEntity entity) {
		return new NotificationResponse(
				entity.getId(),
				entity.getType(),
				entity.getTitle(),
				entity.getMessage(),
				entity.getWorkspaceId(),
				entity.getWorkspaceName(),
				entity.getInvitationId(),
				entity.getActorUserId(),
				entity.getActorUsername(),
				entity.getRole(),
				entity.isRead(),
				entity.getReadAt(),
				entity.getCreatedAt());
	}
}
