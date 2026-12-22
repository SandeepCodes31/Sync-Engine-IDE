package com.syncengine.websocket.exception;

import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.protocol.WsPayloads.WsErrorPayload;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.ConnectionRegistry;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Translates protocol, validation, authorization, and unexpected server failures into safe,
 * structured {@code CONNECTION_ERROR} or {@code ROOM_ERROR} envelopes without leaking stack traces.
 */
@Component
public class WebSocketExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(WebSocketExceptionHandler.class);

	private final WebSocketMessageSender messageSender;
	private final ConnectionRegistry connectionRegistry;
	private final DateTimeUtil dateTimeUtil;

	public WebSocketExceptionHandler(
			WebSocketMessageSender messageSender,
			ConnectionRegistry connectionRegistry,
			DateTimeUtil dateTimeUtil) {
		this.messageSender = messageSender;
		this.connectionRegistry = connectionRegistry;
		this.dateTimeUtil = dateTimeUtil;
	}

	public void handleProtocolFailure(
			WebSocketConnectionMetadata connection,
			String roomId,
			String relatedMessageId,
			WebSocketProtocolException ex) {
		WsMessageType errorType = ex.isPresenceScoped()
				? WsMessageType.PRESENCE_ERROR
				: ex.isRoomScoped()
						? WsMessageType.ROOM_ERROR
						: WsMessageType.CONNECTION_ERROR;
		log.warn("WebSocket protocol error connection={} room={} code={} message={}",
				connection != null ? connection.getConnectionId() : "unknown",
				roomId,
				ex.getCode(),
				ex.getMessage());

		if (connection == null) {
			return;
		}
		WsErrorPayload payload = new WsErrorPayload(
				ex.getCode(),
				ex.getMessage(),
				relatedMessageId,
				dateTimeUtil.nowUtc(),
				ex.isRecoverable());
		WsEnvelope envelope = messageSender.createEnvelope(
				errorType,
				roomId,
				relatedMessageId,
				payload);
		messageSender.sendToConnection(connection, envelope);
	}

	public void handleUnexpectedFailure(
			String connectionId,
			String roomId,
			String relatedMessageId,
			Throwable ex) {
		log.error("Unexpected WebSocket processing error connection={} type={}",
				connectionId, ex.getClass().getSimpleName());
		connectionRegistry.findByConnectionId(connectionId).ifPresent(connection -> {
			WsErrorPayload payload = new WsErrorPayload(
					"INTERNAL_SERVER_ERROR",
					"Unable to process WebSocket message",
					relatedMessageId,
					dateTimeUtil.nowUtc(),
					true);
			WsEnvelope envelope = messageSender.createEnvelope(
					WsMessageType.CONNECTION_ERROR,
					roomId,
					relatedMessageId,
					payload);
			messageSender.sendToConnection(connection, envelope);
		});
	}
}
