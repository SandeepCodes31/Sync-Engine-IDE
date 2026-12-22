package com.syncengine.sharing.dto;

import jakarta.validation.constraints.NotBlank;

public record CreateInvitationRequest(
		String userId,
		String email,
		String identifier,
		@NotBlank(message = "Role is required")
		String role) {

	public CreateInvitationRequest {
		userId = userId == null || userId.isBlank() ? null : userId.trim();
		email = email == null || email.isBlank() ? null : email.trim();
		identifier = identifier == null || identifier.isBlank() ? null : identifier.trim();
		role = role == null ? null : role.trim();
	}
}
