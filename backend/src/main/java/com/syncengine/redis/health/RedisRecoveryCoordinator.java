package com.syncengine.redis.health;

import com.syncengine.presence.manager.PresenceManager;
import com.syncengine.presence.model.PresenceConnectionRecord;
import com.syncengine.presence.router.PresenceEventRouter;
import com.syncengine.presence.service.CursorService;
import com.syncengine.presence.service.SelectionService;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.health.RedisHealthTracker.StateTransition;
import com.syncengine.redis.presence.DistributedPresenceStore;
import com.syncengine.redis.publisher.RedisEventPublisher;
import com.syncengine.redis.service.InstanceIdentityService;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.ConnectionRegistry;
import com.syncengine.websocket.session.ConnectionStatus;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Monitors Redis availability, renews ephemeral instance/connection presence leases,
 * handles non-fatal startup outages, restores Pub/Sub subscriptions upon Redis restart,
 * reconciles cross-instance presence, and broadcasts distributed status notices to clients.
 */
@Component
@ConditionalOnProperty(prefix = "app.redis", name = "enabled", havingValue = "true")
public class RedisRecoveryCoordinator {

	private static final Logger log = LoggerFactory.getLogger(RedisRecoveryCoordinator.class);

	private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
	private final ObjectProvider<RedisConnectionFactory> connectionFactoryProvider;
	private final ObjectProvider<RedisMessageListenerContainer> listenerContainerProvider;
	private final DistributedPresenceStore distributedStore;
	private final PresenceManager presenceManager;
	private final PresenceEventRouter presenceEventRouter;
	private final CursorService cursorService;
	private final SelectionService selectionService;
	private final RedisEventPublisher eventPublisher;
	private final RedisHealthTracker healthTracker;
	private final InstanceIdentityService identityService;
	private final ConnectionRegistry connectionRegistry;
	private final WebSocketMessageSender messageSender;
	private final Environment environment;
	private volatile boolean degradedNoticeDelivered = false;

