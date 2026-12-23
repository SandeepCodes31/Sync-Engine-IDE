package com.syncengine.sharing.dto;

import jakarta.validation.constraints.NotBlank;

public record AcceptInvitationTokenRequest(
		@NotBlank(message = "Invitation token is required")
		String token) {

	public AcceptInvitationTokenRequest {
		token = token == null ? null : token.trim();
	}
}
