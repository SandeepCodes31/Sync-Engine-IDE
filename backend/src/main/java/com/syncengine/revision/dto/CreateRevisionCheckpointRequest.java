package com.syncengine.revision.dto;

import jakarta.validation.constraints.Size;

/**
 * Optional metadata supplied when creating a named manual revision checkpoint.
 */
public record CreateRevisionCheckpointRequest(
		@Size(max = 240, message = "Checkpoint message must not exceed 240 characters")
		String message) {
}
