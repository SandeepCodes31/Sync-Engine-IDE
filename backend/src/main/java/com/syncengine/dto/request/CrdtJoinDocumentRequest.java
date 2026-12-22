package com.syncengine.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CrdtJoinDocumentRequest(
		@NotBlank(message = "Client session ID is required")
		@Size(max = 64, message = "Client session ID is too long")
		String clientSessionId,
		@Size(max = 65536, message = "Encoded state vector exceeds limit")
		String stateVectorBase64) {
}
