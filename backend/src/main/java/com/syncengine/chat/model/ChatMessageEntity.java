package com.syncengine.chat.model;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Durable workspace chat message persisted independently of document CRDT state and revisions.
 */
@Document(collection = "chat_messages")
@CompoundIndexes({
		@CompoundIndex(
				name = "idx_chat_ws_created_id",
				def = "{'workspaceId': 1, 'createdAt': 1, '_id': 1}"),
		@CompoundIndex(
				name = "idx_chat_ws_parent",
				def = "{'workspaceId': 1, 'parentMessageId': 1}"),
		@CompoundIndex(
				name = "uniq_chat_ws_sender_client_msg",
				def = "{'workspaceId': 1, 'senderId': 1, 'clientMessageId': 1}",
				unique = true)
})
public class ChatMessageEntity {

	@Id
	private String id;

	private String workspaceId;

	private String senderId;

	private String senderName;

	private String content;

	private ChatMessageType messageType;

	private String language;

	private String parentMessageId;

	private String clientMessageId;

	private Instant createdAt;

	private Instant updatedAt;

	private boolean edited;

	private boolean deleted;

	private String deletedByUserId;

	private Instant deletedAt;

	public ChatMessageEntity() {
	}

	public ChatMessageEntity(
			String workspaceId,
			String senderId,
			String senderName,
			String content,
			ChatMessageType messageType,
			String language,
			String parentMessageId,
			String clientMessageId,
			Instant createdAt,
			Instant updatedAt) {
		this.workspaceId = workspaceId;
		this.senderId = senderId;
		this.senderName = senderName;
		this.content = content;
		this.messageType = messageType;
		this.language = language;
		this.parentMessageId = parentMessageId;
		this.clientMessageId = clientMessageId;
		this.createdAt = createdAt;
		this.updatedAt = updatedAt;
		this.edited = false;
		this.deleted = false;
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

	public String getSenderId() {
		return senderId;
	}

	public void setSenderId(String senderId) {
		this.senderId = senderId;
	}

	public String getSenderName() {
		return senderName;
	}

	public void setSenderName(String senderName) {
		this.senderName = senderName;
	}

	public String getContent() {
		return content;
	}

	public void setContent(String content) {
		this.content = content;
	}

	public ChatMessageType getMessageType() {
		return messageType;
	}

	public void setMessageType(ChatMessageType messageType) {
		this.messageType = messageType;
	}

	public String getLanguage() {
		return language;
	}

	public void setLanguage(String language) {
		this.language = language;
	}

	public String getParentMessageId() {
		return parentMessageId;
	}

	public void setParentMessageId(String parentMessageId) {
		this.parentMessageId = parentMessageId;
	}

	public String getClientMessageId() {
		return clientMessageId;
	}

	public void setClientMessageId(String clientMessageId) {
		this.clientMessageId = clientMessageId;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public void setCreatedAt(Instant createdAt) {
		this.createdAt = createdAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	public void setUpdatedAt(Instant updatedAt) {
		this.updatedAt = updatedAt;
	}

	public boolean isEdited() {
		return edited;
	}

	public void setEdited(boolean edited) {
		this.edited = edited;
	}

	public boolean isDeleted() {
		return deleted;
	}

	public void setDeleted(boolean deleted) {
		this.deleted = deleted;
	}

	public String getDeletedByUserId() {
		return deletedByUserId;
	}

	public void setDeletedByUserId(String deletedByUserId) {
		this.deletedByUserId = deletedByUserId;
	}

	public Instant getDeletedAt() {
		return deletedAt;
	}

	public void setDeletedAt(Instant deletedAt) {
		this.deletedAt = deletedAt;
	}
}
