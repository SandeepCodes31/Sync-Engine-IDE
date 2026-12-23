package com.syncengine.sharing.dto;

import com.syncengine.model.WorkspaceRole;
import com.syncengine.sharing.model.WorkspaceInvitationStatus;
import com.syncengine.sharing.model.WorkspaceInvitationType;
import java.time.Instant;

public record ResolvedInvitationResponse(
		String invitationId,
		WorkspaceInvitationType invitationType,
		String workspaceId,
		String workspaceName,
		String inviterUsername,
		WorkspaceRole role,
		WorkspaceInvitationStatus status,
		Instant expiresAt,
		boolean valid,
		boolean requiresEmailMatch,
		String maskedInviteeEmail,
		String reason) {
}
