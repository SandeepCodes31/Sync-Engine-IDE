package com.syncengine.model;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "crdt_snapshots")
@CompoundIndexes({
	@CompoundIndex(
			name = "uniq_crdt_snapshot_ver",
			def = "{'documentId': 1, 'snapshotVersion': 1}",
			unique = true),
	@CompoundIndex(
			name = "idx_crdt_snapshot_ws_file",
			def = "{'workspaceId': 1, 'fileId': 1, 'snapshotVersion': -1}")
})
public class CrdtSnapshot {

	@Id
	private String id;

	private String documentId;

	@Indexed
	private String workspaceId;

	private String fileId;
	private long snapshotVersion;
	private long baseSequence;
	private byte[] snapshotPayload;
	private byte[] stateVector;
	private String createdBy;
	private Instant createdAt;

	public CrdtSnapshot() {
	}

	public CrdtSnapshot(
			String documentId,
			String workspaceId,
			String fileId,
			long snapshotVersion,
			long baseSequence,
			byte[] snapshotPayload,
			byte[] stateVector,
			String createdBy,
			Instant createdAt) {
		this.documentId = documentId;
		this.workspaceId = workspaceId;
		this.fileId = fileId;
		this.snapshotVersion = snapshotVersion;
		this.baseSequence = baseSequence;
		this.snapshotPayload = snapshotPayload;
		this.stateVector = stateVector;
		this.createdBy = createdBy;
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

	public long getSnapshotVersion() {
		return snapshotVersion;
	}

	public void setSnapshotVersion(long snapshotVersion) {
		this.snapshotVersion = snapshotVersion;
	}

	public long getBaseSequence() {
		return baseSequence;
	}

	public void setBaseSequence(long baseSequence) {
		this.baseSequence = baseSequence;
	}

	public byte[] getSnapshotPayload() {
		return snapshotPayload;
	}

	public void setSnapshotPayload(byte[] snapshotPayload) {
		this.snapshotPayload = snapshotPayload;
	}

	public byte[] getStateVector() {
		return stateVector;
	}

	public void setStateVector(byte[] stateVector) {
		this.stateVector = stateVector;
	}

	public String getCreatedBy() {
		return createdBy;
	}

	public void setCreatedBy(String createdBy) {
		this.createdBy = createdBy;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public void setCreatedAt(Instant createdAt) {
		this.createdAt = createdAt;
	}
}
