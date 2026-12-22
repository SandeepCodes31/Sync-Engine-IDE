package com.syncengine.websocket.handler;

import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.publisher.RedisEventPublisher;
import com.syncengine.websocket.config.WebSocketProperties;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.protocol.WsPayloads.ClientMessagePayload;
import com.syncengine.websocket.protocol.WsPayloads.MessageAckPayload;
import com.syncengine.websocket.protocol.WsPayloads.RoomBroadcastPayload;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Handles generic room communication messages ({@code CLIENT_MESSAGE} -> {@code ROOM_BROADCAST}
 * + sender {@code MESSAGE_ACK}) strictly enforcing active room membership.
 */
@Component
public class CommunicationMessageHandler implements WsMessageHandler {

	private final RoomManager roomManager;
	private final WebSocketMessageSender messageSender;
	private final WebSocketProperties properties;
	private final ObjectMapper objectMapper;
	private ObjectProvider<RedisEventPublisher> redisEventPublisherProvider;

	public CommunicationMessageHandler(
			RoomManager roomManager,
			WebSocketMessageSender messageSender,
			WebSocketProperties properties,
			ObjectMapper objectMapper) {
		this.roomManager = roomManager;
		this.messageSender = messageSender;
		this.properties = properties;
		this.objectMapper = objectMapper;
	}

	@Autowired(required = false)
	public void setRedisEventPublisherProvider(ObjectProvider<RedisEventPublisher> provider) {
		this.redisEventPublisherProvider = provider;
	}

	@Override
	public Set<WsMessageType> supportedTypes() {
		return Set.of(WsMessageType.CLIENT_MESSAGE);
	}

	@Override
	public void handle(WebSocketConnectionMetadata connection, WsEnvelope envelope) {
		String roomId = envelope.roomId();
		if (roomId == null || roomId.isBlank()) {
			throw new WebSocketProtocolException(
					"MISSING_ROOM_ID",
					"roomId is required for room messages",
					true,
					true);
		}
		roomManager.validateRoomIdFormat(roomId);
		if (!roomManager.isConnectionInRoom(connection.getConnectionId(), roomId)) {
			throw new WebSocketProtocolException(
					"NOT_IN_ROOM",
					"Join the room before sending messages to it",
					true,
					true);
		}

		ClientMessagePayload payload = parsePayload(envelope);
		if (payload.content() == null || payload.content().isBlank()) {
			throw new WebSocketProtocolException(
					"INVALID_PAYLOAD",
					"Message content must not be blank",
					true,
					true);
		}
		if (payload.content().length() > properties.maxMessageLength()) {
			throw new WebSocketProtocolException(
					"MESSAGE_TOO_LARGE",
					"Message content exceeds maximum allowed length",
					true,
					true);
		}

		RoomBroadcastPayload broadcastPayload = new RoomBroadcastPayload(
				roomId,
				connection.getConnectionId(),
				connection.getUserId(),
				connection.getUsername(),
				payload.content(),
				payload.metadata() != null ? payload.metadata() : Map.of());

		WsEnvelope broadcastEnvelope = messageSender.createEnvelope(
				WsMessageType.ROOM_BROADCAST,
				roomId,
				envelope.messageId(),
				broadcastPayload);

		roomManager.getRoomConnectionIds(roomId);
		messageSender.broadcastToRoom(roomId, broadcastEnvelope, null);
		if (redisEventPublisherProvider != null) {
			redisEventPublisherProvider.ifAvailable(publisher -> publisher.publish(
					DistributedEventType.ROOM_BROADCAST,
					roomId,
					null,
					connection.getUserId(),
					connection.getConnectionId(),
					broadcastEnvelope.payload()));
		}

		WsEnvelope ack = messageSender.createEnvelope(
				WsMessageType.MESSAGE_ACK,
				roomId,
				envelope.messageId(),
				new MessageAckPayload(envelope.messageId(), "ACCEPTED_FOR_ROUTING", roomId));
		messageSender.sendToConnection(connection, ack);
	}

	private ClientMessagePayload parsePayload(WsEnvelope envelope) {
		try {
			if (envelope.payload() == null || envelope.payload().isEmpty()) {
				throw new IllegalArgumentException("Empty payload");
			}
			return objectMapper.convertValue(envelope.payload(), ClientMessagePayload.class);
		} catch (RuntimeException ex) {
			throw new WebSocketProtocolException(
					"INVALID_PAYLOAD",
					"Malformed CLIENT_MESSAGE payload",
					true,
					true);
		}
	}
}
