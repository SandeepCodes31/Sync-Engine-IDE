package com.syncengine.dto.response;

import java.time.Instant;

public record WorkspacePresenceCollaboratorResponse(
		String userId,
		String username,
		Instant joinedAt) {
}
