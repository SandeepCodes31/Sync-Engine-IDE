package com.syncengine.activity.model;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Durable MongoDB audit record for chronological workspace, file, document, revision,
 * sharing, membership, and collaboration activity events.
 */
@Document(collection = "workspace_activities")
@CompoundIndexes({
	@CompoundIndex(
			name = "idx_activity_ws_created",
			def = "{'workspaceId': 1, 'createdAt': -1}"),
	@CompoundIndex(
			name = "idx_activity_actor_created",
			def = "{'actorUserId': 1, 'createdAt': -1}"),
	@CompoundIndex(
			name = "idx_activity_type_created",
			def = "{'eventType': 1, 'createdAt': -1}"),
	@CompoundIndex(
			name = "idx_activity_ws_cat_created",
			def = "{'workspaceId': 1, 'category': 1, 'createdAt': -1}"),
	@CompoundIndex(
			name = "idx_activity_created_desc",
			def = "{'createdAt': -1}")
})
public class WorkspaceActivityEntity {

	@Id
	private String id;

	@Indexed
	private String workspaceId;

	private String workspaceName;

	@Indexed
	private String actorUserId;

	private String actorDisplayName;
	private String actorAvatarInitials;

	@Indexed
	private WorkspaceActivityType eventType;

	private WorkspaceActivityCategory category;
	private String action;
	private String description;
	private String resourceType;
	private String resourceId;
	private String resourceName;
	private String previousResourceName;
	private String targetUserId;
	private String targetDisplayName;
	private Map<String, Object> metadata = new LinkedHashMap<>();
	private Instant updatedAt;

	@Indexed
	private Instant createdAt;

	public WorkspaceActivityEntity() {
	}

	public WorkspaceActivityEntity(
			String workspaceId,
			String workspaceName,
			String actorUserId,
			String actorDisplayName,
			String actorAvatarInitials,
			WorkspaceActivityType eventType,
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
		this.workspaceId = workspaceId;
		this.workspaceName = workspaceName;
		this.actorUserId = actorUserId;
		this.actorDisplayName = actorDisplayName;
		this.actorAvatarInitials = actorAvatarInitials;
		this.eventType = eventType;
		this.category = eventType != null ? eventType.getCategory() : WorkspaceActivityCategory.WORKSPACE;
		this.action = action;
		this.description = description;
		this.resourceType = resourceType;
		this.resourceId = resourceId;
		this.resourceName = resourceName;
		this.previousResourceName = previousResourceName;
		this.targetUserId = targetUserId;
		this.targetDisplayName = targetDisplayName;
		this.metadata = metadata != null ? new LinkedHashMap<>(metadata) : new LinkedHashMap<>();
		this.createdAt = createdAt;
		this.updatedAt = updatedAt;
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

	public String getActorUserId() {
		return actorUserId;
	}

	public void setActorUserId(String actorUserId) {
		this.actorUserId = actorUserId;
	}

	public String getActorDisplayName() {
		return actorDisplayName;
	}

	public void setActorDisplayName(String actorDisplayName) {
		this.actorDisplayName = actorDisplayName;
	}

	public String getActorAvatarInitials() {
		return actorAvatarInitials;
	}

	public void setActorAvatarInitials(String actorAvatarInitials) {
		this.actorAvatarInitials = actorAvatarInitials;
	}

	public WorkspaceActivityType getEventType() {
		return eventType;
	}

	public void setEventType(WorkspaceActivityType eventType) {
		this.eventType = eventType;
		if (eventType != null) {
			this.category = eventType.getCategory();
		}
	}

	public WorkspaceActivityCategory getCategory() {
		return category;
	}

	public void setCategory(WorkspaceActivityCategory category) {
		this.category = category;
	}

	public String getAction() {
		return action;
	}

	public void setAction(String action) {
		this.action = action;
	}

	public String getDescription() {
		return description;
	}

	public void setDescription(String description) {
		this.description = description;
	}

	public String getResourceType() {
		return resourceType;
	}

	public void setResourceType(String resourceType) {
		this.resourceType = resourceType;
	}

	public String getResourceId() {
		return resourceId;
	}

	public void setResourceId(String resourceId) {
		this.resourceId = resourceId;
	}

	public String getResourceName() {
		return resourceName;
	}

	public void setResourceName(String resourceName) {
		this.resourceName = resourceName;
	}

	public String getPreviousResourceName() {
		return previousResourceName;
	}

	public void setPreviousResourceName(String previousResourceName) {
		this.previousResourceName = previousResourceName;
	}

	public String getTargetUserId() {
		return targetUserId;
	}

	public void setTargetUserId(String targetUserId) {
		this.targetUserId = targetUserId;
	}

	public String getTargetDisplayName() {
		return targetDisplayName;
	}

	public void setTargetDisplayName(String targetDisplayName) {
		this.targetDisplayName = targetDisplayName;
	}

	public Map<String, Object> getMetadata() {
		return metadata;
	}

	public void setMetadata(Map<String, Object> metadata) {
		this.metadata = metadata != null ? new LinkedHashMap<>(metadata) : new LinkedHashMap<>();
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	public void setUpdatedAt(Instant updatedAt) {
		this.updatedAt = updatedAt;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public void setCreatedAt(Instant createdAt) {
		this.createdAt = createdAt;
	}
}
