package com.syncengine.dto.response;

import com.syncengine.model.WorkspaceFileType;
import java.time.Instant;

public record WorkspaceFileResponse(
		String id,
		String workspaceId,
		String parentId,
		String name,
		String path,
		WorkspaceFileType type,
		String language,
		String content,
		long revision,
		String createdBy,
		String lastModifiedBy,
		Instant createdAt,
		Instant updatedAt) {
}
