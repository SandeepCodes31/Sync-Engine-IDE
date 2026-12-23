package com.syncengine.sharing.dto;

import com.syncengine.model.WorkspaceRole;

public record AcceptInvitationTokenResponse(
		String workspaceId,
		String workspaceName,
		WorkspaceRole role,
		boolean alreadyMember,
		WorkspaceInvitationResponse invitation) {
}
