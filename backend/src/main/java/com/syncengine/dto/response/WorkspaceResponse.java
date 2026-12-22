package com.syncengine.dto.response;

import com.syncengine.model.WorkspaceRole;
import java.time.Instant;
import java.util.List;

public record WorkspaceResponse(
		String id,
		String name,
		String description,
		String ownerId,
		WorkspaceRole currentUserRole,
		int memberCount,
		List<WorkspaceMemberResponse> members,
		Instant createdAt,
		Instant updatedAt) {
}
