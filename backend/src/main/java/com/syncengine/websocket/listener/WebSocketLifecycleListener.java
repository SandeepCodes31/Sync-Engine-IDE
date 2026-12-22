package com.syncengine.websocket.listener;

import com.syncengine.chat.service.ChatRealtimeBroadcaster;
import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.presence.router.PresenceEventRouter;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.health.DistributedHealthStatus;
import com.syncengine.redis.health.RedisHealthTracker;
import com.syncengine.redis.publisher.RedisEventPublisher;
import com.syncengine.security.StompAuthChannelInterceptor;
import com.syncengine.security.UserPrincipal;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.config.WebSocketProperties;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.protocol.WsPayloads.ConnectionAckPayload;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.ConnectionRegistry;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.security.Principal;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;

/**
 * Manages WebSocket connection registration on STOMP connect, sends {@code CONNECTION_ACK}
 * once subscribed to {@code /user/queue/ws}, and tears down rooms/connections on disconnect.
 */
@Component
public class WebSocketLifecycleListener {

	private static final Logger log = LoggerFactory.getLogger(WebSocketLifecycleListener.class);
	private static final String USER_CONTROL_SUBSCRIBE_DESTINATION =
			"/user" + WebSocketMessageSender.USER_CONTROL_QUEUE;

	private final ConnectionRegistry connectionRegistry;
	private final RoomManager roomManager;
	private final WebSocketMessageSender messageSender;
	private final WebSocketProperties properties;
	private final DateTimeUtil dateTimeUtil;
	private final ObjectProvider<DocumentCollaborationManager> collaborationManagerProvider;

	public WebSocketLifecycleListener(
			ConnectionRegistry connectionRegistry,
			RoomManager roomManager,
			WebSocketMessageSender messageSender,
			WebSocketProperties properties,
			DateTimeUtil dateTimeUtil,
			ObjectProvider<DocumentCollaborationManager> collaborationManagerProvider) {
		this.connectionRegistry = connectionRegistry;
		this.roomManager = roomManager;
		this.messageSender = messageSender;
		this.properties = properties;
		this.dateTimeUtil = dateTimeUtil;
		this.collaborationManagerProvider = collaborationManagerProvider;
	}

	private ObjectProvider<PresenceEventRouter> presenceEventRouterProvider;
	private ObjectProvider<RedisEventPublisher> redisEventPublisherProvider;
	private ObjectProvider<RedisHealthTracker> redisHealthTrackerProvider;
	private ObjectProvider<ChatRealtimeBroadcaster> chatBroadcasterProvider;
	private TaskScheduler brokerTaskScheduler;

	@Autowired(required = false)
	public void setPresenceEventRouterProvider(ObjectProvider<PresenceEventRouter> provider) {
		this.presenceEventRouterProvider = provider;
	}

	@Autowired(required = false)
	public void setRedisEventPublisherProvider(ObjectProvider<RedisEventPublisher> provider) {
		this.redisEventPublisherProvider = provider;
	}

	@Autowired(required = false)
	public void setRedisHealthTrackerProvider(ObjectProvider<RedisHealthTracker> provider) {
		this.redisHealthTrackerProvider = provider;
	}

	@Autowired(required = false)
	public void setChatBroadcasterProvider(ObjectProvider<ChatRealtimeBroadcaster> provider) {
		this.chatBroadcasterProvider = provider;
	}

	@Autowired(required = false)
	public void setBrokerTaskScheduler(
			@Qualifier("webSocketBrokerTaskScheduler") TaskScheduler brokerTaskScheduler) {
		this.brokerTaskScheduler = brokerTaskScheduler;
	}

	@EventListener
	public void handleSessionConnected(SessionConnectedEvent event) {
		StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
		String connectionId = accessor.getSessionId();
		Principal user = accessor.getUser();
		if (connectionId == null || user == null) {
			return;
		}
		UserPrincipal principal = StompAuthChannelInterceptor.extractPrincipal(user);
		connectionRegistry.register(
				connectionId,
				principal.getId(),
				principal.getUsername(),
				principal.getDisplayUsername(),
				dateTimeUtil.nowUtc());
		log.info("WebSocket connection established connection={} user={}",
				connectionId, principal.getId());
	}

	@EventListener
	public void handleSessionSubscribe(SessionSubscribeEvent event) {
		StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
		String connectionId = accessor.getSessionId();
		String destination = accessor.getDestination();
		if (connectionId == null || !USER_CONTROL_SUBSCRIBE_DESTINATION.equals(destination)) {
			return;
		}
		Principal user = accessor.getUser();
		WebSocketConnectionMetadata registered = connectionRegistry.findByConnectionId(connectionId)
				.orElseGet(() -> {
					if (user == null) {
						return null;
					}
					UserPrincipal principal = StompAuthChannelInterceptor.extractPrincipal(user);
					return connectionRegistry.register(
							connectionId,
							principal.getId(),
							principal.getUsername(),
							principal.getDisplayUsername(),
							dateTimeUtil.nowUtc());
				});
		if (registered == null) {
			return;
		}

		Runnable deliverInitialAck = () -> connectionRegistry.findByConnectionId(connectionId)
				.ifPresent(connection -> {
					WsEnvelope ack = messageSender.createEnvelope(
							WsMessageType.CONNECTION_ACK,
							null,
							null,
							new ConnectionAckPayload(
									connection.getConnectionId(),
									connection.getUserId(),
									connection.getUsername(),
									properties.heartbeatIntervalMs(),
									properties.heartbeatTimeoutMs()));
					messageSender.sendToConnection(connection, ack);
					if (redisHealthTrackerProvider != null) {
						redisHealthTrackerProvider.ifAvailable(tracker -> {
							DistributedHealthStatus distStatus = tracker.getOverallStatus();
							String statusLabel = distStatus == DistributedHealthStatus.DEGRADED ? "DEGRADED" : "UP";
							String statusMsg = distStatus == DistributedHealthStatus.DEGRADED
									? "Multi-instance synchronization degraded; local editing active"
									: "Multi-instance synchronization active";
							WsEnvelope notice = messageSender.createEnvelope(
									WsMessageType.SERVER_MESSAGE,
									null,
									null,
									java.util.Map.of(
											"category", "DISTRIBUTED_STATUS",
											"status", statusLabel,
											"message", statusMsg));
							messageSender.sendToConnection(connection, notice);
						});
					}
				});

		// Yield briefly so SimpleBrokerMessageHandler commits the SUBSCRIBE frame into its registry first
		if (brokerTaskScheduler != null) {
			brokerTaskScheduler.schedule(deliverInitialAck, Instant.now().plusMillis(30));
		} else {
			deliverInitialAck.run();
		}
	}

	@EventListener
	public void handleSessionDisconnect(SessionDisconnectEvent event) {
		StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
		String connectionId = accessor.getSessionId();
		if (connectionId == null) {
			return;
		}
		connectionRegistry.remove(connectionId).ifPresent(removed -> {
			log.info("WebSocket connection closed connection={} user={} status={}",
					removed.getConnectionId(), removed.getUserId(), event.getCloseStatus());
			collaborationManagerProvider.ifAvailable(
					manager -> manager.removeConnectionFromAllDocuments(removed.getConnectionId()));
			if (presenceEventRouterProvider != null) {
				presenceEventRouterProvider.ifAvailable(
						router -> router.handleLeaveOrDisconnect(removed.getConnectionId(), null));
			}
			if (chatBroadcasterProvider != null) {
				chatBroadcasterProvider.ifAvailable(
						broadcaster -> broadcaster.clearTypingForConnection(removed.getConnectionId(), null));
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
		});
	}
}
