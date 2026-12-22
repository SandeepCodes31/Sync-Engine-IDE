package com.syncengine.websocket.routing;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.security.StompAuthChannelInterceptor;
import com.syncengine.security.UserPrincipal;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.config.WebSocketProperties;
import com.syncengine.websocket.exception.WebSocketExceptionHandler;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import com.syncengine.websocket.handler.WsMessageHandler;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.protocol.WsPayloads.DocumentOperationAckPayload;
import com.syncengine.websocket.protocol.WsPayloads.MessageAckPayload;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.ConnectionRegistry;
import com.syncengine.websocket.session.ConnectionStatus;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.security.Principal;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Validates incoming {@link WsEnvelope} frames, enforces rate limits and duplicate detection,
 * and dispatches valid messages to modular {@link WsMessageHandler} implementations.
 */
@Service
public class WebSocketMessageRouter {

	private static final Logger log = LoggerFactory.getLogger(WebSocketMessageRouter.class);
	private static final int MAX_MESSAGE_ID_LENGTH = 128;
	private static final int MAX_ROOM_ID_LENGTH = 64;

	private final Map<WsMessageType, WsMessageHandler> handlersByType = new EnumMap<>(WsMessageType.class);
	private final ConnectionRegistry connectionRegistry;
	private final WebSocketMessageSender messageSender;
	private final WebSocketExceptionHandler exceptionHandler;
	private final WebSocketProperties properties;
	private final DateTimeUtil dateTimeUtil;
	private ObjectProvider<SyncPerformanceMetrics> metricsProvider;

	public WebSocketMessageRouter(
			List<WsMessageHandler> handlers,
			ConnectionRegistry connectionRegistry,
			WebSocketMessageSender messageSender,
			WebSocketExceptionHandler exceptionHandler,
			WebSocketProperties properties,
			DateTimeUtil dateTimeUtil) {
		for (WsMessageHandler handler : handlers) {
			for (WsMessageType type : handler.supportedTypes()) {
				if (handlersByType.containsKey(type)) {
					throw new IllegalStateException("Duplicate WsMessageHandler registered for " + type);
				}
				handlersByType.put(type, handler);
			}
		}
		this.connectionRegistry = connectionRegistry;
		this.messageSender = messageSender;
		this.exceptionHandler = exceptionHandler;
		this.properties = properties;
		this.dateTimeUtil = dateTimeUtil;
	}

	@Autowired(required = false)
	public void setSyncPerformanceMetricsProvider(ObjectProvider<SyncPerformanceMetrics> provider) {
		this.metricsProvider = provider;
	}

	public void route(String connectionId, Principal user, WsEnvelope envelope) {
		UserPrincipal principal = StompAuthChannelInterceptor.extractPrincipal(user);
		Instant now = dateTimeUtil.nowUtc();

		WebSocketConnectionMetadata connection = connectionRegistry.findByConnectionId(connectionId)
				.orElseGet(() -> connectionRegistry.register(
						connectionId,
						principal.getId(),
						principal.getUsername(),
						principal.getDisplayUsername(),
						now));

		if (connection.getStatus() != ConnectionStatus.CONNECTED) {
			return;
		}

		String roomId = envelope != null ? envelope.roomId() : null;
		String messageId = envelope != null ? envelope.messageId() : null;

		try {
			validateEnvelope(envelope);
			SyncPerformanceMetrics metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
			if (metrics != null) {
				metrics.recordWsMessageReceived();
			}

			if (!connection.checkRateLimit(
					now, properties.rateLimitWindowSeconds(), properties.maxMessagesPerWindow())) {
				if (metrics != null) {
					metrics.recordRateLimitViolation();
				}
				log.warn("WebSocket rate limit exceeded connection={} user={}",
						connection.getConnectionId(), connection.getUserId());
				throw new WebSocketProtocolException(
						"RATE_LIMIT_EXCEEDED",
						"WebSocket message rate limit exceeded",
						true);
			}

			if (connection.markMessageSeenIfNew(envelope.messageId(), now)) {
				handleDuplicateMessage(connection, envelope);
				return;
			}

			WsMessageHandler handler = handlersByType.get(envelope.type());
			if (handler == null) {
				throw new WebSocketProtocolException(
						"UNSUPPORTED_MESSAGE_TYPE",
						"Unsupported client WebSocket message type: " + envelope.type(),
						true);
			}

			handler.handle(connection, envelope);
		} catch (WebSocketProtocolException ex) {
			exceptionHandler.handleProtocolFailure(connection, roomId, messageId, ex);
		} catch (RuntimeException ex) {
			exceptionHandler.handleUnexpectedFailure(connectionId, roomId, messageId, ex);
		}
	}

