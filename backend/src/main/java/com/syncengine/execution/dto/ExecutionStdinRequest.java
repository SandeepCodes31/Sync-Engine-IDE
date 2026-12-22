package com.syncengine.execution.dto;

import jakarta.validation.constraints.Size;

/**
 * Interactive stdin payload forwarded to an active execution container.
 */
public record ExecutionStdinRequest(
		@Size(max = 32768, message = "stdin chunk must not exceed 32768 characters") String input,
		boolean eof) {
}
