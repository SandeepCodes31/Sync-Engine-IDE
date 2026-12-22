package com.syncengine.redis.publisher;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.redis.channel.RedisChannelRegistry;
import com.syncengine.redis.config.RedisDistributedProperties;
import com.syncengine.redis.event.DistributedEventEnvelope;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.event.DistributedEventValidator;
import com.syncengine.redis.health.DistributedHealthStatus;
import com.syncengine.redis.health.RedisDiagnosticClassifier;
import com.syncengine.redis.health.RedisHealthTracker;
import com.syncengine.redis.serializer.DistributedEventSerializer;
import com.syncengine.redis.service.InstanceIdentityService;
import com.syncengine.util.DateTimeUtil;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Validates and publishes {@link DistributedEventEnvelope} events onto versioned Redis
 * Pub/Sub channels without ever crashing local WebSocket threads during Redis outages.
 */
@Service
public class RedisEventPublisher {

	private static final Logger log = LoggerFactory.getLogger(RedisEventPublisher.class);

	private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
	private final RedisDistributedProperties properties;
	private final RedisChannelRegistry channelRegistry;
	private final DistributedEventSerializer serializer;
	private final DistributedEventValidator validator;
	private final InstanceIdentityService identityService;
	private final RedisHealthTracker healthTracker;
	private final DateTimeUtil dateTimeUtil;
	private final ExecutorService asyncPublishExecutor;
	private ObjectProvider<SyncPerformanceMetrics> metricsProvider;

	public RedisEventPublisher(
			ObjectProvider<StringRedisTemplate> redisTemplateProvider,
			RedisDistributedProperties properties,
			RedisChannelRegistry channelRegistry,
			DistributedEventSerializer serializer,
			DistributedEventValidator validator,
			InstanceIdentityService identityService,
			RedisHealthTracker healthTracker,
			DateTimeUtil dateTimeUtil) {
		this.redisTemplateProvider = redisTemplateProvider;
		this.properties = properties;
		this.channelRegistry = channelRegistry;
		this.serializer = serializer;
		this.validator = validator;
		this.identityService = identityService;
		this.healthTracker = healthTracker;
		this.dateTimeUtil = dateTimeUtil;
		AtomicInteger threadSeq = new AtomicInteger(1);
		this.asyncPublishExecutor = new ThreadPoolExecutor(
				1,
				2,
				30L,
				TimeUnit.SECONDS,
				new ArrayBlockingQueue<>(1024),
				r -> {
					Thread t = new Thread(r, "redis-pub-async-" + threadSeq.getAndIncrement());
					t.setDaemon(true);
					return t;
				},
				new ThreadPoolExecutor.DiscardOldestPolicy());
	}

	@Autowired(required = false)
	public void setMetricsProvider(ObjectProvider<SyncPerformanceMetrics> provider) {
		this.metricsProvider = provider;
	}

	@PreDestroy
	public void shutdown() {
		asyncPublishExecutor.shutdown();
	}

	public void publishAsync(
			DistributedEventType eventType,
			String roomId,
			String documentId,
			String userId,
			String connectionId,
			Map<String, Object> payload) {
		if (!properties.enabled() || healthTracker.getOverallStatus() != DistributedHealthStatus.UP) {
			return;
		}
		DistributedEventEnvelope envelope = new DistributedEventEnvelope(
				"evt-" + UUID.randomUUID(),
				eventType,
				DistributedEventEnvelope.CURRENT_PROTOCOL_VERSION,
				identityService.getInstanceId(),
				roomId,
				roomId,
				documentId,
				userId,
				connectionId,
				dateTimeUtil.nowUtc(),
				payload);
		asyncPublishExecutor.execute(() -> publishEnvelope(envelope));
	}

	public boolean publish(
			DistributedEventType eventType,
			String roomId,
			String documentId,
			String userId,
			String connectionId,
			Map<String, Object> payload) {
		if (!properties.enabled()) {
			return false;
		}
		DistributedEventEnvelope envelope = new DistributedEventEnvelope(
				"evt-" + UUID.randomUUID(),
				eventType,
				DistributedEventEnvelope.CURRENT_PROTOCOL_VERSION,
				identityService.getInstanceId(),
				roomId,
				roomId,
				documentId,
				userId,
				connectionId,
				dateTimeUtil.nowUtc(),
				payload);
		return publishEnvelope(envelope);
	}

	public boolean publishEnvelope(DistributedEventEnvelope envelope) {
		if (!properties.enabled() || envelope == null) {
			return false;
		}
		// Fast-circuit when Redis is DEGRADED/DISABLED so WebSocket & presence calls never stall on TCP timeouts;
		// RedisRecoveryCoordinator restores UP state asynchronously.
		if (healthTracker.getOverallStatus() != DistributedHealthStatus.UP) {
			return false;
		}
		StringRedisTemplate template = redisTemplateProvider.getIfAvailable();
		if (template == null) {
			healthTracker.markPublishFailure("StringRedisTemplate bean unavailable");
			return false;
		}

		long startedNanos = System.nanoTime();
		try {
			String json = serializer.serialize(envelope);
			byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
			validator.validate(envelope, bytes.length);

			String channel = channelRegistry.channelForEventType(envelope.eventType());
			template.convertAndSend(channel, json);
			healthTracker.markPublishSuccess();
			SyncPerformanceMetrics metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
			if (metrics != null) {
				metrics.recordRedisPublishNanos(System.nanoTime() - startedNanos);
			}
			return true;
		} catch (IllegalArgumentException ex) {
			log.warn("Rejected invalid outgoing distributed event type={}: {}",
					envelope.eventType(), ex.getMessage());
			return false;
		} catch (Exception ex) {
			String diagnosed = RedisDiagnosticClassifier.format(ex);
			var transition = healthTracker.markPublishFailure(diagnosed);
			if (transition != RedisHealthTracker.StateTransition.UNCHANGED) {
				log.warn("Redis publish failure entered DEGRADED mode (eventType={}): {}",
						envelope.eventType(), diagnosed);
			}
			return false;
		}
	}
}
