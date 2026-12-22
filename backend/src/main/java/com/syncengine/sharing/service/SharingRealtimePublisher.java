package com.syncengine.sharing.service;

import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.notification.dto.NotificationResponse;
import com.syncengine.presence.router.PresenceEventRouter;
import com.syncengine.redis.event.DistributedEventEnvelope;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.publisher.RedisEventPublisher;
import com.syncengine.redis.service.InstanceIdentityService;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.protocol.WsPayloads.RoomEventPayload;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.ConnectionRegistry;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Publishes real-time workspace sharing, invitation, membership, role-change, and notification
 * events to authenticated user WebSocket sessions locally and across instances via Redis Pub/Sub.
 */
@Service
public class SharingRealtimePublisher {

	private final WebSocketMessageSender messageSender;
	private final RoomManager roomManager;
	private final ConnectionRegistry connectionRegistry;
	private final InstanceIdentityService identityService;
	private ObjectProvider<RedisEventPublisher> redisEventPublisherProvider;
	private ObjectProvider<DocumentCollaborationManager> collaborationManagerProvider;
	private ObjectProvider<PresenceEventRouter> presenceEventRouterProvider;

	public SharingRealtimePublisher(
			WebSocketMessageSender messageSender,
			RoomManager roomManager,
			ConnectionRegistry connectionRegistry,
			InstanceIdentityService identityService) {
		this.messageSender = messageSender;
		this.roomManager = roomManager;
		this.connectionRegistry = connectionRegistry;
		this.identityService = identityService;
	}

	@Autowired(required = false)
	public void setRedisEventPublisherProvider(ObjectProvider<RedisEventPublisher> provider) {
		this.redisEventPublisherProvider = provider;
	}

	@Autowired(required = false)
	public void setCollaborationManagerProvider(ObjectProvider<DocumentCollaborationManager> provider) {
		this.collaborationManagerProvider = provider;
	}

	@Autowired(required = false)
	public void setPresenceEventRouterProvider(ObjectProvider<PresenceEventRouter> provider) {
		this.presenceEventRouterProvider = provider;
	}

	public void publishNotificationCreated(String recipientUserId, NotificationResponse notification) {
		if (recipientUserId == null || recipientUserId.isBlank() || notification == null) {
			return;
		}
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("notification", notification);
		if (notification.workspaceId() != null) {
			payload.put("workspaceId", notification.workspaceId());
		}
		publishToUsers(
				WsMessageType.NOTIFICATION_CREATED,
				DistributedEventType.NOTIFICATION_CREATED,
				notification.workspaceId(),
				notification.actorUserId(),
				List.of(recipientUserId),
				payload);
	}

	public void publishNotificationRead(
			String recipientUserId,
			NotificationResponse notification,
			long unreadCount) {
		if (recipientUserId == null || recipientUserId.isBlank() || notification == null) {
			return;
		}
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("notificationId", notification.id());
		payload.put("notification", notification);
		payload.put("unreadCount", unreadCount);
		publishToUsers(
				WsMessageType.NOTIFICATION_READ,
				DistributedEventType.NOTIFICATION_READ,
				notification.workspaceId(),
				recipientUserId,
				List.of(recipientUserId),
				payload);
	}

	public void publishAllNotificationsRead(String recipientUserId) {
		if (recipientUserId == null || recipientUserId.isBlank()) {
			return;
		}
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("unreadCount", 0L);
		publishToUsers(
				WsMessageType.NOTIFICATION_ALL_READ,
				DistributedEventType.NOTIFICATION_ALL_READ,
				null,
				recipientUserId,
				List.of(recipientUserId),
				payload);
	}

