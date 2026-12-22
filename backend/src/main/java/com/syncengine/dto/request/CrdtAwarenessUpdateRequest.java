package com.syncengine.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CrdtAwarenessUpdateRequest(
		@NotBlank @Size(max = 24000) String awarenessPayloadBase64,
		@NotBlank @Size(max = 64) String clientSessionId,
		@Size(max = 64) String targetClientSessionId,
		Boolean removing) {
}
