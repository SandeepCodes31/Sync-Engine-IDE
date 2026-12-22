package com.syncengine.websocket.service;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.session.ConnectionRegistry;
import com.syncengine.websocket.session.ConnectionStatus;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Cohesive outbound messaging facade targeting individual connections or authorized room participants.
 */
@Service
public class WebSocketMessageSender {

	public static final String USER_CONTROL_QUEUE = "/queue/ws";
	private static final Logger log = LoggerFactory.getLogger(WebSocketMessageSender.class);
	private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
	};

	private final ObjectProvider<SimpMessagingTemplate> messagingTemplateProvider;
	private final ConnectionRegistry connectionRegistry;
	private final RoomManager roomManager;
	private final ObjectMapper objectMapper;
	private final DateTimeUtil dateTimeUtil;
	private ObjectProvider<SyncPerformanceMetrics> metricsProvider;

	public WebSocketMessageSender(
			ObjectProvider<SimpMessagingTemplate> messagingTemplateProvider,
			ConnectionRegistry connectionRegistry,
			RoomManager roomManager,
			ObjectMapper objectMapper,
			DateTimeUtil dateTimeUtil) {
		this.messagingTemplateProvider = messagingTemplateProvider;
		this.connectionRegistry = connectionRegistry;
		this.roomManager = roomManager;
		this.objectMapper = objectMapper;
		this.dateTimeUtil = dateTimeUtil;
	}

	@Autowired(required = false)
	public void setSyncPerformanceMetricsProvider(ObjectProvider<SyncPerformanceMetrics> provider) {
		this.metricsProvider = provider;
	}

	public WsEnvelope createEnvelope(
			WsMessageType type,
			String roomId,
			String correlationId,
			Object payloadDto) {
		Map<String, Object> payloadMap = payloadDto == null
				? Map.of()
				: objectMapper.convertValue(payloadDto, MAP_TYPE);
		return WsEnvelope.of(
				"srv-" + UUID.randomUUID(),
				type,
				roomId,
				correlationId,
				dateTimeUtil.nowUtc(),
				payloadMap);
	}

	public boolean sendToConnection(
			WebSocketConnectionMetadata targetConnection,
			WsEnvelope envelope) {
		if (targetConnection == null || targetConnection.getStatus() != ConnectionStatus.CONNECTED) {
			return false;
		}
		SimpMessagingTemplate template = messagingTemplateProvider.getIfAvailable();
		if (template == null) {
			return false;
		}
		try {
			// Passing connectionId as both target user segment and simpSessionId guarantees
			// DefaultUserDestinationResolver targets strictly this STOMP session (never bleeding across tabs).
			template.convertAndSendToUser(
					targetConnection.getConnectionId(),
					USER_CONTROL_QUEUE,
					envelope,
					sessionHeaders(targetConnection.getConnectionId()));
			return true;
		} catch (RuntimeException ex) {
			log.warn("Failed delivering {} to connection {}: {}",
					envelope.type(), targetConnection.getConnectionId(), ex.getMessage());
			return false;
		}
	}

	public boolean sendToConnectionId(String connectionId, WsEnvelope envelope) {
		return connectionRegistry.findByConnectionId(connectionId)
				.map(meta -> sendToConnection(meta, envelope))
				.orElse(false);
	}

	/**
	 * Delivers {@code envelope} exclusively to active WebSocket connections authenticated as
	 * {@code userId}. Used for private workspace invitations, sharing updates, and notifications.
	 */
	public int sendToUserConnections(String userId, WsEnvelope envelope) {
		if (userId == null || userId.isBlank() || envelope == null) {
			return 0;
		}
		int delivered = 0;
		for (WebSocketConnectionMetadata meta : connectionRegistry.findByUserId(userId)) {
			if (sendToConnection(meta, envelope)) {
				delivered++;
			}
		}
		return delivered;
	}

	/**
	 * Delivers {@code envelope} exclusively to connections currently registered as members
	 * of {@code roomId} in {@link RoomManager}. Never trusts client-supplied recipient lists.
	 *
	 * @return number of connection deliveries attempted
	 */
	public int broadcastToRoom(String roomId, WsEnvelope envelope, String excludedConnectionId) {
		int delivered = 0;
		for (String targetConnectionId : roomManager.getRoomConnectionIds(roomId)) {
			if (excludedConnectionId != null && excludedConnectionId.equals(targetConnectionId)) {
				continue;
			}
			if (sendToConnectionId(targetConnectionId, envelope)) {
				delivered++;
			}
		}
		if (delivered > 0) {
			SyncPerformanceMetrics metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
			if (metrics != null) {
				metrics.recordWsBroadcastSent();
			}
		}
		return delivered;
	}

	private MessageHeaders sessionHeaders(String connectionId) {
		SimpMessageHeaderAccessor accessor = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
		accessor.setSessionId(connectionId);
		accessor.setLeaveMutable(true);
		return accessor.getMessageHeaders();
	}
}
