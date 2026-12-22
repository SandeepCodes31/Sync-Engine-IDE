package com.syncengine.chat.service;

import com.syncengine.chat.dto.ChatMessageResponse;
import com.syncengine.chat.dto.ChatUnreadSummaryResponse;
import com.syncengine.redis.event.DistributedEventEnvelope;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.publisher.RedisEventPublisher;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.ConnectionRegistry;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Coordinates local WebSocket room broadcasts and distributed Redis Pub/Sub events for
 * workspace chat messages, ephemeral typing indicators, and read receipts.
 */
@Service
public class ChatRealtimeBroadcaster {

	private static final Logger log = LoggerFactory.getLogger(ChatRealtimeBroadcaster.class);
	private static final long TYPING_THROTTLE_MS = 1_200L;
	private static final long TYPING_TTL_MS = 5_000L;
	private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
	};

	private final ObjectProvider<WebSocketMessageSender> messageSenderProvider;
	private final ObjectProvider<RoomManager> roomManagerProvider;
	private final ObjectProvider<ConnectionRegistry> connectionRegistryProvider;
	private final ObjectProvider<RedisEventPublisher> redisPublisherProvider;
	private final ObjectMapper objectMapper;
	private final DateTimeUtil dateTimeUtil;

	// Ephemeral per-connection typing map: connectionId -> workspaceId -> TypingEntry
	private final ConcurrentHashMap<String, ConcurrentHashMap<String, TypingEntry>> activeTypingByConnection =
			new ConcurrentHashMap<>();

	@Autowired
	public ChatRealtimeBroadcaster(
			ObjectProvider<WebSocketMessageSender> messageSenderProvider,
			ObjectProvider<RoomManager> roomManagerProvider,
			ObjectProvider<ConnectionRegistry> connectionRegistryProvider,
			ObjectProvider<RedisEventPublisher> redisPublisherProvider,
			ObjectMapper objectMapper,
			DateTimeUtil dateTimeUtil) {
		this.messageSenderProvider = messageSenderProvider;
		this.roomManagerProvider = roomManagerProvider;
		this.connectionRegistryProvider = connectionRegistryProvider;
		this.redisPublisherProvider = redisPublisherProvider;
		this.objectMapper = objectMapper;
		this.dateTimeUtil = dateTimeUtil;
	}

	public void publishMessageCreated(
			String workspaceId,
			ChatMessageResponse message,
			String originConnectionId) {
		clearTypingOnMessageSent(originConnectionId, workspaceId, message.senderId(), message.senderName());
		Map<String, Object> payload = new HashMap<>();
		payload.put("workspaceId", workspaceId);
		payload.put("message", toMap(message));
		broadcastLocalAndDistributed(
				WsMessageType.CHAT_MESSAGE_CREATED,
				DistributedEventType.CHAT_MESSAGE_CREATED,
				workspaceId,
				message.senderId(),
				originConnectionId,
				payload,
				null);
	}

	public void publishMessageUpdated(
			String workspaceId,
			ChatMessageResponse message,
			String originConnectionId) {
		Map<String, Object> payload = new HashMap<>();
		payload.put("workspaceId", workspaceId);
		payload.put("message", toMap(message));
		broadcastLocalAndDistributed(
				WsMessageType.CHAT_MESSAGE_UPDATED,
				DistributedEventType.CHAT_MESSAGE_UPDATED,
				workspaceId,
				message.senderId(),
				originConnectionId,
				payload,
				null);
	}

	public void publishMessageDeleted(
			String workspaceId,
			ChatMessageResponse message,
			String actorUserId,
			String originConnectionId) {
		Map<String, Object> payload = new HashMap<>();
		payload.put("workspaceId", workspaceId);
		payload.put("message", toMap(message));
		payload.put("messageId", message.id());
		payload.put("deletedByUserId", actorUserId);
		broadcastLocalAndDistributed(
				WsMessageType.CHAT_MESSAGE_DELETED,
				DistributedEventType.CHAT_MESSAGE_DELETED,
				workspaceId,
				actorUserId,
				originConnectionId,
				payload,
				null);
	}

	public boolean publishTyping(
			String workspaceId,
			String connectionId,
			String userId,
			String senderName,
			boolean typing) {
		if (workspaceId == null || connectionId == null || userId == null) {
			return false;
		}
		Instant now = dateTimeUtil.nowUtc();
		long nowMs = now.toEpochMilli();

		ConcurrentHashMap<String, TypingEntry> byWorkspace =
				activeTypingByConnection.computeIfAbsent(connectionId, ignored -> new ConcurrentHashMap<>());
		if (typing) {
			TypingEntry previous = byWorkspace.get(workspaceId);
			if (previous != null && (nowMs - previous.lastEmittedMs()) < TYPING_THROTTLE_MS) {
				previous.refreshExpiresAt(nowMs + TYPING_TTL_MS);
				return false;
			}
			byWorkspace.put(workspaceId, new TypingEntry(userId, senderName, nowMs, nowMs + TYPING_TTL_MS));
		} else {
			TypingEntry removed = byWorkspace.remove(workspaceId);
			if (byWorkspace.isEmpty()) {
				activeTypingByConnection.remove(connectionId, byWorkspace);
			}
			if (removed == null) {
				return false;
			}
		}

		Map<String, Object> payload = new HashMap<>();
		payload.put("workspaceId", workspaceId);
		payload.put("userId", userId);
		payload.put("username", senderName);
		payload.put("connectionId", connectionId);
		payload.put("typing", typing);
		payload.put("expiresAt", now.plusMillis(TYPING_TTL_MS));

		broadcastLocalAndDistributed(
				WsMessageType.CHAT_TYPING,
				DistributedEventType.CHAT_TYPING,
				workspaceId,
				userId,
				connectionId,
				payload,
				connectionId);
		return true;
	}

	public void clearTypingForConnection(String connectionId, String specificWorkspaceId) {
		if (connectionId == null) {
			return;
		}
		ConcurrentHashMap<String, TypingEntry> byWorkspace = activeTypingByConnection.get(connectionId);
		if (byWorkspace == null || byWorkspace.isEmpty()) {
			return;
		}
		if (specificWorkspaceId != null) {
			TypingEntry removed = byWorkspace.remove(specificWorkspaceId);
			if (byWorkspace.isEmpty()) {
				activeTypingByConnection.remove(connectionId, byWorkspace);
			}
			if (removed != null && removed.expiresAtMs() > System.currentTimeMillis()) {
				emitTypingStopped(specificWorkspaceId, connectionId, removed.userId(), removed.username());
			}
			return;
		}
		activeTypingByConnection.remove(connectionId);
		long nowMs = System.currentTimeMillis();
		for (var entry : byWorkspace.entrySet()) {
			TypingEntry state = entry.getValue();
			if (state.expiresAtMs() > nowMs) {
				emitTypingStopped(entry.getKey(), connectionId, state.userId(), state.username());
			}
		}
	}

	public void publishReadReceipt(
			String workspaceId,
			ChatUnreadSummaryResponse summary,
			String userId,
			String originConnectionId) {
		Map<String, Object> payload = new HashMap<>();
		payload.put("workspaceId", workspaceId);
		payload.put("userId", userId);
		payload.put("lastReadMessageId", summary.lastReadMessageId());
		payload.put("lastReadCreatedAt", summary.lastReadCreatedAt());
		payload.put("unreadCount", summary.unreadCount());

		WebSocketMessageSender sender = messageSenderProvider.getIfAvailable();
		RoomManager roomManager = roomManagerProvider.getIfAvailable();
		ConnectionRegistry registry = connectionRegistryProvider.getIfAvailable();
		if (sender != null && roomManager != null && registry != null) {
			WsEnvelope env = sender.createEnvelope(WsMessageType.CHAT_READ_RECEIPT, workspaceId, null, payload);
			deliverReadReceiptToUserInRoom(roomManager, registry, sender, workspaceId, userId, originConnectionId, env);
		}
		if (redisPublisherProvider != null) {
			redisPublisherProvider.ifAvailable(pub -> pub.publishAsync(
					DistributedEventType.CHAT_READ_RECEIPT,
					workspaceId,
					null,
					userId,
					originConnectionId,
					payload));
		}
	}

	public void handleDistributedChatEvent(DistributedEventEnvelope envelope) {
		if (envelope == null || envelope.roomId() == null) {
			return;
		}
		WebSocketMessageSender sender = messageSenderProvider.getIfAvailable();
		if (sender == null) {
			return;
		}

		WsMessageType targetType = switch (envelope.eventType()) {
			case CHAT_MESSAGE_CREATED -> WsMessageType.CHAT_MESSAGE_CREATED;
			case CHAT_MESSAGE_UPDATED -> WsMessageType.CHAT_MESSAGE_UPDATED;
			case CHAT_MESSAGE_DELETED -> WsMessageType.CHAT_MESSAGE_DELETED;
			case CHAT_TYPING -> WsMessageType.CHAT_TYPING;
			case CHAT_READ_RECEIPT -> WsMessageType.CHAT_READ_RECEIPT;
			default -> null;
		};
		if (targetType == null) {
			return;
		}

		WsEnvelope outbound = WsEnvelope.of(
				"dist-" + envelope.eventId(),
				targetType,
				envelope.roomId(),
				null,
				envelope.timestamp(),
				envelope.payload());

		if (targetType == WsMessageType.CHAT_READ_RECEIPT) {
			RoomManager roomManager = roomManagerProvider.getIfAvailable();
			ConnectionRegistry registry = connectionRegistryProvider.getIfAvailable();
			if (roomManager != null && registry != null && envelope.userId() != null) {
				deliverReadReceiptToUserInRoom(
						roomManager, registry, sender, envelope.roomId(), envelope.userId(), null, outbound);
			}
			return;
		}

		String excludedConn = targetType == WsMessageType.CHAT_TYPING ? envelope.connectionId() : null;
		sender.broadcastToRoom(envelope.roomId(), outbound, excludedConn);
	}

	private void broadcastLocalAndDistributed(
			WsMessageType wsType,
			DistributedEventType distType,
			String workspaceId,
			String userId,
			String connectionId,
			Map<String, Object> payload,
			String excludedLocalConnectionId) {
		WebSocketMessageSender sender = messageSenderProvider.getIfAvailable();
		if (sender != null) {
			WsEnvelope outbound = sender.createEnvelope(wsType, workspaceId, null, payload);
			sender.broadcastToRoom(workspaceId, outbound, excludedLocalConnectionId);
		}
		if (redisPublisherProvider != null) {
			redisPublisherProvider.ifAvailable(pub -> pub.publishAsync(
					distType,
					workspaceId,
					null,
					userId,
					connectionId,
					payload));
		}
	}

	private void deliverReadReceiptToUserInRoom(
			RoomManager roomManager,
			ConnectionRegistry registry,
			WebSocketMessageSender sender,
			String workspaceId,
			String userId,
			String excludedConnectionId,
			WsEnvelope envelope) {
		List<WebSocketConnectionMetadata> userConns = registry.findByUserId(userId);
		for (WebSocketConnectionMetadata conn : userConns) {
			if (excludedConnectionId != null && excludedConnectionId.equals(conn.getConnectionId())) {
				continue;
			}
			if (roomManager.isConnectionInRoom(conn.getConnectionId(), workspaceId)) {
				sender.sendToConnection(conn, envelope);
			}
		}
	}

	private void clearTypingOnMessageSent(
			String connectionId,
			String workspaceId,
			String userId,
			String username) {
		if (connectionId == null || workspaceId == null) {
			return;
		}
		ConcurrentHashMap<String, TypingEntry> byWorkspace = activeTypingByConnection.get(connectionId);
		if (byWorkspace == null) {
			return;
		}
		TypingEntry removed = byWorkspace.remove(workspaceId);
		if (byWorkspace.isEmpty()) {
			activeTypingByConnection.remove(connectionId, byWorkspace);
		}
		if (removed != null) {
			emitTypingStopped(workspaceId, connectionId, userId, username);
		}
	}

	private void emitTypingStopped(
			String workspaceId,
			String connectionId,
			String userId,
			String username) {
		Instant now = dateTimeUtil.nowUtc();
		Map<String, Object> payload = new HashMap<>();
		payload.put("workspaceId", workspaceId);
		payload.put("userId", userId);
		payload.put("username", username);
		payload.put("connectionId", connectionId);
		payload.put("typing", false);
		payload.put("expiresAt", now);
		broadcastLocalAndDistributed(
				WsMessageType.CHAT_TYPING,
				DistributedEventType.CHAT_TYPING,
				workspaceId,
				userId,
				connectionId,
				payload,
				connectionId);
	}

	private Map<String, Object> toMap(Object dto) {
		try {
			return objectMapper.convertValue(dto, MAP_TYPE);
		} catch (Exception ex) {
			log.warn("Failed converting chat DTO for broadcast: {}", ex.getMessage());
			return Map.of();
		}
	}

	private static final class TypingEntry {
		private final String userId;
		private final String username;
		private final long lastEmittedMs;
		private volatile long expiresAtMs;

		TypingEntry(String userId, String username, long lastEmittedMs, long expiresAtMs) {
			this.userId = userId;
			this.username = username;
			this.lastEmittedMs = lastEmittedMs;
			this.expiresAtMs = expiresAtMs;
		}

		String userId() {
			return userId;
		}

		String username() {
			return username;
		}

		long lastEmittedMs() {
			return lastEmittedMs;
		}

		long expiresAtMs() {
			return expiresAtMs;
		}

		void refreshExpiresAt(long nextExpiresAtMs) {
			this.expiresAtMs = nextExpiresAtMs;
		}
	}
}
