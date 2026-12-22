package com.syncengine.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
		@NotBlank(message = "Username is required")
		@Size(min = 3, max = 30, message = "Username must be between 3 and 30 characters")
		@Pattern(
				regexp = "^[a-zA-Z0-9_-]+$",
				message = "Username can only contain letters, numbers, underscores, and hyphens")
		String username,

		@NotBlank(message = "Email is required")
		@Email(message = "Email must be a valid email address")
		@Size(max = 100, message = "Email must not exceed 100 characters")
		String email,

		@NotBlank(message = "Password is required")
		@Size(min = 8, max = 72, message = "Password must be between 8 and 72 characters")
		@Pattern(
				regexp = "^(?=.*[A-Za-z])(?=.*\\d).+$",
				message = "Password must include at least one letter and one number")
		String password,

		String confirmPassword) {

	public RegisterRequest {
		username = username == null ? null : username.trim();
		email = email == null ? null : email.trim();
	}
}
