package com.syncengine.execution.dto;

import com.syncengine.execution.model.ExecutionStatus;
import java.time.Instant;

/**
 * Sanitized execution result exposed to the authenticated execution owner.
 */
public record ExecutionResponse(
		String executionId,
		String workspaceId,
		String fileId,
		ExecutionStatus status,
		String language,
		String stdout,
		String stderr,
		String compileOutput,
		Integer exitCode,
		long executionTimeMs,
		boolean timedOut,
		boolean outputTruncated,
		String errorMessage,
		Instant createdAt,
		Instant completedAt) {
}
