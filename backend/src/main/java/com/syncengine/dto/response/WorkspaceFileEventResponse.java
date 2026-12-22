package com.syncengine.dto.response;

import com.syncengine.model.WorkspaceFileType;
import java.time.Instant;
import java.util.Collection;

public record WorkspaceFileEventResponse(
		String eventType,
		String workspaceId,
		String fileId,
		String parentId,
		String name,
		String path,
		WorkspaceFileType itemType,
		String language,
		long revision,
		Collection<String> affectedIds,
		String actorId,
		String actorUsername,
		Instant timestamp) {
}
