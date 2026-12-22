package com.syncengine.execution.dto;

import com.syncengine.execution.model.ExecutionStatus;
import java.time.Instant;

/**
 * Sanitized workspace-scoped execution summary entry for IDE execution history.
 */
public record ExecutionHistoryItemResponse(
		String executionId,
		String workspaceId,
		String fileId,
		String fileName,
		String language,
		ExecutionStatus status,
		Integer exitCode,
		long executionTimeMs,
		String actorUsername,
		Instant createdAt,
		Instant completedAt) {
}
