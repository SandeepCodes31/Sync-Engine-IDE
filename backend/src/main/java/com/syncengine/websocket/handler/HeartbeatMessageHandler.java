package com.syncengine.websocket.handler;

import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.config.WebSocketProperties;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.protocol.WsPayloads.ConnectionAckPayload;
import com.syncengine.websocket.protocol.WsPayloads.PingPongPayload;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.ConnectionRegistry;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.time.Instant;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Handles application-level heartbeat ({@code PING}/{@code PONG}) and explicit
 * {@code CONNECTED} handshake acknowledgement requests.
 */
@Component
public class HeartbeatMessageHandler implements WsMessageHandler {

	private final ConnectionRegistry connectionRegistry;
	private final WebSocketMessageSender messageSender;
	private final WebSocketProperties properties;
	private final DateTimeUtil dateTimeUtil;
	private final ObjectMapper objectMapper;

	public HeartbeatMessageHandler(
			ConnectionRegistry connectionRegistry,
			WebSocketMessageSender messageSender,
			WebSocketProperties properties,
			DateTimeUtil dateTimeUtil,
			ObjectMapper objectMapper) {
		this.connectionRegistry = connectionRegistry;
		this.messageSender = messageSender;
		this.properties = properties;
		this.dateTimeUtil = dateTimeUtil;
		this.objectMapper = objectMapper;
	}

	@Override
	public Set<WsMessageType> supportedTypes() {
		return Set.of(WsMessageType.CONNECTED, WsMessageType.PING, WsMessageType.PONG);
	}

	@Override
	public void handle(WebSocketConnectionMetadata connection, WsEnvelope envelope) {
		Instant now = dateTimeUtil.nowUtc();
		connectionRegistry.touchHeartbeat(connection.getConnectionId(), now);

		if (envelope.type() == WsMessageType.CONNECTED) {
			WsEnvelope ack = messageSender.createEnvelope(
					WsMessageType.CONNECTION_ACK,
					null,
					envelope.messageId(),
					new ConnectionAckPayload(
							connection.getConnectionId(),
							connection.getUserId(),
							connection.getUsername(),
							properties.heartbeatIntervalMs(),
							properties.heartbeatTimeoutMs()));
			messageSender.sendToConnection(connection, ack);
			return;
		}

		PingPongPayload incoming = parsePingPong(envelope);
		if (envelope.type() == WsMessageType.PING) {
			WsEnvelope pong = messageSender.createEnvelope(
					WsMessageType.PONG,
					envelope.roomId(),
					envelope.messageId(),
					new PingPongPayload(
							incoming != null ? incoming.clientTimestampEpochMs() : null,
							now.toEpochMilli()));
			messageSender.sendToConnection(connection, pong);
		}
	}

	private PingPongPayload parsePingPong(WsEnvelope envelope) {
		if (envelope.payload() == null || envelope.payload().isEmpty()) {
			return null;
		}
		try {
			return objectMapper.convertValue(envelope.payload(), PingPongPayload.class);
		} catch (RuntimeException ex) {
			throw new WebSocketProtocolException(
					"INVALID_PAYLOAD",
					"Malformed heartbeat payload",
					true);
		}
	}
}
