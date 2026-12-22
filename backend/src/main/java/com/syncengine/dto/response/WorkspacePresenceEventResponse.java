package com.syncengine.dto.response;

import java.time.Instant;
import java.util.List;

public record WorkspacePresenceEventResponse(
		String workspaceId,
		List<WorkspacePresenceCollaboratorResponse> collaborators,
		Instant timestamp) {
}
