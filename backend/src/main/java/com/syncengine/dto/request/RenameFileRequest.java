package com.syncengine.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RenameFileRequest(
		@NotBlank(message = "New name is required")
		@Size(max = 128, message = "Name must be at most 128 characters")
		String name) {
}
