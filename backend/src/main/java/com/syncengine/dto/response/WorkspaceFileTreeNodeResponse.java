package com.syncengine.dto.response;

import com.syncengine.model.WorkspaceFileType;
import java.time.Instant;
import java.util.List;

public record WorkspaceFileTreeNodeResponse(
		String id,
		String workspaceId,
		String parentId,
		String name,
		String path,
		WorkspaceFileType type,
		String language,
		long revision,
		String createdBy,
		String lastModifiedBy,
		Instant createdAt,
		Instant updatedAt,
		List<WorkspaceFileTreeNodeResponse> children) {
}
