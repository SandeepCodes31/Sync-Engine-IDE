package com.syncengine.dto.response;

import com.syncengine.model.WorkspaceRole;
import java.time.Instant;

public record WorkspaceSummaryResponse(
		String id,
		String name,
		String description,
		String ownerId,
		WorkspaceRole currentUserRole,
		int memberCount,
		Instant createdAt,
		Instant updatedAt) {
}
