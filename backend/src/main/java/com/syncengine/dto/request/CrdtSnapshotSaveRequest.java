package com.syncengine.dto.request;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CrdtSnapshotSaveRequest(
		@NotBlank(message = "Snapshot payload is required")
		@Size(max = 2800000, message = "Encoded snapshot exceeds maximum allowed size")
		String snapshotPayloadBase64,
		@Size(max = 65536)
		String stateVectorBase64,
		@Min(value = 1, message = "Snapshot base sequence must be positive")
		long baseSequence,
		@NotBlank(message = "Client session ID is required")
		@Size(max = 64)
		String clientSessionId) {
}
