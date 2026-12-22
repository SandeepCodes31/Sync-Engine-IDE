package com.syncengine.notification.service;

import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.notification.dto.NotificationPageResponse;
import com.syncengine.notification.dto.NotificationResponse;
import com.syncengine.notification.dto.UnreadNotificationCountResponse;
import com.syncengine.notification.model.NotificationEntity;
import com.syncengine.notification.model.NotificationType;
import com.syncengine.notification.repository.NotificationRepository;
import com.syncengine.service.WorkspaceAuthorizationService;
import com.syncengine.settings.service.UserPreferencesService;
import com.syncengine.sharing.service.SharingRealtimePublisher;
import com.syncengine.util.DateTimeUtil;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/**
 * Manages durable user-scoped MongoDB notifications with strict recipient isolation.
 */
@Service
public class NotificationService {

	private static final int MAX_PAGE_SIZE = 50;

	private final NotificationRepository notificationRepository;
	private final WorkspaceAuthorizationService authorizationService;
	private final MongoTemplate mongoTemplate;
	private final DateTimeUtil dateTimeUtil;
	private ObjectProvider<UserPreferencesService> preferencesServiceProvider;
	private ObjectProvider<SharingRealtimePublisher> realtimePublisherProvider;

	public NotificationService(
			NotificationRepository notificationRepository,
			WorkspaceAuthorizationService authorizationService,
			MongoTemplate mongoTemplate,
			DateTimeUtil dateTimeUtil) {
		this.notificationRepository = notificationRepository;
		this.authorizationService = authorizationService;
		this.mongoTemplate = mongoTemplate;
		this.dateTimeUtil = dateTimeUtil;
	}

	@Autowired(required = false)
	public void setPreferencesServiceProvider(ObjectProvider<UserPreferencesService> preferencesServiceProvider) {
		this.preferencesServiceProvider = preferencesServiceProvider;
	}

	@Autowired(required = false)
	public void setRealtimePublisherProvider(ObjectProvider<SharingRealtimePublisher> realtimePublisherProvider) {
		this.realtimePublisherProvider = realtimePublisherProvider;
	}

	public NotificationResponse createAndPublishNotification(
			String recipientUserId,
			NotificationType type,
			String title,
			String message,
			String workspaceId,
			String workspaceName,
			String invitationId,
			String actorUserId,
			String actorUsername,
			WorkspaceRole role) {
		NotificationResponse created = createNotification(
				recipientUserId,
				type,
				title,
				message,
				workspaceId,
				workspaceName,
				invitationId,
				actorUserId,
				actorUsername,
				role);
		if (created != null && realtimePublisherProvider != null) {
			realtimePublisherProvider.ifAvailable(
					pub -> pub.publishNotificationCreated(recipientUserId, created));
		}
		return created;
	}

	public NotificationResponse createNotification(
			String recipientUserId,
			NotificationType type,
			String title,
			String message,
			String workspaceId,
			String workspaceName,
			String invitationId,
			String actorUserId,
			String actorUsername,
			WorkspaceRole role) {
		UserPreferencesService prefs = preferencesServiceProvider != null
				? preferencesServiceProvider.getIfAvailable()
				: null;
		if (prefs != null && !prefs.shouldDeliverNotification(recipientUserId, type)) {
			return null;
		}
		Instant now = dateTimeUtil.nowUtc();
		NotificationEntity saved = notificationRepository.save(new NotificationEntity(
				recipientUserId,
				type,
				title,
				message,
				workspaceId,
				workspaceName,
				invitationId,
				actorUserId,
				actorUsername,
				role,
				now));
		return NotificationResponse.from(saved);
	}

	public NotificationPageResponse listNotifications(
			String recipientUserId,
			int page,
			int size,
			boolean unreadOnly) {
		int safePage = Math.max(0, page);
		int safeSize = Math.min(MAX_PAGE_SIZE, Math.max(1, size));
		PageRequest pageable = PageRequest.of(safePage, safeSize);

		Page<NotificationEntity> result = unreadOnly
				? notificationRepository.findByRecipientUserIdAndReadOrderByCreatedAtDesc(
						recipientUserId, false, pageable)
				: notificationRepository.findByRecipientUserIdOrderByCreatedAtDesc(
						recipientUserId, pageable);

		List<NotificationResponse> items = result.getContent().stream()
				.map(NotificationResponse::from)
				.toList();
		long unreadCount = notificationRepository.countByRecipientUserIdAndReadFalse(recipientUserId);

		return new NotificationPageResponse(
				items,
				unreadCount,
				result.getTotalElements(),
				safePage,
				safeSize,
				result.hasNext());
	}

	public UnreadNotificationCountResponse getUnreadCount(String recipientUserId) {
		return new UnreadNotificationCountResponse(
				notificationRepository.countByRecipientUserIdAndReadFalse(recipientUserId));
	}

	public NotificationResponse markAsRead(String notificationId, String recipientUserId) {
		authorizationService.validateObjectId(notificationId, "Invalid notification ID format");
		NotificationEntity notification = notificationRepository
				.findByIdAndRecipientUserId(notificationId, recipientUserId)
				.orElseThrow(() -> new ResourceNotFoundException("Notification was not found"));
		if (!notification.isRead()) {
			notification.setRead(true);
			notification.setReadAt(dateTimeUtil.nowUtc());
			notification = notificationRepository.save(notification);
		}
		NotificationResponse response = NotificationResponse.from(notification);
		if (realtimePublisherProvider != null) {
			long unreadCount = notificationRepository.countByRecipientUserIdAndReadFalse(recipientUserId);
			realtimePublisherProvider.ifAvailable(
					pub -> pub.publishNotificationRead(recipientUserId, response, unreadCount));
		}
		return response;
	}

	public UnreadNotificationCountResponse markAllAsRead(String recipientUserId) {
		Instant now = dateTimeUtil.nowUtc();
		Query query = new Query(Criteria.where("recipientUserId").is(recipientUserId)
				.and("read").is(false));
		Update update = new Update()
				.set("read", true)
				.set("readAt", now);
		mongoTemplate.updateMulti(query, update, NotificationEntity.class);
		if (realtimePublisherProvider != null) {
			realtimePublisherProvider.ifAvailable(
					pub -> pub.publishAllNotificationsRead(recipientUserId));
		}
		return new UnreadNotificationCountResponse(0L);
	}
}
