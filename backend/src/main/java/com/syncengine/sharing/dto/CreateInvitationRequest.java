package com.syncengine.sharing.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateInvitationRequest(
		String userId,
		String email,
		String identifier,
		@NotBlank(message = "Role is required")
		String role,
		@Size(max = 500, message = "Personal message must not exceed 500 characters")
		String personalMessage) {

	public CreateInvitationRequest(String userId, String email, String identifier, String role) {
		this(userId, email, identifier, role, null);
	}

	public CreateInvitationRequest {
		userId = userId == null || userId.isBlank() ? null : userId.trim();
		email = email == null || email.isBlank() ? null : email.trim();
		identifier = identifier == null || identifier.isBlank() ? null : identifier.trim();
		role = role == null ? null : role.trim();
		personalMessage = personalMessage == null || personalMessage.isBlank() ? null : personalMessage.trim();
	}
}
