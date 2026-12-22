package com.syncengine.chat.handler;

import com.syncengine.chat.dto.ChatUnreadSummaryResponse;
import com.syncengine.chat.dto.CreateChatMessageRequest;
import com.syncengine.chat.exception.ChatRateLimitException;
import com.syncengine.chat.service.ChatRealtimeBroadcaster;
import com.syncengine.chat.service.ChatService;
import com.syncengine.chat.service.ChatService.CreateMessageOutcome;
import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.model.Workspace;
import com.syncengine.service.WorkspaceAuthorizationService;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import com.syncengine.websocket.handler.WsMessageHandler;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import jakarta.annotation.PreDestroy;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Handles real-time workspace chat WebSocket frames ({@code CHAT_MESSAGE}, {@code CHAT_TYPING},
 * and {@code CHAT_READ_RECEIPT}) separately from document CRDT operations, offloading MongoDB
 * persistence off the STOMP inbound thread and emitting {@code CHAT_DELIVERY_ACK} only after
 * durable MongoDB confirmation.
 */
@Component
public class ChatWebSocketHandler implements WsMessageHandler {

	private static final Logger log = LoggerFactory.getLogger(ChatWebSocketHandler.class);

	private final ChatService chatService;
	private final ChatRealtimeBroadcaster broadcaster;
	private final RoomManager roomManager;
	private final WorkspaceAuthorizationService authorizationService;
	private final WebSocketMessageSender messageSender;
	private final ObjectMapper objectMapper;
	private final ExecutorService chatPersistExecutor;
	private ObjectProvider<SyncPerformanceMetrics> metricsProvider;

	public ChatWebSocketHandler(
			ChatService chatService,
			ChatRealtimeBroadcaster broadcaster,
			RoomManager roomManager,
			WorkspaceAuthorizationService authorizationService,
			WebSocketMessageSender messageSender,
			ObjectMapper objectMapper) {
		this.chatService = chatService;
		this.broadcaster = broadcaster;
		this.roomManager = roomManager;
		this.authorizationService = authorizationService;
		this.messageSender = messageSender;
		this.objectMapper = objectMapper;
		AtomicInteger seq = new AtomicInteger(1);
		this.chatPersistExecutor = new ThreadPoolExecutor(
				2,
				8,
				30L,
				TimeUnit.SECONDS,
				new ArrayBlockingQueue<>(512),
				r -> {
					Thread t = new Thread(r, "chat-persist-worker-" + seq.getAndIncrement());
					t.setDaemon(true);
					return t;
				},
				new ThreadPoolExecutor.AbortPolicy());
	}

	@Autowired(required = false)
	public void setSyncPerformanceMetricsProvider(ObjectProvider<SyncPerformanceMetrics> provider) {
		this.metricsProvider = provider;
	}

	@PreDestroy
	public void shutdown() {
		chatPersistExecutor.shutdown();
		try {
			if (!chatPersistExecutor.awaitTermination(3, TimeUnit.SECONDS)) {
				chatPersistExecutor.shutdownNow();
			}
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
			chatPersistExecutor.shutdownNow();
		}
	}

	@Override
	public Set<WsMessageType> supportedTypes() {
		return Set.of(
				WsMessageType.CHAT_MESSAGE,
				WsMessageType.CHAT_TYPING,
				WsMessageType.CHAT_READ_RECEIPT);
	}

	@Override
	public void handle(WebSocketConnectionMetadata connection, WsEnvelope envelope) {
		String workspaceId = requireRoomMembership(connection, envelope);

		switch (envelope.type()) {
			case CHAT_MESSAGE -> handleChatMessage(connection, workspaceId, envelope);
			case CHAT_TYPING -> handleChatTyping(connection, workspaceId, envelope);
			case CHAT_READ_RECEIPT -> handleChatReadReceipt(connection, workspaceId, envelope);
			default -> throw new WebSocketProtocolException(
					"UNSUPPORTED_MESSAGE_TYPE",
					"Unsupported chat message type: " + envelope.type(),
					true);
		}
	}

