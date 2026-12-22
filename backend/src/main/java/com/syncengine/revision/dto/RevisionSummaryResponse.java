package com.syncengine.revision.dto;

import com.syncengine.revision.model.RevisionAuthorType;
import com.syncengine.revision.model.RevisionType;
import java.time.Instant;

/**
 * Summary metadata for one historical revision returned in paginated lists and diff headers.
 */
public record RevisionSummaryResponse(
		String id,
		String workspaceId,
		String fileId,
		long revisionNumber,
		String authorId,
		String authorDisplayName,
		RevisionAuthorType authorType,
		RevisionType type,
		String message,
		String contentSha256,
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
