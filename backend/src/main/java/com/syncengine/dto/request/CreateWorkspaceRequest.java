package com.syncengine.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateWorkspaceRequest(
		@NotBlank(message = "Workspace name is required")
		@Size(min = 2, max = 80, message = "Workspace name must be between 2 and 80 characters")
		String name,

		@Size(max = 500, message = "Description must not exceed 500 characters")
		String description) {

	public CreateWorkspaceRequest {
		name = name == null ? null : name.trim();
		description = description == null ? "" : description.trim();
	}
}
