package com.syncengine.activity.dto;

import com.syncengine.activity.model.WorkspaceActivityCategory;
import com.syncengine.activity.model.WorkspaceActivityEntity;
import com.syncengine.activity.model.WorkspaceActivityType;
import java.time.Instant;
import java.util.Map;

public record ActivityResponse(
		String id,
		String activityId,
		String workspaceId,
		String workspaceName,
		String actorUserId,
		String actorDisplayName,
		String actorAvatarInitials,
		WorkspaceActivityType eventType,
		WorkspaceActivityCategory category,
		String action,
		String description,
		String resourceType,
		String resourceId,
		String resourceName,
		String previousResourceName,
		String targetUserId,
		String targetDisplayName,
		Map<String, Object> metadata,
		Instant createdAt,
		Instant updatedAt) {

	public static ActivityResponse from(WorkspaceActivityEntity entity) {
		return new ActivityResponse(
				entity.getId(),
				entity.getId(),
				entity.getWorkspaceId(),
				entity.getWorkspaceName(),
				entity.getActorUserId(),
				entity.getActorDisplayName(),
				entity.getActorAvatarInitials(),
				entity.getEventType(),
				entity.getCategory(),
				entity.getAction(),
				entity.getDescription(),
				entity.getResourceType(),
				entity.getResourceId(),
				entity.getResourceName(),
				entity.getPreviousResourceName(),
				entity.getTargetUserId(),
				entity.getTargetDisplayName(),
				entity.getMetadata() != null ? Map.copyOf(entity.getMetadata()) : Map.of(),
				entity.getCreatedAt(),
				entity.getUpdatedAt());
	}
}
