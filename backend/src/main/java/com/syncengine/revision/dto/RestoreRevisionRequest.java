package com.syncengine.revision.dto;

import jakarta.validation.constraints.Size;

/**
 * Optional parameters when restoring a historical document revision.
 */
public record RestoreRevisionRequest(
		@Size(max = 240, message = "Restore message must not exceed 240 characters")
		String message) {
}