	public void publishToUsers(
			WsMessageType wsType,
			DistributedEventType distributedType,
			String workspaceId,
			String actorUserId,
			Collection<String> targetUserIds,
			Map<String, Object> payload) {
		if (targetUserIds == null || targetUserIds.isEmpty()) {
			return;
		}
		boolean allowsNullRoom = wsType == WsMessageType.NOTIFICATION_CREATED
				|| wsType == WsMessageType.NOTIFICATION_READ
				|| wsType == WsMessageType.NOTIFICATION_ALL_READ;
		if (workspaceId == null && !allowsNullRoom) {
			return;
		}
		List<String> distinctRecipients = new ArrayList<>(new LinkedHashSet<>(
				targetUserIds.stream().filter(id -> id != null && !id.isBlank()).toList()));
		if (distinctRecipients.isEmpty()) {
			return;
		}

		// Sanitize payload: never carry private email/secret keys over WS/Redis distribution
		Map<String, Object> safePayload = sanitizeSharingPayload(payload);
		WsEnvelope envelope = messageSender.createEnvelope(
				wsType, workspaceId, "share-" + UUID.randomUUID(), safePayload);
		for (String recipientId : distinctRecipients) {
			messageSender.sendToUserConnections(recipientId, envelope);
		}

		RedisEventPublisher redisPub = redisEventPublisherProvider != null
				? redisEventPublisherProvider.getIfAvailable()
				: null;
		if (redisPub != null) {
			Map<String, Object> distributedPayload = new LinkedHashMap<>(safePayload);
			distributedPayload.put("targetUserIds", distinctRecipients);
			distributedPayload.put("wsType", wsType.name());
			String safeActor = (actorUserId != null && !actorUserId.isBlank())
					? actorUserId
					: identityService.getInstanceId();
			redisPub.publishAsync(
					distributedType,
					workspaceId,
					null,
					safeActor,
					null,
					distributedPayload);
		}
	}

	/**
	 * Immediately revokes active WebSocket room, presence, and CRDT document participation for
	 * {@code targetUserId} on this instance and broadcasts local departure to remaining room members.
	 */
	public void evictLocalUserFromWorkspace(String workspaceId, String targetUserId) {
		if (workspaceId == null || targetUserId == null || targetUserId.isBlank()) {
			return;
		}
		List<RoomEventPayload> evictedRooms = roomManager.evictUserFromRoom(workspaceId, targetUserId);
		Set<String> evictedConnIds = new LinkedHashSet<>();
		for (RoomEventPayload ev : evictedRooms) {
			evictedConnIds.add(ev.connectionId());
		}
		for (WebSocketConnectionMetadata meta : connectionRegistry.findByUserId(targetUserId)) {
			if (meta.getJoinedRoomsSnapshot().contains(workspaceId)) {
				meta.removeRoom(workspaceId);
				evictedConnIds.add(meta.getConnectionId());
			}
		}

		for (String connId : evictedConnIds) {
			if (collaborationManagerProvider != null) {
				collaborationManagerProvider.ifAvailable(
						mgr -> mgr.removeConnectionFromWorkspace(connId, workspaceId));
			}
			if (presenceEventRouterProvider != null) {
				presenceEventRouterProvider.ifAvailable(
						router -> router.handleLeaveOrDisconnect(connId, "evict-" + workspaceId));
			}
		}
	}

	public void handleDistributedSharingEvent(DistributedEventEnvelope envelope) {
		if (envelope == null) {
			return;
		}
		WsMessageType wsType = resolveWsMessageType(envelope);
		if (wsType == null) {
			return;
		}
		boolean allowsNullRoom = wsType == WsMessageType.NOTIFICATION_CREATED
				|| wsType == WsMessageType.NOTIFICATION_READ
				|| wsType == WsMessageType.NOTIFICATION_ALL_READ;
		if (envelope.roomId() == null && !allowsNullRoom) {
			return;
		}

		Map<String, Object> rawPayload = envelope.payload() != null ? envelope.payload() : Map.of();
		List<String> targetUserIds = extractTargetUserIds(rawPayload);

		// Enforce immediate remote-instance room eviction on member removal, leave, or workspace deletion
		if (envelope.roomId() != null
				&& (wsType == WsMessageType.WORKSPACE_MEMBER_REMOVED || wsType == WsMessageType.WORKSPACE_MEMBER_LEFT)) {
			Object targetUid = rawPayload.get("targetUserId");
			if (targetUid instanceof String removedUserId && !removedUserId.isBlank()) {
				evictLocalUserFromWorkspace(envelope.roomId(), removedUserId);
			}
		} else if (envelope.roomId() != null && wsType == WsMessageType.WORKSPACE_DELETED) {
			for (String uid : targetUserIds) {
				evictLocalUserFromWorkspace(envelope.roomId(), uid);
			}
			if (collaborationManagerProvider != null) {
				collaborationManagerProvider.ifAvailable(
						mgr -> mgr.evictWorkspaceSessions(envelope.roomId()));
			}
		}

		if (targetUserIds.isEmpty()) {
			return;
		}

		Map<String, Object> clientPayload = new LinkedHashMap<>(rawPayload);
		clientPayload.remove("targetUserIds");
		clientPayload.remove("wsType");
		WsEnvelope outbound = WsEnvelope.of(
				"dist-" + envelope.eventId(),
				wsType,
				envelope.roomId(),
				null,
				envelope.timestamp(),
				clientPayload);
		for (String recipientId : targetUserIds) {
			messageSender.sendToUserConnections(recipientId, outbound);
		}
	}

