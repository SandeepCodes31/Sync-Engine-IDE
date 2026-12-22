package com.syncengine.websocket.handler;

import com.syncengine.chat.service.ChatRealtimeBroadcaster;
import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.presence.router.PresenceEventRouter;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.publisher.RedisEventPublisher;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.protocol.WsPayloads.JoinRoomPayload;
import com.syncengine.websocket.protocol.WsPayloads.LeaveRoomPayload;
import com.syncengine.websocket.protocol.WsPayloads.RoomEventPayload;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Handles {@code JOIN_ROOM} and {@code LEAVE_ROOM} requests with workspace authorization.
 */
@Component
public class RoomMessageHandler implements WsMessageHandler {

	private static final Logger log = LoggerFactory.getLogger(RoomMessageHandler.class);

	private final RoomManager roomManager;
	private final WebSocketMessageSender messageSender;
	private final ObjectMapper objectMapper;
	private final ObjectProvider<DocumentCollaborationManager> collaborationManagerProvider;

	public RoomMessageHandler(
			RoomManager roomManager,
			WebSocketMessageSender messageSender,
			ObjectMapper objectMapper,
			ObjectProvider<DocumentCollaborationManager> collaborationManagerProvider) {
		this.roomManager = roomManager;
		this.messageSender = messageSender;
		this.objectMapper = objectMapper;
		this.collaborationManagerProvider = collaborationManagerProvider;
	}

	private ObjectProvider<PresenceEventRouter> presenceEventRouterProvider;
	private ObjectProvider<RedisEventPublisher> redisEventPublisherProvider;
	private ObjectProvider<ChatRealtimeBroadcaster> chatBroadcasterProvider;

	@Autowired(required = false)
	public void setPresenceEventRouterProvider(ObjectProvider<PresenceEventRouter> provider) {
		this.presenceEventRouterProvider = provider;
	}

	@Autowired(required = false)
	public void setRedisEventPublisherProvider(ObjectProvider<RedisEventPublisher> provider) {
		this.redisEventPublisherProvider = provider;
	}

	@Autowired(required = false)
	public void setChatBroadcasterProvider(ObjectProvider<ChatRealtimeBroadcaster> provider) {
		this.chatBroadcasterProvider = provider;
	}

	@Override
	public Set<WsMessageType> supportedTypes() {
		return Set.of(WsMessageType.JOIN_ROOM, WsMessageType.LEAVE_ROOM);
	}

	@Override
	public void handle(WebSocketConnectionMetadata connection, WsEnvelope envelope) {
		if (envelope.type() == WsMessageType.JOIN_ROOM) {
			handleJoinRoom(connection, envelope);
		} else if (envelope.type() == WsMessageType.LEAVE_ROOM) {
			handleLeaveRoom(connection, envelope);
		}
	}

	private void handleJoinRoom(WebSocketConnectionMetadata connection, WsEnvelope envelope) {
		JoinRoomPayload payload = convertPayload(envelope, JoinRoomPayload.class);
		String roomId = resolveRoomId(envelope.roomId(), payload != null ? payload.roomId() : null);

		try {
			RoomEventPayload event = roomManager.joinRoom(
					connection.getConnectionId(),
					connection.getUserId(),
					roomId);
			log.info("WebSocket connection={} user={} joined room={}",
					connection.getConnectionId(), connection.getUserId(), roomId);

			WsEnvelope ack = messageSender.createEnvelope(
					WsMessageType.ROOM_JOINED,
					roomId,
					envelope.messageId(),
					event);
			messageSender.sendToConnection(connection, ack);
			messageSender.broadcastToRoom(roomId, ack, connection.getConnectionId());
			if (redisEventPublisherProvider != null) {
				redisEventPublisherProvider.ifAvailable(publisher -> publisher.publish(
						DistributedEventType.ROOM_JOINED,
						roomId,
						null,
						connection.getUserId(),
						connection.getConnectionId(),
						ack.payload()));
			}
		} catch (WebSocketProtocolException ex) {
			throw new WebSocketProtocolException(ex.getCode(), ex.getMessage(), ex.isRecoverable(), true);
		}
	}

	private void handleLeaveRoom(WebSocketConnectionMetadata connection, WsEnvelope envelope) {
		LeaveRoomPayload payload = convertPayload(envelope, LeaveRoomPayload.class);
		String roomId = resolveRoomId(envelope.roomId(), payload != null ? payload.roomId() : null);

		try {
			RoomEventPayload event = roomManager.leaveRoom(connection.getConnectionId(), roomId);
			collaborationManagerProvider.ifAvailable(
					manager -> manager.removeConnectionFromWorkspace(connection.getConnectionId(), roomId));
			if (presenceEventRouterProvider != null) {
				presenceEventRouterProvider.ifAvailable(
						router -> router.handleLeaveOrDisconnect(connection.getConnectionId(), envelope.messageId()));
			}
			if (chatBroadcasterProvider != null) {
				chatBroadcasterProvider.ifAvailable(
						broadcaster -> broadcaster.clearTypingForConnection(connection.getConnectionId(), roomId));
			}
			log.info("WebSocket connection={} user={} left room={}",
					connection.getConnectionId(), connection.getUserId(), roomId);

			WsEnvelope ack = messageSender.createEnvelope(
					WsMessageType.ROOM_LEFT,
					roomId,
					envelope.messageId(),
					event);
			messageSender.sendToConnection(connection, ack);
			messageSender.broadcastToRoom(roomId, ack, null);
			if (redisEventPublisherProvider != null) {
				redisEventPublisherProvider.ifAvailable(publisher -> publisher.publish(
						DistributedEventType.ROOM_LEFT,
						roomId,
						null,
						connection.getUserId(),
						connection.getConnectionId(),
						ack.payload()));
			}
		} catch (WebSocketProtocolException ex) {
			throw new WebSocketProtocolException(ex.getCode(), ex.getMessage(), ex.isRecoverable(), true);
		}
	}

	private String resolveRoomId(String envelopeRoomId, String payloadRoomId) {
		if (envelopeRoomId != null && payloadRoomId != null && !envelopeRoomId.equals(payloadRoomId)) {
			throw new WebSocketProtocolException(
					"ROOM_ID_MISMATCH",
					"Envelope roomId must match payload roomId",
					true,
					true);
		}
		String resolved = envelopeRoomId != null ? envelopeRoomId : payloadRoomId;
		if (resolved == null || resolved.isBlank()) {
			throw new WebSocketProtocolException(
					"MISSING_ROOM_ID",
					"roomId is required",
					true,
					true);
		}
		return resolved.trim();
	}

	private <T> T convertPayload(WsEnvelope envelope, Class<T> targetType) {
		try {
			if (envelope.payload() == null || envelope.payload().isEmpty()) {
				return null;
			}
			return objectMapper.convertValue(envelope.payload(), targetType);
		} catch (RuntimeException ex) {
			throw new WebSocketProtocolException(
					"INVALID_PAYLOAD",
					"Malformed payload for message type " + envelope.type(),
					true,
					true);
		}
	}
}
