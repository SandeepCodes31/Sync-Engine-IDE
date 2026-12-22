package com.syncengine.execution.dto;

import com.syncengine.execution.model.ExecutionStatus;
import java.time.Instant;

/**
 * Lightweight status response for polling execution lifecycle state.
 */
public record ExecutionStatusResponse(
		String executionId,
		ExecutionStatus status,
		String language,
		long executionTimeMs,
		boolean timedOut,
		boolean terminal,
		Instant updatedAt) {
}
