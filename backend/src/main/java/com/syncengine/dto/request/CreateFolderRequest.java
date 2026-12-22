package com.syncengine.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateFolderRequest(
		@NotBlank(message = "Folder name is required")
		@Size(max = 128, message = "Folder name must be at most 128 characters")
		String name,
		String parentId) {
}
