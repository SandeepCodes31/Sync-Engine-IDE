package com.syncengine.chat.dto;

import java.time.Instant;
import java.util.List;

public record ChatHistoryResponse(
		String workspaceId,
		List<ChatMessageResponse> messages,
		boolean hasMore,
		Instant nextCursorCreatedAt,
		String nextCursorMessageId,
		long unreadCount,
		String lastReadMessageId,
		Instant lastReadCreatedAt) {
}
