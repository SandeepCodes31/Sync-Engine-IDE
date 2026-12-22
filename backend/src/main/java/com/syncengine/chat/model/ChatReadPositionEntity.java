package com.syncengine.chat.model;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Durable per-user, per-workspace chat read watermark stored in MongoDB.
 */
@Document(collection = "chat_read_positions")
@CompoundIndexes({
		@CompoundIndex(
				name = "uniq_chat_read_ws_user",
				def = "{'workspaceId': 1, 'userId': 1}",
				unique = true)
})
public class ChatReadPositionEntity {

	@Id
	private String id;

	private String workspaceId;

	private String userId;

	private String lastReadMessageId;

	private Instant lastReadCreatedAt;

	private Instant updatedAt;

	public ChatReadPositionEntity() {
	}

	public ChatReadPositionEntity(
			String id,
			String workspaceId,
			String userId,
			String lastReadMessageId,
			Instant lastReadCreatedAt,
			Instant updatedAt) {
		this.id = id;
		this.workspaceId = workspaceId;
		this.userId = userId;
		this.lastReadMessageId = lastReadMessageId;
		this.lastReadCreatedAt = lastReadCreatedAt;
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

	public String getUserId() {
		return userId;
	}

	public void setUserId(String userId) {
		this.userId = userId;
	}

	public String getLastReadMessageId() {
		return lastReadMessageId;
	}

	public void setLastReadMessageId(String lastReadMessageId) {
		this.lastReadMessageId = lastReadMessageId;
	}

	public Instant getLastReadCreatedAt() {
		return lastReadCreatedAt;
	}

	public void setLastReadCreatedAt(Instant lastReadCreatedAt) {
		this.lastReadCreatedAt = lastReadCreatedAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	public void setUpdatedAt(Instant updatedAt) {
		this.updatedAt = updatedAt;
	}
}
