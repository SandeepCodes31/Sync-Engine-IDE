package com.syncengine.collaboration.persistence.model;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Durable document coordination metadata for a custom RGA collaborative document.
 *
 * <p>Uses {@code workspaceId:fileId} as its stable primary key so multiple backend
 * instances can allocate monotonic operation sequences and claim compaction versions
 * atomically via {@code MongoTemplate.findAndModify}.
 */
@Document(collection = "rga_documents")
@CompoundIndexes({
		@CompoundIndex(
				name = "uniq_rga_doc_ws_file",
				def = "{'workspaceId': 1, 'fileId': 1}",
				unique = true)
})
public class RgaDocumentEntity {

	@Id
	private String id;

	@Indexed(name = "idx_rga_doc_ws")
	private String workspaceId;

	private String fileId;

	private String documentName;

	private String language;

	private long latestSnapshotVersion;

	private long latestSnapshotSequence;

	private long opSequenceCounter;

	private int uncompactedOpCount;

	private long lastVisibleLength;

	private long lastMaterializedRevision;

	private String lastPersistenceStatus;

	private long latestRevisionNumber;

	private String lastRevisionContentHash;

	private Instant lastRevisionAt;

	private Instant createdAt;

	private Instant updatedAt;

	public RgaDocumentEntity() {
	}

	public RgaDocumentEntity(
			String id,
			String workspaceId,
			String fileId,
			String documentName,
			String language,
			long latestSnapshotVersion,
			long latestSnapshotSequence,
			long opSequenceCounter,
			int uncompactedOpCount,
			long lastVisibleLength,
			long lastMaterializedRevision,
			String lastPersistenceStatus,
			Instant createdAt,
			Instant updatedAt) {
		this.id = id;
		this.workspaceId = workspaceId;
		this.fileId = fileId;
		this.documentName = documentName;
		this.language = language;
		this.latestSnapshotVersion = latestSnapshotVersion;
		this.latestSnapshotSequence = latestSnapshotSequence;
		this.opSequenceCounter = opSequenceCounter;
		this.uncompactedOpCount = uncompactedOpCount;
		this.lastVisibleLength = lastVisibleLength;
		this.lastMaterializedRevision = lastMaterializedRevision;
		this.lastPersistenceStatus = lastPersistenceStatus;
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

	public String getDocumentName() {
		return documentName;
	}

	public void setDocumentName(String documentName) {
		this.documentName = documentName;
	}

	public String getLanguage() {
		return language;
	}

	public void setLanguage(String language) {
		this.language = language;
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

	public long getOpSequenceCounter() {
		return opSequenceCounter;
	}

	public void setOpSequenceCounter(long opSequenceCounter) {
		this.opSequenceCounter = opSequenceCounter;
	}

	public int getUncompactedOpCount() {
		return uncompactedOpCount;
	}

	public void setUncompactedOpCount(int uncompactedOpCount) {
		this.uncompactedOpCount = uncompactedOpCount;
	}

	public long getLastVisibleLength() {
		return lastVisibleLength;
	}

	public void setLastVisibleLength(long lastVisibleLength) {
		this.lastVisibleLength = lastVisibleLength;
	}

	public long getLastMaterializedRevision() {
		return lastMaterializedRevision;
	}

	public void setLastMaterializedRevision(long lastMaterializedRevision) {
		this.lastMaterializedRevision = lastMaterializedRevision;
	}

	public String getLastPersistenceStatus() {
		return lastPersistenceStatus;
	}

	public void setLastPersistenceStatus(String lastPersistenceStatus) {
		this.lastPersistenceStatus = lastPersistenceStatus;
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

	public long getLatestRevisionNumber() {
		return latestRevisionNumber;
	}

	public void setLatestRevisionNumber(long latestRevisionNumber) {
		this.latestRevisionNumber = latestRevisionNumber;
	}

	public String getLastRevisionContentHash() {
		return lastRevisionContentHash;
	}

	public void setLastRevisionContentHash(String lastRevisionContentHash) {
		this.lastRevisionContentHash = lastRevisionContentHash;
	}

	public Instant getLastRevisionAt() {
		return lastRevisionAt;
	}

	public void setLastRevisionAt(Instant lastRevisionAt) {
		this.lastRevisionAt = lastRevisionAt;
	}
}
