package com.syncengine.settings.service;

import com.syncengine.redis.event.DistributedEventEnvelope;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.publisher.RedisEventPublisher;
import com.syncengine.redis.service.InstanceIdentityService;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.ConnectionRegistry;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import com.syncengine.websocket.session.WebSocketSessionTerminator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.CloseStatus;

/**
 * Broadcasts personal settings changes and session revocation notices strictly to the
 * owning user's active WebSocket connections locally and across instances via Redis Pub/Sub.
 */
@Service
public class SettingsRealtimePublisher {

	private final WebSocketMessageSender messageSender;
	private final ConnectionRegistry connectionRegistry;
	private final WebSocketSessionTerminator sessionTerminator;
	private final InstanceIdentityService identityService;
	private ObjectProvider<RedisEventPublisher> redisEventPublisherProvider;

	public SettingsRealtimePublisher(
			WebSocketMessageSender messageSender,
			ConnectionRegistry connectionRegistry,
			WebSocketSessionTerminator sessionTerminator,
			InstanceIdentityService identityService) {
		this.messageSender = messageSender;
		this.connectionRegistry = connectionRegistry;
		this.sessionTerminator = sessionTerminator;
		this.identityService = identityService;
	}

	@Autowired(required = false)
	public void setRedisEventPublisherProvider(ObjectProvider<RedisEventPublisher> provider) {
		this.redisEventPublisherProvider = provider;
	}

	public void publishSettingsUpdated(String userId, String category) {
		if (userId == null || userId.isBlank()) {
			return;
		}
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("userId", userId);
		payload.put("category", category != null ? category : "all");

		WsEnvelope envelope = messageSender.createEnvelope(
				WsMessageType.USER_SETTINGS_UPDATED,
				userId,
				"settings-" + UUID.randomUUID(),
				payload);
		messageSender.sendToUserConnections(userId, envelope);

		RedisEventPublisher redisPub = redisEventPublisherProvider != null
				? redisEventPublisherProvider.getIfAvailable()
				: null;
		if (redisPub != null) {
			redisPub.publishAsync(
					DistributedEventType.USER_SETTINGS_UPDATED,
					userId,
					null,
					userId,
					null,
					payload);
		}
	}

	public void publishSessionRevoked(String userId, String reason) {
		if (userId == null || userId.isBlank()) {
			return;
		}
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("userId", userId);
		payload.put("reason", reason != null ? reason : "SESSION_REVOKED");

		WsEnvelope envelope = messageSender.createEnvelope(
				WsMessageType.SESSION_REVOKED,
				userId,
				"session-" + UUID.randomUUID(),
				payload);
		messageSender.sendToUserConnections(userId, envelope);

		RedisEventPublisher redisPub = redisEventPublisherProvider != null
				? redisEventPublisherProvider.getIfAvailable()
				: null;
		if (redisPub != null) {
			redisPub.publishAsync(
					DistributedEventType.SESSION_REVOKED,
					userId,
					null,
					userId,
					null,
					payload);
		}
	}

	public void handleDistributedUserSettingsEvent(DistributedEventEnvelope envelope) {
		if (envelope == null || envelope.roomId() == null || envelope.roomId().isBlank()) {
			return;
		}
		if (identityService.getInstanceId().equals(envelope.sourceInstanceId())) {
			return;
		}
		String userId = envelope.roomId();
		WsMessageType wsType = envelope.eventType() == DistributedEventType.SESSION_REVOKED
				? WsMessageType.SESSION_REVOKED
				: WsMessageType.USER_SETTINGS_UPDATED;

		Map<String, Object> payload = envelope.payload() != null ? envelope.payload() : Map.of();
		WsEnvelope outbound = WsEnvelope.of(
				"dist-" + envelope.eventId(),
				wsType,
				userId,
				null,
				envelope.timestamp(),
				payload);
		messageSender.sendToUserConnections(userId, outbound);

		if (wsType == WsMessageType.SESSION_REVOKED) {
			String reason = String.valueOf(payload.getOrDefault("reason", ""));
			if ("PASSWORD_CHANGED".equals(reason) || "REVOKE_OTHER_SESSIONS".equals(reason)) {
				for (WebSocketConnectionMetadata meta : connectionRegistry.findByUserId(userId)) {
					sessionTerminator.closeConnection(
							meta.getConnectionId(),
							new CloseStatus(4401, "Session revoked"));
				}
			}
		}
	}
}