	private void handleChatMessage(
			WebSocketConnectionMetadata connection,
			String workspaceId,
			WsEnvelope envelope) {
		ChatMessageWsPayload payload = convertPayload(envelope, ChatMessageWsPayload.class);
		String clientMessageId = payload.clientMessageId() != null && !payload.clientMessageId().isBlank()
				? payload.clientMessageId().trim()
				: envelope.messageId();
		CreateChatMessageRequest createReq = new CreateChatMessageRequest(
				payload.content(),
				payload.messageType(),
				payload.language(),
				payload.parentMessageId(),
				clientMessageId);

		// Fast synchronous validation so malformed/unauthorized/over-limit payloads fail immediately
		try {
			authorizationService.requireWorkspaceMember(workspaceId, connection.getUserId());
		} catch (AccessDeniedException ex) {
			throw new WebSocketProtocolException("CHAT_ACCESS_DENIED", ex.getMessage(), false, true);
		} catch (RuntimeException ex) {
			throw new WebSocketProtocolException("INVALID_CHAT_REQUEST", ex.getMessage(), true, true);
		}

		try {
			chatPersistExecutor.execute(() -> persistAndBroadcastAsync(
					connection, workspaceId, envelope.messageId(), clientMessageId, createReq));
		} catch (RejectedExecutionException ex) {
			sendDeliveryAck(
					connection,
					workspaceId,
					envelope.messageId(),
					clientMessageId,
					"PERSISTENCE_FAILED",
					false,
					null,
					"Chat persistence queue is temporarily full; retry shortly");
		}
	}

	private void persistAndBroadcastAsync(
			WebSocketConnectionMetadata connection,
			String workspaceId,
			String envelopeMessageId,
			String clientMessageId,
			CreateChatMessageRequest createReq) {
		long startNanos = System.nanoTime();
		try {
			CreateMessageOutcome outcome = chatService.createMessage(
					workspaceId,
					connection.getUserId(),
					createReq,
					connection.getConnectionId(),
					true);
			SyncPerformanceMetrics metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
			if (metrics != null && outcome.createdNew()) {
				metrics.recordChatMessagePersisted(System.nanoTime() - startNanos);
			}
			String ackStatus = outcome.createdNew() ? "PERSISTED" : "DUPLICATE_IGNORED";
			sendDeliveryAck(
					connection,
					workspaceId,
					envelopeMessageId,
					clientMessageId,
					ackStatus,
					true,
					outcome.message(),
					outcome.createdNew() ? "Chat message stored in MongoDB" : "Duplicate message ignored");
		} catch (ChatRateLimitException ex) {
			sendDeliveryAck(
					connection,
					workspaceId,
					envelopeMessageId,
					clientMessageId,
					"RATE_LIMIT_EXCEEDED",
					false,
					null,
					ex.getMessage());
		} catch (IllegalArgumentException | ResourceNotFoundException | AccessDeniedException ex) {
			sendDeliveryAck(
					connection,
					workspaceId,
					envelopeMessageId,
					clientMessageId,
					"REJECTED",
					false,
					null,
					ex.getMessage());
		} catch (DataAccessException ex) {
			log.warn("MongoDB chat persistence failed for workspace={}: {}", workspaceId, ex.getMessage());
			sendDeliveryAck(
					connection,
					workspaceId,
					envelopeMessageId,
					clientMessageId,
					"PERSISTENCE_FAILED",
					false,
					null,
					"MongoDB temporarily unavailable; message not persisted");
		} catch (Exception ex) {
			log.error("Unexpected chat persistence error for workspace={}: {}", workspaceId, ex.getMessage(), ex);
			sendDeliveryAck(
					connection,
					workspaceId,
					envelopeMessageId,
					clientMessageId,
					"PERSISTENCE_FAILED",
					false,
					null,
					"Failed to persist chat message");
		}
	}

	private void handleChatTyping(
			WebSocketConnectionMetadata connection,
			String workspaceId,
			WsEnvelope envelope) {
		ChatTypingWsPayload payload = convertPayload(envelope, ChatTypingWsPayload.class);
		boolean typing = payload.typing() != null ? payload.typing() : true;
		Workspace workspace = authorizationService.requireWorkspaceMember(workspaceId, connection.getUserId());
		String senderName = chatService.resolveDisplayName(workspace, connection.getUserId());
		broadcaster.publishTyping(
				workspaceId,
				connection.getConnectionId(),
				connection.getUserId(),
				senderName,
				typing);
	}

