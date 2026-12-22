package com.syncengine.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record MaterializeFileContentRequest(
		@NotNull(message = "Materialized content is required")
		@Size(max = 1048576, message = "File content exceeds maximum allowed size of 1 MB")
		String content,
		Long crdtSequence) {
}