	private void validateEnvelope(WsEnvelope envelope) {
		if (envelope == null) {
			throw new WebSocketProtocolException("INVALID_MESSAGE", "Message envelope must not be null", true);
		}
		if (envelope.protocolVersion() == null
				|| envelope.protocolVersion() != WsEnvelope.CURRENT_PROTOCOL_VERSION) {
			throw new WebSocketProtocolException(
					"UNSUPPORTED_PROTOCOL_VERSION",
					"Unsupported WebSocket protocol version: " + envelope.protocolVersion(),
					false);
		}
		if (envelope.messageId() == null || envelope.messageId().isBlank()
				|| envelope.messageId().length() > MAX_MESSAGE_ID_LENGTH) {
			throw new WebSocketProtocolException(
					"INVALID_MESSAGE_ID",
					"messageId must be non-blank and <= " + MAX_MESSAGE_ID_LENGTH + " chars",
					true);
		}
		if (envelope.type() == null) {
			throw new WebSocketProtocolException(
					"MISSING_MESSAGE_TYPE",
					"WebSocket message type is required",
					true);
		}
		if (envelope.roomId() != null && envelope.roomId().length() > MAX_ROOM_ID_LENGTH) {
			throw new WebSocketProtocolException(
					"INVALID_ROOM_ID",
					"roomId exceeds maximum allowed length",
					true);
		}
	}

	private void handleDuplicateMessage(WebSocketConnectionMetadata connection, WsEnvelope envelope) {
		if (envelope.type() == WsMessageType.CLIENT_MESSAGE) {
			WsEnvelope ack = messageSender.createEnvelope(
					WsMessageType.MESSAGE_ACK,
					envelope.roomId(),
					envelope.messageId(),
					new MessageAckPayload(envelope.messageId(), "DUPLICATE_IGNORED", envelope.roomId()));
			messageSender.sendToConnection(connection, ack);
		} else if (envelope.type() == WsMessageType.DOCUMENT_OPERATION) {
			Object rawDocId = envelope.payload().get("documentId");
			Object rawOpId = envelope.payload().get("operationId");
			WsEnvelope ack = messageSender.createEnvelope(
					WsMessageType.DOCUMENT_OPERATION_ACK,
					envelope.roomId(),
					envelope.messageId(),
					new DocumentOperationAckPayload(
							rawDocId != null ? rawDocId.toString() : null,
							rawOpId != null ? rawOpId.toString() : null,
							"DUPLICATE_IGNORED",
							0L,
							0,
							0,
							"Duplicate transport messageId ignored"));
			messageSender.sendToConnection(connection, ack);
		} else if (envelope.type() == WsMessageType.DOCUMENT_OPERATION_BATCH) {
			Object rawDocId = envelope.payload().get("documentId");
			WsEnvelope ack = messageSender.createEnvelope(
					WsMessageType.DOCUMENT_OPERATION_BATCH_ACK,
					envelope.roomId(),
					envelope.messageId(),
					new com.syncengine.websocket.protocol.WsPayloads.DocumentOperationBatchAckPayload(
							rawDocId != null ? rawDocId.toString() : null,
							java.util.List.of(),
							"DUPLICATE_IGNORED",
							0L,
							0,
							0,
							"Duplicate transport batch messageId ignored",
							true));
			messageSender.sendToConnection(connection, ack);
		}
	}
}
