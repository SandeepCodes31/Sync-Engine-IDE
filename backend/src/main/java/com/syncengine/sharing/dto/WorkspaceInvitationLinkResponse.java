package com.syncengine.sharing.dto;

public record WorkspaceInvitationLinkResponse(
		WorkspaceInvitationResponse invitation,
		String inviteUrl) {
}
