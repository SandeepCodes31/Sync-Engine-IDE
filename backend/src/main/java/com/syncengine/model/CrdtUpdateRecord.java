package com.syncengine.model;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "crdt_updates")
@CompoundIndexes({
	@CompoundIndex(
			name = "uniq_crdt_update_id",
			def = "{'documentId': 1, 'updateId': 1}",
			unique = true),
	@CompoundIndex(
			name = "uniq_crdt_update_seq",
			def = "{'documentId': 1, 'sequence': 1}",
			unique = true),
	@CompoundIndex(
			name = "idx_crdt_update_ws_file_seq",
			def = "{'workspaceId': 1, 'fileId': 1, 'sequence': 1}")
})
public class CrdtUpdateRecord {

	@Id
	private String id;

	private String documentId;

	@Indexed
	private String workspaceId;

	private String fileId;
	private long sequence;
	private String updateId;
	private byte[] updatePayload;
	private String senderId;
	private String clientSessionId;
	private Instant createdAt;

	public CrdtUpdateRecord() {
	}

	public CrdtUpdateRecord(
			String documentId,
			String workspaceId,
			String fileId,
			long sequence,
			String updateId,
			byte[] updatePayload,
			String senderId,
			String clientSessionId,
			Instant createdAt) {
		this.documentId = documentId;
		this.workspaceId = workspaceId;
		this.fileId = fileId;
		this.sequence = sequence;
		this.updateId = updateId;
		this.updatePayload = updatePayload;
		this.senderId = senderId;
		this.clientSessionId = clientSessionId;
		this.createdAt = createdAt;
	}

	public String getId() {
		return id;
	}

	public void setId(String id) {
		this.id = id;
	}

	public String getDocumentId() {
		return documentId;
	}

	public void setDocumentId(String documentId) {
		this.documentId = documentId;
	}

	public String getWorkspaceId() {
		return workspaceId;
	}

	public void setWorkspaceId(String workspaceId) {
		this.workspaceId = workspaceId;
	}

	public String getFileId() {
		return fileId;
	}

	public void setFileId(String fileId) {
		this.fileId = fileId;
	}

	public long getSequence() {
		return sequence;
	}

	public void setSequence(long sequence) {
		this.sequence = sequence;
	}

	public String getUpdateId() {
		return updateId;
	}

	public void setUpdateId(String updateId) {
		this.updateId = updateId;
	}

	public byte[] getUpdatePayload() {
		return updatePayload;
	}

	public void setUpdatePayload(byte[] updatePayload) {
		this.updatePayload = updatePayload;
	}

	public String getSenderId() {
		return senderId;
	}

	public void setSenderId(String senderId) {
		this.senderId = senderId;
	}

	public String getClientSessionId() {
		return clientSessionId;
	}

	public void setClientSessionId(String clientSessionId) {
		this.clientSessionId = clientSessionId;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public void setCreatedAt(Instant createdAt) {
		this.createdAt = createdAt;
	}
}
