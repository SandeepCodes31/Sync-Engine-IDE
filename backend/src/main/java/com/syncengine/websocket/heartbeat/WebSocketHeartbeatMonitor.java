package com.syncengine.websocket.heartbeat;

import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.presence.router.PresenceEventRouter;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.publisher.RedisEventPublisher;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.config.WebSocketProperties;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.protocol.WsPayloads.DisconnectedPayload;
import com.syncengine.websocket.protocol.WsPayloads.PingPongPayload;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.ConnectionRegistry;
import com.syncengine.websocket.session.ConnectionStatus;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import com.syncengine.websocket.session.WebSocketSessionTerminator;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;

/**
 * Single scheduled task monitoring application-level WebSocket heartbeats across all
 * connections without creating per-connection threads.
 */
@Component
public class WebSocketHeartbeatMonitor {

	private static final Logger log = LoggerFactory.getLogger(WebSocketHeartbeatMonitor.class);

	private final ConnectionRegistry connectionRegistry;
	private final RoomManager roomManager;
	private final WebSocketMessageSender messageSender;
	private final WebSocketSessionTerminator sessionTerminator;
	private final WebSocketProperties properties;
	private final DateTimeUtil dateTimeUtil;
	private final ObjectProvider<DocumentCollaborationManager> collaborationManagerProvider;

	public WebSocketHeartbeatMonitor(
			ConnectionRegistry connectionRegistry,
			RoomManager roomManager,
			WebSocketMessageSender messageSender,
			WebSocketSessionTerminator sessionTerminator,
			WebSocketProperties properties,
			DateTimeUtil dateTimeUtil,
			ObjectProvider<DocumentCollaborationManager> collaborationManagerProvider) {
		this.connectionRegistry = connectionRegistry;
		this.roomManager = roomManager;
		this.messageSender = messageSender;
		this.sessionTerminator = sessionTerminator;
		this.properties = properties;
		this.dateTimeUtil = dateTimeUtil;
		this.collaborationManagerProvider = collaborationManagerProvider;
	}

	private ObjectProvider<PresenceEventRouter> presenceEventRouterProvider;
	private ObjectProvider<RedisEventPublisher> redisEventPublisherProvider;

	@Autowired(required = false)
	public void setPresenceEventRouterProvider(ObjectProvider<PresenceEventRouter> provider) {
		this.presenceEventRouterProvider = provider;
	}

	@Autowired(required = false)
	public void setRedisEventPublisherProvider(ObjectProvider<RedisEventPublisher> provider) {
		this.redisEventPublisherProvider = provider;
	}

	@Scheduled(fixedDelayString = "${app.websocket.heartbeat-interval-ms:15000}")
	public void sweepConnections() {
		Instant now = dateTimeUtil.nowUtc();
		Instant cutoff = now.minusMillis(properties.heartbeatTimeoutMs());

		List<WebSocketConnectionMetadata> timedOut = connectionRegistry.findTimedOutConnections(cutoff);
		for (WebSocketConnectionMetadata stale : timedOut) {
			evictTimedOutConnection(stale.getConnectionId());
		}

		PingPongPayload serverPingPayload = new PingPongPayload(null, now.toEpochMilli());
		for (WebSocketConnectionMetadata active : connectionRegistry.findAllActive()) {
			if (active.getStatus() == ConnectionStatus.CONNECTED) {
				WsEnvelope ping = messageSender.createEnvelope(
						WsMessageType.PING,
						null,
						null,
						serverPingPayload);
				messageSender.sendToConnection(active, ping);
			}
		}
	}

	public void evictTimedOutConnection(String connectionId) {
		connectionRegistry.remove(connectionId).ifPresent(removed -> {
			log.warn("WebSocket heartbeat timeout connection={} user={}",
					removed.getConnectionId(), removed.getUserId());

			WsEnvelope disconnectedEnvelope = messageSender.createEnvelope(
					WsMessageType.DISCONNECTED,
					null,
					null,
					new DisconnectedPayload(removed.getConnectionId(), "HEARTBEAT_TIMEOUT"));
			messageSender.sendToConnection(removed, disconnectedEnvelope);

			collaborationManagerProvider.ifAvailable(
					manager -> manager.removeConnectionFromAllDocuments(removed.getConnectionId()));
			if (presenceEventRouterProvider != null) {
				presenceEventRouterProvider.ifAvailable(
						router -> router.handleLeaveOrDisconnect(removed.getConnectionId(), null));
			}

			roomManager.removeConnectionFromAllRooms(removed).forEach(leftEvent -> {
				WsEnvelope leftEnvelope = messageSender.createEnvelope(
						WsMessageType.ROOM_LEFT,
						leftEvent.roomId(),
						null,
						leftEvent);
				messageSender.broadcastToRoom(leftEvent.roomId(), leftEnvelope, null);
				if (redisEventPublisherProvider != null) {
					redisEventPublisherProvider.ifAvailable(publisher -> publisher.publish(
							DistributedEventType.ROOM_LEFT,
							leftEvent.roomId(),
							null,
							removed.getUserId(),
							removed.getConnectionId(),
							leftEnvelope.payload()));
				}
			});

			sessionTerminator.closeConnection(
					removed.getConnectionId(),
					CloseStatus.SESSION_NOT_RELIABLE);
		});
	}
}
