package com.syncengine.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;

public record ImportFilesRequest(
		String targetParentId,
		ConflictStrategy conflictStrategy,
		@NotEmpty(message = "At least one file entry is required for import")
		@Size(max = 200, message = "Cannot import more than 200 files in a single batch")
		List<@Valid ImportFileEntry> entries) {

	public enum ConflictStrategy {
		RENAME,
		SKIP,
		OVERWRITE
	}

	public record ImportFileEntry(
			@NotBlank(message = "Relative path is required")
			@Size(max = 512, message = "Relative path must not exceed 512 characters")
			String relativePath,
			@Size(max = 1048576, message = "Imported file content exceeds 1 MB limit")
			String content) {
	}
}
