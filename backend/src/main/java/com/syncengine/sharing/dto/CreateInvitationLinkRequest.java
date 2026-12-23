package com.syncengine.sharing.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record CreateInvitationLinkRequest(
		@NotBlank(message = "Role is required")
		String role,
		@Min(value = 1, message = "Expiration must be at least 1 hour")
		@Max(value = 720, message = "Expiration must not exceed 720 hours")
		Integer expiresInHours) {

	public CreateInvitationLinkRequest {
		role = role == null || role.isBlank() ? "MEMBER" : role.trim();
		expiresInHours = expiresInHours == null ? 168 : expiresInHours;
	}
}
