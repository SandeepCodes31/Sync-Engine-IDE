package com.syncengine.dto.request;

import jakarta.validation.constraints.NotBlank;

public record UpdateMemberRoleRequest(
		@NotBlank(message = "Role is required")
		String role) {

	public UpdateMemberRoleRequest {
		role = role == null ? null : role.trim();
	}
}
