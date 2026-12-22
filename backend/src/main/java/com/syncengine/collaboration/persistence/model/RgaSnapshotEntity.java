package com.syncengine.collaboration.persistence.model;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Durable RGA CRDT state snapshot encoded using Phase 8 {@code DocumentSerializer} JSON.
 * Captures elements (including tombstones), version vector, local counter, applied
 * operation IDs, and pending dependency operations at a monotonic {@code baseSequence}.
 */
@Document(collection = "rga_snapshots")
@CompoundIndexes({
		@CompoundIndex(
				name = "uniq_rga_snap_doc_ver",
				def = "{'documentId': 1, 'snapshotVersion': 1}",
				unique = true),
		@CompoundIndex(
				name = "idx_rga_snap_doc_seq",
				def = "{'documentId': 1, 'baseSequence': -1}"),
		@CompoundIndex(
				name = "idx_rga_snap_ws_file",
				def = "{'workspaceId': 1, 'fileId': 1}")
})
public class RgaSnapshotEntity {

	@Id
	private String id;

	private String documentId;

	private String workspaceId;

	private String fileId;

	private long snapshotVersion;

	private long baseSequence;

	private String snapshotJson;

	private int elementCount;

	private int visibleLength;

	private String createdBy;

	private Instant createdAt;

	public RgaSnapshotEntity() {
	}

	public RgaSnapshotEntity(
			String documentId,
			String workspaceId,
			String fileId,
			long snapshotVersion,
			long baseSequence,
			String snapshotJson,
			int elementCount,
			int visibleLength,
			String createdBy,
			Instant createdAt) {
		this.documentId = documentId;
		this.workspaceId = workspaceId;
		this.fileId = fileId;
		this.snapshotVersion = snapshotVersion;
		this.baseSequence = baseSequence;
		this.snapshotJson = snapshotJson;
		this.elementCount = elementCount;
		this.visibleLength = visibleLength;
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

	public String getSnapshotJson() {
		return snapshotJson;
	}

	public void setSnapshotJson(String snapshotJson) {
		this.snapshotJson = snapshotJson;
	}

	public int getElementCount() {
		return elementCount;
	}

	public void setElementCount(int elementCount) {
		this.elementCount = elementCount;
	}

	public int getVisibleLength() {
		return visibleLength;
	}

	public void setVisibleLength(int visibleLength) {
		this.visibleLength = visibleLength;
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
