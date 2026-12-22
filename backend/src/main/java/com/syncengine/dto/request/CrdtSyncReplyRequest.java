package com.syncengine.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CrdtSyncReplyRequest(
		@NotBlank(message = "Target client session ID is required")
		@Size(max = 64)
		String targetClientSessionId,
		@NotBlank(message = "Diff update payload is required")
		@Size(max = 2800000, message = "Encoded sync diff exceeds maximum allowed size")
		String diffUpdateBase64,
		@NotBlank(message = "Client session ID is required")
		@Size(max = 64)
		String clientSessionId) {
}
