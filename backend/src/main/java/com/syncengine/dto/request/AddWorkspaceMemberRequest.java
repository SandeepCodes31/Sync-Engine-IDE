package com.syncengine.dto.request;

import jakarta.validation.constraints.Email;

public record AddWorkspaceMemberRequest(
		String userId,
		@Email(message = "Email must be a valid email address")
		String email,
		String identifier,
		String role) {

	public AddWorkspaceMemberRequest(String email) {
		this(null, email, null, null);
	}

	public AddWorkspaceMemberRequest(String email, String role) {
		this(null, email, null, role);
	}

	public AddWorkspaceMemberRequest {
		userId = userId == null || userId.isBlank() ? null : userId.trim();
		email = email == null || email.isBlank() ? null : email.trim();
		identifier = identifier == null || identifier.isBlank() ? null : identifier.trim();
		role = role == null || role.isBlank() ? null : role.trim();
	}
}
