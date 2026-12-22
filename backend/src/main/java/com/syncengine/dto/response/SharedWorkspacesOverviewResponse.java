package com.syncengine.dto.response;

import java.util.List;

public record SharedWorkspacesOverviewResponse(
		List<SharedWorkspaceSummaryResponse> workspaces,
		SummaryStats summary) {

	public record SummaryStats(
			int totalShared,
			int recentlySharedCount,
			long pendingInvitationsCount,
			int editableCount,
			int viewerCount) {
	}
}
