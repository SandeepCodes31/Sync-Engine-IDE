package com.syncengine.revision.repository;

import com.syncengine.revision.model.DocumentRevisionEntity;
import com.syncengine.revision.model.RevisionAuthorType;
import com.syncengine.revision.model.RevisionType;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;

public interface DocumentRevisionRepository extends MongoRepository<DocumentRevisionEntity, String> {

	/**
	 * Lightweight projection excluding {@code content} so paginated revision list endpoints
	 * avoid transferring full document payloads until a revision is selected for preview or diff.
	 */
	interface SummaryView {
		String getId();
		String getDocumentId();
		String getWorkspaceId();
		String getFileId();
		long getRevisionNumber();
		String getAuthorId();
		String getAuthorDisplayName();
		RevisionAuthorType getAuthorType();
		RevisionType getType();
		String getMessage();
		String getContentSha256();
		long getByteSize();
		int getLineCount();
		int getVisibleLength();
		long getCrdtSequence();
		long getFileRevision();
		int getSourceOperationCount();
		String getParentRevisionId();
		String getRestoredFromRevisionId();
		Long getRestoredFromRevisionNumber();
		Instant getCreatedAt();
	}

	@Query(
			value = "{'workspaceId': ?0, 'fileId': ?1}",
			fields = "{'content': 0}")
	Page<SummaryView> findSummariesByWorkspaceIdAndFileId(
			String workspaceId, String fileId, Pageable pageable);

	Optional<DocumentRevisionEntity> findByIdAndWorkspaceIdAndFileId(
			String id, String workspaceId, String fileId);

	Optional<DocumentRevisionEntity> findTopByDocumentIdOrderByRevisionNumberDesc(String documentId);

	Optional<DocumentRevisionEntity> findByDocumentIdAndRevisionNumber(String documentId, long revisionNumber);

	boolean existsByDocumentId(String documentId);

	long countByDocumentId(String documentId);

	void deleteByWorkspaceId(String workspaceId);

	void deleteByWorkspaceIdAndFileIdIn(String workspaceId, Collection<String> fileIds);
}