	public RedisRecoveryCoordinator(
			ObjectProvider<StringRedisTemplate> redisTemplateProvider,
			ObjectProvider<RedisConnectionFactory> connectionFactoryProvider,
			@Qualifier("syncEngineRedisListenerContainer") ObjectProvider<RedisMessageListenerContainer> listenerContainerProvider,
			DistributedPresenceStore distributedStore,
			PresenceManager presenceManager,
			PresenceEventRouter presenceEventRouter,
			CursorService cursorService,
			SelectionService selectionService,
			RedisEventPublisher eventPublisher,
			RedisHealthTracker healthTracker,
			InstanceIdentityService identityService,
			ConnectionRegistry connectionRegistry,
			WebSocketMessageSender messageSender,
			Environment environment) {
		this.redisTemplateProvider = redisTemplateProvider;
		this.connectionFactoryProvider = connectionFactoryProvider;
		this.listenerContainerProvider = listenerContainerProvider;
		this.distributedStore = distributedStore;
		this.presenceManager = presenceManager;
		this.presenceEventRouter = presenceEventRouter;
		this.cursorService = cursorService;
		this.selectionService = selectionService;
		this.eventPublisher = eventPublisher;
		this.healthTracker = healthTracker;
		this.identityService = identityService;
		this.connectionRegistry = connectionRegistry;
		this.messageSender = messageSender;
		this.environment = environment;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void onApplicationReady() {
		logResolvedConfiguration();
		checkHealthAndReconcile();
	}

	@Scheduled(fixedDelayString = "${app.redis.heartbeat-refresh-ms:15000}")
	public synchronized void checkHealthAndReconcile() {
		StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
		RedisMessageListenerContainer container = listenerContainerProvider.getIfAvailable();
		if (redis == null || container == null) {
			healthTracker.markDegraded("Redis components not initialized", false);
			return;
		}

		try {
			String pong = redis.execute(
					(org.springframework.data.redis.core.RedisCallback<String>) conn -> conn.ping());
			if (!"PONG".equalsIgnoreCase(pong)) {
				throw new IllegalStateException("Unexpected Redis PING reply: " + pong);
			}

			if (!container.isRunning()) {
				container.start();
			}

			List<PresenceConnectionRecord> localRecords = presenceManager.getLocalConnectionRecordsSnapshot();
			distributedStore.renewInstanceAndLocalConnections(localRecords);

			StateTransition transition = healthTracker.markOperational(container.isRunning());
			if (transition == StateTransition.RECOVERED_TO_UP) {
				degradedNoticeDelivered = false;
				log.info("Redis distributed communication operational (instance={}, target={})",
						identityService.getInstanceId(), describeResolvedEndpoint());
				resyncLocalCursorsAndSelections(localRecords);
				presenceEventRouter.reconcileAllLocalRooms();
				eventPublisher.publish(
						DistributedEventType.INSTANCE_HEARTBEAT_SYNC,
						null,
						null,
						null,
						null,
						Map.of("instanceId", identityService.getInstanceId(), "reason", "RECOVERED"));
				notifyLocalClientsDistributedStatus("UP", "Multi-instance synchronization restored");
			} else {
				presenceEventRouter.reconcileChangedRooms();
			}
		} catch (Exception ex) {
			if (container.isRunning()) {
				try {
					container.stop();
				} catch (Exception ignored) {
					// Ignore stop error while transport already unreachable
				}
			}
			RedisDiagnosticClassifier.Diagnosis diagnosis = RedisDiagnosticClassifier.diagnose(ex);
			StateTransition transition = healthTracker.markDegraded(diagnosis.formattedMessage(), false);
			if (transition == StateTransition.ENTERED_DEGRADED || !degradedNoticeDelivered) {
				degradedNoticeDelivered = true;
				if (diagnosis.category() == RedisDiagnosticClassifier.Category.AUTH_ERROR
						|| diagnosis.category() == RedisDiagnosticClassifier.Category.TLS_ERROR) {
					log.error("Redis connectivity failed (instance={}, target={}): {}",
							identityService.getInstanceId(), describeResolvedEndpoint(), diagnosis.formattedMessage());
				} else {
					log.warn("Redis unavailable (instance={}, target={}); running in local-only degraded mode: {}",
							identityService.getInstanceId(), describeResolvedEndpoint(), diagnosis.formattedMessage());
				}
				notifyLocalClientsDistributedStatus(
						"DEGRADED",
						"Multi-instance synchronization degraded; local editing active");
			}
		}
	}

	private void logResolvedConfiguration() {
		log.info("Initialized Redis coordination (instance={}, {})",
				identityService.getInstanceId(), describeResolvedEndpoint());
	}

	private String describeResolvedEndpoint() {
		RedisConnectionFactory factory = connectionFactoryProvider.getIfAvailable();
		String host = environment.getProperty("spring.data.redis.host", "unset");
		String port = environment.getProperty("spring.data.redis.port", "unset");
		String username = environment.getProperty("spring.data.redis.username", "");
		String password = environment.getProperty("spring.data.redis.password", "");
		boolean sslEnabled = Boolean.parseBoolean(environment.getProperty("spring.data.redis.ssl.enabled", "false"));
		String clientType = factory != null ? factory.getClass().getSimpleName() : "unavailable";
		if (factory instanceof LettuceConnectionFactory lettuce) {
			clientType = "Lettuce";
			host = lettuce.getHostName();
			port = String.valueOf(lettuce.getPort());
			sslEnabled = lettuce.isUseSsl();
		}
		String userDisplay = (username == null || username.isBlank()) ? "<unset>" : username;
		boolean passwordSet = password != null && !password.isBlank();
		return String.format(
				"client=%s, host=%s, port=%s, username=%s, passwordConfigured=%s, sslEnabled=%s",
				clientType, host, port, userDisplay, passwordSet, sslEnabled);
	}

	@PreDestroy
	public void shutdown() {
		try {
			distributedStore.unregisterInstanceOnShutdown(presenceManager.getLocalConnectionRecordsSnapshot());
		} finally {
			RedisMessageListenerContainer container = listenerContainerProvider.getIfAvailable();
			if (container != null && container.isRunning()) {
				try {
					container.stop();
				} catch (Exception ignored) {
					// Ignore shutdown exception
				}
			}
		}
	}

	private void resyncLocalCursorsAndSelections(List<PresenceConnectionRecord> localRecords) {
		for (PresenceConnectionRecord rec : localRecords) {
			if (rec.getActiveDocumentId() == null) {
				continue;
			}
			String roomId = rec.getWorkspaceId();
			String docId = rec.getActiveDocumentId();
			cursorService.getActiveCursors(roomId, docId, null).stream()
					.filter(c -> c.connectionId().equals(rec.getConnectionId()))
					.findFirst()
					.ifPresent(distributedStore::saveCursor);
			selectionService.getActiveSelections(roomId, docId, null).stream()
					.filter(s -> s.connectionId().equals(rec.getConnectionId()))
					.findFirst()
					.ifPresent(distributedStore::saveSelection);
		}
	}

	private void notifyLocalClientsDistributedStatus(String status, String message) {
		WsEnvelope notice = messageSender.createEnvelope(
				WsMessageType.SERVER_MESSAGE,
				null,
				"dist-" + UUID.randomUUID(),
				Map.of(
						"category", "DISTRIBUTED_STATUS",
						"status", status,
						"message", message));
		for (WebSocketConnectionMetadata meta : connectionRegistry.findAllActive()) {
			if (meta.getStatus() == ConnectionStatus.CONNECTED) {
				messageSender.sendToConnection(meta, notice);
			}
		}
	}
}
