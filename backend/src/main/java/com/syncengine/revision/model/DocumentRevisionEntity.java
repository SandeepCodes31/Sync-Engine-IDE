package com.syncengine.revision.model;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Immutable historical revision record stored in MongoDB for durable document version history,
 * line-level diff comparison, read-only inspection, and safe CRDT-compatible restoration.
 */
@Document(collection = "document_revisions")
@CompoundIndexes({
		@CompoundIndex(
				name = "uniq_doc_rev_number",
				def = "{'documentId': 1, 'revisionNumber': 1}",
				unique = true),
		@CompoundIndex(
				name = "idx_doc_rev_ws_file_num",
				def = "{'workspaceId': 1, 'fileId': 1, 'revisionNumber': -1}"),
		@CompoundIndex(
				name = "idx_doc_rev_doc_created",
				def = "{'documentId': 1, 'createdAt': -1}")
})
public class DocumentRevisionEntity {

	@Id
	private String id;

	private String documentId;

	private String workspaceId;

	private String fileId;

	private long revisionNumber;

	private String authorId;

	private String authorDisplayName;

	private RevisionAuthorType authorType;

	private RevisionType type;

	private String message;

	private String content;

	private String contentSha256;

	private long byteSize;

	private int lineCount;

	private int visibleLength;

	private long crdtSequence;

	private long rgaSnapshotVersion;

	private long fileRevision;

	private int sourceOperationCount;

	private String parentRevisionId;

	private String restoredFromRevisionId;

	private Long restoredFromRevisionNumber;

	private String createdByInstanceId;

	private Instant createdAt;

	public DocumentRevisionEntity() {
	}

	public DocumentRevisionEntity(
			String documentId,
			String workspaceId,
			String fileId,
			long revisionNumber,
			String authorId,
			String authorDisplayName,
			RevisionAuthorType authorType,
			RevisionType type,
			String message,
			String content,
			String contentSha256,
			long byteSize,
			int lineCount,
			int visibleLength,
			long crdtSequence,
			long rgaSnapshotVersion,
			long fileRevision,
			int sourceOperationCount,
			String parentRevisionId,
			String restoredFromRevisionId,
			Long restoredFromRevisionNumber,
			String createdByInstanceId,
			Instant createdAt) {
		this.documentId = documentId;
		this.workspaceId = workspaceId;
		this.fileId = fileId;
		this.revisionNumber = revisionNumber;
		this.authorId = authorId;
		this.authorDisplayName = authorDisplayName;
		this.authorType = authorType;
		this.type = type;
		this.message = message;
		this.content = content;
		this.contentSha256 = contentSha256;
		this.byteSize = byteSize;
		this.lineCount = lineCount;
		this.visibleLength = visibleLength;
		this.crdtSequence = crdtSequence;
		this.rgaSnapshotVersion = rgaSnapshotVersion;
		this.fileRevision = fileRevision;
		this.sourceOperationCount = sourceOperationCount;
		this.parentRevisionId = parentRevisionId;
		this.restoredFromRevisionId = restoredFromRevisionId;
		this.restoredFromRevisionNumber = restoredFromRevisionNumber;
		this.createdByInstanceId = createdByInstanceId;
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

	public String getWorkspaceId() {
		return workspaceId;
	}

	public String getFileId() {
		return fileId;
	}

	public long getRevisionNumber() {
		return revisionNumber;
	}

	public String getAuthorId() {
		return authorId;
	}

	public String getAuthorDisplayName() {
		return authorDisplayName;
	}

	public RevisionAuthorType getAuthorType() {
		return authorType;
	}

	public RevisionType getType() {
		return type;
	}

	public String getMessage() {
		return message;
	}

	public String getContent() {
		return content;
	}

	public String getContentSha256() {
		return contentSha256;
	}

	public long getByteSize() {
		return byteSize;
	}

	public int getLineCount() {
		return lineCount;
	}

	public int getVisibleLength() {
		return visibleLength;
	}

	public long getCrdtSequence() {
		return crdtSequence;
	}

	public long getRgaSnapshotVersion() {
		return rgaSnapshotVersion;
	}

	public long getFileRevision() {
		return fileRevision;
	}

	public int getSourceOperationCount() {
		return sourceOperationCount;
	}

	public String getParentRevisionId() {
		return parentRevisionId;
	}

	public String getRestoredFromRevisionId() {
		return restoredFromRevisionId;
	}

	public Long getRestoredFromRevisionNumber() {
		return restoredFromRevisionNumber;
	}

	public String getCreatedByInstanceId() {
		return createdByInstanceId;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}
}
