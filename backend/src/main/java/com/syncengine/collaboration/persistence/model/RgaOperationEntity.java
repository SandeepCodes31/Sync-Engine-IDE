package com.syncengine.collaboration.persistence.model;

import com.syncengine.crdt.model.CrdtOperation;
import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Append-only durable RGA CRDT operation record stored in MongoDB.
 * Unique {@code (documentId, operationId)} guarantees cross-instance and retry idempotency.
 */
@Document(collection = "rga_operations")
@CompoundIndexes({
		@CompoundIndex(
				name = "uniq_rga_op_doc_opid",
				def = "{'documentId': 1, 'operationId': 1}",
				unique = true),
		@CompoundIndex(
				name = "uniq_rga_op_doc_seq",
				def = "{'documentId': 1, 'sequence': 1}",
				unique = true),
		@CompoundIndex(
				name = "idx_rga_op_ws_file_seq",
				def = "{'workspaceId': 1, 'fileId': 1, 'sequence': 1}")
})
public class RgaOperationEntity {

	@Id
	private String id;

	private String documentId;

	private String workspaceId;

	private String fileId;

	private long sequence;

	private String operationId;

	private CrdtOperation operation;

	private String senderUserId;

	private String senderConnectionId;

	private String sourceInstanceId;

	private Instant createdAt;

	public RgaOperationEntity() {
	}

	public RgaOperationEntity(
			String documentId,
			String workspaceId,
			String fileId,
			long sequence,
			String operationId,
			CrdtOperation operation,
			String senderUserId,
			String senderConnectionId,
			String sourceInstanceId,
			Instant createdAt) {
		this.documentId = documentId;
		this.workspaceId = workspaceId;
		this.fileId = fileId;
		this.sequence = sequence;
		this.operationId = operationId;
		this.operation = operation;
		this.senderUserId = senderUserId;
		this.senderConnectionId = senderConnectionId;
		this.sourceInstanceId = sourceInstanceId;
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

	public String getOperationId() {
		return operationId;
	}

	public void setOperationId(String operationId) {
		this.operationId = operationId;
	}

	public CrdtOperation getOperation() {
		return operation;
	}

	public void setOperation(CrdtOperation operation) {
		this.operation = operation;
	}

	public String getSenderUserId() {
		return senderUserId;
	}

	public void setSenderUserId(String senderUserId) {
		this.senderUserId = senderUserId;
	}

	public String getSenderConnectionId() {
		return senderConnectionId;
	}

	public void setSenderConnectionId(String senderConnectionId) {
		this.senderConnectionId = senderConnectionId;
	}

	public String getSourceInstanceId() {
		return sourceInstanceId;
	}

	public void setSourceInstanceId(String sourceInstanceId) {
		this.sourceInstanceId = sourceInstanceId;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public void setCreatedAt(Instant createdAt) {
		this.createdAt = createdAt;
	}
}