	private static WsMessageType resolveWsMessageType(DistributedEventEnvelope envelope) {
		if (envelope.payload() != null && envelope.payload().get("wsType") instanceof String rawName) {
			try {
				return WsMessageType.valueOf(rawName);
			} catch (IllegalArgumentException ignored) {
				// Fall back to DistributedEventType mapping below
			}
		}
		return switch (envelope.eventType()) {
			case WORKSPACE_SHARED -> WsMessageType.WORKSPACE_SHARED;
			case WORKSPACE_INVITATION_RECEIVED -> WsMessageType.WORKSPACE_INVITATION_RECEIVED;
			case WORKSPACE_INVITATION_ACCEPTED -> WsMessageType.WORKSPACE_INVITATION_ACCEPTED;
			case WORKSPACE_INVITATION_REJECTED -> WsMessageType.WORKSPACE_INVITATION_REJECTED;
			case WORKSPACE_INVITATION_REVOKED -> WsMessageType.WORKSPACE_INVITATION_REVOKED;
			case WORKSPACE_MEMBER_ADDED -> WsMessageType.WORKSPACE_MEMBER_ADDED;
			case WORKSPACE_MEMBER_REMOVED -> WsMessageType.WORKSPACE_MEMBER_REMOVED;
			case WORKSPACE_MEMBER_ROLE_CHANGED -> WsMessageType.WORKSPACE_MEMBER_ROLE_CHANGED;
			case WORKSPACE_MEMBER_LEFT -> WsMessageType.WORKSPACE_MEMBER_LEFT;
			case WORKSPACE_UPDATED -> WsMessageType.WORKSPACE_UPDATED;
			case WORKSPACE_DELETED -> WsMessageType.WORKSPACE_DELETED;
			case NOTIFICATION_CREATED -> WsMessageType.NOTIFICATION_CREATED;
			case NOTIFICATION_READ -> WsMessageType.NOTIFICATION_READ;
			case NOTIFICATION_ALL_READ -> WsMessageType.NOTIFICATION_ALL_READ;
			default -> null;
		};
	}

	private static List<String> extractTargetUserIds(Map<String, Object> payload) {
		Object raw = payload.get("targetUserIds");
		if (!(raw instanceof List<?> list)) {
			return List.of();
		}
		List<String> result = new ArrayList<>(list.size());
		for (Object item : list) {
			if (item != null) {
				String s = String.valueOf(item).trim();
				if (!s.isBlank()) {
					result.add(s);
				}
			}
		}
		return result;
	}

	private static Map<String, Object> sanitizeSharingPayload(Map<String, Object> payload) {
		if (payload == null || payload.isEmpty()) {
			return Map.of();
		}
		Map<String, Object> copy = new LinkedHashMap<>();
		for (Map.Entry<String, Object> entry : payload.entrySet()) {
			String key = entry.getKey();
			if (key == null) {
				continue;
			}
			if ("email".equalsIgnoreCase(key)
					|| "password".equalsIgnoreCase(key)
					|| "passwordHash".equalsIgnoreCase(key)
					|| "secret".equalsIgnoreCase(key)) {
				continue;
			}
			Object value = entry.getValue();
			if (value != null) {
				copy.put(key, value);
			}
		}
		return copy;
	}
}
