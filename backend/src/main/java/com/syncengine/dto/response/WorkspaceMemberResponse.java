package com.syncengine.dto.response;

import com.syncengine.model.WorkspaceRole;
import java.time.Instant;

public record WorkspaceMemberResponse(
		String userId,
		String username,
		String email,
		WorkspaceRole role,
		Instant joinedAt) {
}
