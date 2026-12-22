package com.syncengine.dto.response;

public record UserSearchResultResponse(
		String id,
		String username,
		String maskedEmail,
		String avatarInitials,
		boolean alreadyMember,
		boolean pendingInvitation) {
}
