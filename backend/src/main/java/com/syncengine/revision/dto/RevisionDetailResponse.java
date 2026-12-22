package com.syncengine.revision.dto;

import com.syncengine.revision.model.RevisionAuthorType;
import com.syncengine.revision.model.RevisionType;
import java.time.Instant;

/**
 * Full immutable revision payload including historical text content and integrity verification flag.
 */
public record RevisionDetailResponse(
		String id,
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
		boolean integrityVerified,
		long byteSize,
		int lineCount,
		int visibleLength,
		long crdtSequence,
		long fileRevision,
		int sourceOperationCount,
		String parentRevisionId,
		String restoredFromRevisionId,
		Long restoredFromRevisionNumber,
		Instant createdAt) {
}
