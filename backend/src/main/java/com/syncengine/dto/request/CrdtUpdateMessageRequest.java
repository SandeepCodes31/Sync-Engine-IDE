package com.syncengine.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CrdtUpdateMessageRequest(
		@NotBlank(message = "Update ID is required")
		@Size(max = 128, message = "Update ID is too long")
		String updateId,
		@NotBlank(message = "CRDT update payload is required")
		@Size(max = 360000, message = "Encoded CRDT update exceeds maximum allowed size")
		String updatePayloadBase64,
		@NotBlank(message = "Client session ID is required")
		@Size(max = 64, message = "Client session ID is too long")
		String clientSessionId) {
}
