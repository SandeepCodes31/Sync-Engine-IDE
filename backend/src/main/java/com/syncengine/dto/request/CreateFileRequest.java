package com.syncengine.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateFileRequest(
		@NotBlank(message = "File name is required")
		@Size(max = 128, message = "File name must be at most 128 characters")
		String name,
		String parentId,
		@Size(max = 32, message = "Language must be at most 32 characters")
		String language,
		@Size(max = 1048576, message = "File content exceeds maximum allowed size of 1 MB")
		String content) {
}
