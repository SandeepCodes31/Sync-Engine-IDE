package com.syncengine.model;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "crdt_documents")
@CompoundIndex(
		name = "uniq_crdt_doc_ws_file",
		def = "{'workspaceId': 1, 'fileId': 1}",
		unique = true)
public class CrdtDocumentMetadata {

	@Id
	private String id;

	@Indexed
	private String workspaceId;

	private String fileId;
	private boolean initialized;
	private long latestSnapshotVersion;
	private long latestSnapshotSequence;
	private long updateSequence;
	private int uncompactedUpdateCount;
	private long materializedSequence;
	private Instant createdAt;
	private Instant updatedAt;

	public CrdtDocumentMetadata() {
	}

	public CrdtDocumentMetadata(
			String id,
			String workspaceId,
			String fileId,
			boolean initialized,
			Instant createdAt,
			Instant updatedAt) {
		this.id = id;
		this.workspaceId = workspaceId;
		this.fileId = fileId;
		this.initialized = initialized;
		this.latestSnapshotVersion = 0L;
		this.latestSnapshotSequence = 0L;
		this.updateSequence = 0L;
		this.uncompactedUpdateCount = 0;
		this.materializedSequence = 0L;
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

	public String getFileId() {
		return fileId;
	}

	public void setFileId(String fileId) {
		this.fileId = fileId;
	}

	public boolean isInitialized() {
		return initialized;
	}

	public void setInitialized(boolean initialized) {
		this.initialized = initialized;
	}

	public long getLatestSnapshotVersion() {
		return latestSnapshotVersion;
	}

	public void setLatestSnapshotVersion(long latestSnapshotVersion) {
		this.latestSnapshotVersion = latestSnapshotVersion;
	}

	public long getLatestSnapshotSequence() {
		return latestSnapshotSequence;
	}

	public void setLatestSnapshotSequence(long latestSnapshotSequence) {
		this.latestSnapshotSequence = latestSnapshotSequence;
	}

	public long getUpdateSequence() {
		return updateSequence;
	}

	public void setUpdateSequence(long updateSequence) {
		this.updateSequence = updateSequence;
	}

	public int getUncompactedUpdateCount() {
		return uncompactedUpdateCount;
	}

	public void setUncompactedUpdateCount(int uncompactedUpdateCount) {
		this.uncompactedUpdateCount = uncompactedUpdateCount;
	}

	public long getMaterializedSequence() {
		return materializedSequence;
	}

	public void setMaterializedSequence(long materializedSequence) {
		this.materializedSequence = materializedSequence;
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
}
