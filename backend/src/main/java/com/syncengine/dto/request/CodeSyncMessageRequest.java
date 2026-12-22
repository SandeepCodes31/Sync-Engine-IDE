package com.syncengine.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CodeSyncMessageRequest(
		@NotBlank(message = "File ID is required")
		String fileId,
		@NotNull(message = "Content is required")
		@Size(max = 1048576, message = "Content exceeds maximum allowed size of 1 MB")
		String content,
		Long baseRevision,
		@NotBlank(message = "Client session ID is required")
		@Size(max = 64, message = "Client session ID is too long")
		String clientSessionId) {
}
