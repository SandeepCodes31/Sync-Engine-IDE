package com.syncengine.notification.controller;

import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.notification.dto.NotificationPageResponse;
import com.syncengine.notification.dto.NotificationResponse;
import com.syncengine.notification.dto.UnreadNotificationCountResponse;
import com.syncengine.notification.service.NotificationService;
import com.syncengine.security.SecurityUtils;
import com.syncengine.util.DateTimeUtil;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(ApiConstants.API_V1_BASE + "/notifications")
public class NotificationController {

	private final NotificationService notificationService;
	private final DateTimeUtil dateTimeUtil;

	public NotificationController(NotificationService notificationService, DateTimeUtil dateTimeUtil) {
		this.notificationService = notificationService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@GetMapping
	public ResponseEntity<ApiResponse<NotificationPageResponse>> listNotifications(
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "20") int size,
			@RequestParam(defaultValue = "false") boolean unreadOnly) {
		NotificationPageResponse data = notificationService.listNotifications(
				SecurityUtils.getCurrentUserId(), page, size, unreadOnly);
		return ResponseEntity.ok(ApiResponse.success(
				"Notifications retrieved successfully", data, dateTimeUtil.nowUtc()));
	}

	@GetMapping("/unread-count")
	public ResponseEntity<ApiResponse<UnreadNotificationCountResponse>> getUnreadCount() {
		UnreadNotificationCountResponse count = notificationService.getUnreadCount(
				SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Unread notification count retrieved", count, dateTimeUtil.nowUtc()));
	}

	@PatchMapping("/{notificationId}/read")
	public ResponseEntity<ApiResponse<NotificationResponse>> markAsRead(
			@PathVariable String notificationId) {
		NotificationResponse updated = notificationService.markAsRead(
				notificationId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Notification marked as read", updated, dateTimeUtil.nowUtc()));
	}

	@PostMapping("/read-all")
	public ResponseEntity<ApiResponse<UnreadNotificationCountResponse>> markAllAsRead() {
		UnreadNotificationCountResponse remaining = notificationService.markAllAsRead(
				SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"All notifications marked as read", remaining, dateTimeUtil.nowUtc()));
	}
}
