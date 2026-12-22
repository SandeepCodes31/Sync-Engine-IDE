package com.syncengine.dto.response;

import com.syncengine.model.User;
import java.time.Instant;

public record UserResponse(
		String id,
		String username,
		String email,
		Instant createdAt,
		String displayName,
		String bio,
		String avatarId,
		String profilePhotoUrl) {

	public UserResponse(String id, String username, String email, Instant createdAt) {
		this(id, username, email, createdAt, username, "", "initials", null);
	}

	public UserResponse(
			String id,
			String username,
			String email,
			Instant createdAt,
			String displayName,
			String bio,
			String avatarId) {
		this(id, username, email, createdAt, displayName, bio, avatarId, null);
	}

	public static UserResponse from(User user) {
		String effectiveDisplayName = (user.getDisplayName() != null && !user.getDisplayName().isBlank())
				? user.getDisplayName()
				: user.getUsername();
		String effectiveBio = user.getBio() != null ? user.getBio() : "";
		String effectiveAvatarId = (user.getAvatarId() != null && !user.getAvatarId().isBlank())
				? user.getAvatarId()
				: "initials";
		String effectivePhotoUrl = (user.getProfilePhotoUrl() != null && !user.getProfilePhotoUrl().isBlank())
				? user.getProfilePhotoUrl()
				: null;
		return new UserResponse(
				user.getId(),
				user.getUsername(),
				user.getEmail(),
				user.getCreatedAt(),
				effectiveDisplayName,
				effectiveBio,
				effectiveAvatarId,
				effectivePhotoUrl);
	}
}
