package com.syncengine.activity.dto;

import java.util.List;
import java.util.Map;

public record ActivitySummaryResponse(
		long totalActivities,
		long activitiesToday,
		long activeWorkspaces,
		long collaboratorActivities,
		Map<String, Long> categoryCounts,
		List<WorkspaceFilterOption> availableWorkspaces,
		List<ActorFilterOption> availableActors) {

	public record WorkspaceFilterOption(
			String workspaceId,
			String workspaceName) {
	}

	public record ActorFilterOption(
			String userId,
			String displayName,
			String avatarInitials) {
	}
}
