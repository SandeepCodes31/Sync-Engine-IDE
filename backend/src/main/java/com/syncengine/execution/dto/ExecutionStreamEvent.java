package com.syncengine.execution.dto;

import com.syncengine.execution.model.ExecutionStatus;
import java.time.Instant;

/**
 * Real-time execution output and lifecycle event sent exclusively to the execution owner over STOMP.
 */
public record ExecutionStreamEvent(
		String executionId,
		String workspaceId,
		String fileId,
		String type,
		ExecutionStatus status,
		String chunk,
		Integer exitCode,
		long executionTimeMs,
		boolean timedOut,
		boolean outputTruncated,
		String errorMessage,
		Instant timestamp) {
}