	private void handleChatReadReceipt(
			WebSocketConnectionMetadata connection,
			String workspaceId,
			WsEnvelope envelope) {
		ChatReadReceiptWsPayload payload = convertPayload(envelope, ChatReadReceiptWsPayload.class);
		if (payload.lastReadMessageId() == null || payload.lastReadMessageId().isBlank()) {
			throw new WebSocketProtocolException(
					"INVALID_PAYLOAD", "lastReadMessageId is required for CHAT_READ_RECEIPT", true, true);
		}
		String messageId = payload.lastReadMessageId().trim();
		authorizationService.validateObjectId(messageId, "Invalid lastReadMessageId format");
		try {
			chatPersistExecutor.execute(() -> {
				try {
					ChatUnreadSummaryResponse summary = chatService.markAsRead(
							workspaceId,
							connection.getUserId(),
							messageId,
							connection.getConnectionId(),
							true);
					WsEnvelope confirm = messageSender.createEnvelope(
							WsMessageType.CHAT_READ_RECEIPT,
							workspaceId,
							envelope.messageId(),
							Map.of(
									"workspaceId", workspaceId,
									"userId", connection.getUserId(),
									"lastReadMessageId", summary.lastReadMessageId(),
									"lastReadCreatedAt", summary.lastReadCreatedAt(),
									"unreadCount", summary.unreadCount()));
					messageSender.sendToConnection(connection, confirm);
				} catch (Exception ex) {
					log.debug("Ignoring async CHAT_READ_RECEIPT error for workspace={}: {}",
							workspaceId, ex.getMessage());
				}
			});
		} catch (RejectedExecutionException ignored) {
			// Best-effort read position update under heavy load
		}
	}

	private void sendDeliveryAck(
			WebSocketConnectionMetadata connection,
			String workspaceId,
			String correlationMessageId,
			String clientMessageId,
			String status,
			boolean persisted,
			Object messageDto,
			String note) {
		Map<String, Object> ackPayload = new HashMap<>();
		ackPayload.put("workspaceId", workspaceId);
		ackPayload.put("clientMessageId", clientMessageId);
		ackPayload.put("status", status);
		ackPayload.put("persisted", persisted);
		ackPayload.put("note", note);
		if (messageDto != null) {
			ackPayload.put("message", messageDto);
		}
		WsEnvelope ack = messageSender.createEnvelope(
				WsMessageType.CHAT_DELIVERY_ACK,
				workspaceId,
				correlationMessageId,
				ackPayload);
		messageSender.sendToConnection(connection, ack);
	}

	private String requireRoomMembership(WebSocketConnectionMetadata connection, WsEnvelope envelope) {
		String workspaceId = envelope.roomId();
		if (workspaceId == null || workspaceId.isBlank()) {
			throw new WebSocketProtocolException(
					"MISSING_ROOM_ID",
					"roomId (workspaceId) is required for chat messages",
					true,
					true);
		}
		roomManager.validateRoomIdFormat(workspaceId);
		if (!roomManager.isConnectionInRoom(connection.getConnectionId(), workspaceId)) {
			throw new WebSocketProtocolException(
					"NOT_IN_ROOM",
					"Join the workspace room before using collaborative chat",
					true,
					true);
		}
		return workspaceId.trim();
	}

	private <T> T convertPayload(WsEnvelope envelope, Class<T> targetType) {
		try {
			if (envelope.payload() == null || envelope.payload().isEmpty()) {
				throw new IllegalArgumentException("Empty payload");
			}
			return objectMapper.convertValue(envelope.payload(), targetType);
		} catch (RuntimeException ex) {
			throw new WebSocketProtocolException(
					"INVALID_PAYLOAD",
					"Malformed payload for " + envelope.type(),
					true,
					true);
		}
	}

	public record ChatMessageWsPayload(
			String content,
			String messageType,
			String language,
			String parentMessageId,
			String clientMessageId) {
	}

	public record ChatTypingWsPayload(Boolean typing) {
	}

	public record ChatReadReceiptWsPayload(String lastReadMessageId) {
	}
}
