package com.syncengine.notification.dto;

import java.util.List;

public record NotificationPageResponse(
		List<NotificationResponse> items,
		long unreadCount,
		long total,
		int page,
		int size,
		boolean hasNext) {
}
