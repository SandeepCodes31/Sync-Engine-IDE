package com.syncengine.chat.dto;

import java.time.Instant;

public record ChatUnreadSummaryResponse(
		String workspaceId,
		long unreadCount,
		String lastReadMessageId,
		Instant lastReadCreatedAt) {
}
