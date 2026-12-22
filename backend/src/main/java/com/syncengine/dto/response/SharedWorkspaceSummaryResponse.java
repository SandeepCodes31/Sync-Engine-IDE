package com.syncengine.dto.response;

import com.syncengine.model.WorkspaceRole;
import java.time.Instant;
import java.util.List;

public record SharedWorkspaceSummaryResponse(
		String id,
		String name,
		String description,
		String ownerId,
		String ownerUsername,
		String ownerInitials,
		WorkspaceRole currentUserRole,
		int memberCount,
		int fileCount,
		List<String> languages,
		Instant sharedAt,
		Instant createdAt,
		Instant updatedAt) {
}
