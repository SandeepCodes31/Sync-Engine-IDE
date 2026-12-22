package com.syncengine.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

public record AddWorkspaceMemberRequest(
		@NotBlank(message = "Email is required")
		@Email(message = "Email must be a valid email address")
		String email,
		String role) {

	public AddWorkspaceMemberRequest(String email) {
		this(email, null);
	}

	public AddWorkspaceMemberRequest {
		email = email == null ? null : email.trim();
		role = role == null || role.isBlank() ? null : role.trim();
	}
}
