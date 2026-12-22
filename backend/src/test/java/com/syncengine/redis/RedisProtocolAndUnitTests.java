package com.syncengine.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.presence.router.PresenceEventRouter;
import com.syncengine.redis.channel.RedisChannelRegistry;
import com.syncengine.redis.config.RedisDistributedProperties;
import com.syncengine.redis.event.DistributedEventEnvelope;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.event.DistributedEventValidator;
import com.syncengine.redis.health.DistributedCommunicationHealthIndicator;
import com.syncengine.redis.health.DistributedHealthStatus;
import com.syncengine.redis.health.RedisHealthTracker;
import com.syncengine.redis.publisher.RedisEventPublisher;
import com.syncengine.redis.router.DistributedEventRouter;
import com.syncengine.redis.serializer.DistributedEventSerializer;
import com.syncengine.redis.service.InstanceIdentityService;
import com.syncengine.redis.subscriber.RedisEventSubscriber;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.service.WebSocketMessageSender;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

class RedisProtocolAndUnitTests {

	private RedisDistributedProperties props;
	private InstanceIdentityService identityService;
	private RedisChannelRegistry channelRegistry;
	private DistributedEventSerializer serializer;
	private DistributedEventValidator validator;
	private DateTimeUtil dateTimeUtil;
	private RedisHealthTracker healthTracker;
	private String roomId;

	@BeforeEach
	void setUp() {
		props = new RedisDistributedProperties(
				true, "unit-inst-1", "sync-engine:v1", "sync-engine:v1", 45, 15000, 4096, 2000);
		identityService = new InstanceIdentityService(props);
		channelRegistry = new RedisChannelRegistry(props);
		serializer = new DistributedEventSerializer(new ObjectMapper());
		validator = new DistributedEventValidator(props);
		dateTimeUtil = new DateTimeUtil(Clock.systemUTC());
		healthTracker = new RedisHealthTracker(props, identityService, dateTimeUtil);
		roomId = new ObjectId().toHexString();
	}

	@Test
	void generatesUniqueInstanceIdsAndConsistentChannels() {
		assertThat(identityService.getInstanceId()).isEqualTo("unit-inst-1");
		RedisDistributedProperties dynamicProps = new RedisDistributedProperties(
				true, "", "sync-engine:v1", "sync-engine:v1", 45, 15000, 4096, 2000);
		String gen1 = new InstanceIdentityService(dynamicProps).getInstanceId();
		String gen2 = new InstanceIdentityService(dynamicProps).getInstanceId();
		assertThat(gen1).isNotBlank().isNotEqualTo(gen2);

		assertThat(channelRegistry.crdtChannel()).isEqualTo("sync-engine:v1:crdt");
		assertThat(channelRegistry.presenceChannel()).isEqualTo("sync-engine:v1:presence");
		assertThat(channelRegistry.cursorChannel()).isEqualTo("sync-engine:v1:cursor");
		assertThat(channelRegistry.selectionChannel()).isEqualTo("sync-engine:v1:selection");
		assertThat(channelRegistry.roomChannel()).isEqualTo("sync-engine:v1:room");
	}

	@Test
	void validatesRejectsMalformedOversizedAndCredentialBearingEvents() {
		DistributedEventEnvelope valid = new DistributedEventEnvelope(
				"evt-1",
				DistributedEventType.CURSOR_UPDATE,
				1,
				"inst-2",
				roomId,
				roomId,
				"doc-1",
				"user-1",
				"conn-1",
				Instant.now(),
				Map.of("line", 1));
		String json = serializer.serialize(valid);
		validator.validate(serializer.deserialize(json.getBytes(StandardCharsets.UTF_8)), json.length());

		// Wrong protocol version
		DistributedEventEnvelope badVersion = new DistributedEventEnvelope(
				"evt-2", DistributedEventType.ROOM_JOINED, 99, "inst-2", roomId, roomId,
				null, "user-1", "conn-1", Instant.now(), Map.of());
		assertThatThrownBy(() -> validator.validate(badVersion, 128))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("protocol version");

		// Invalid roomId
		DistributedEventEnvelope badRoom = new DistributedEventEnvelope(
				"evt-3", DistributedEventType.ROOM_JOINED, 1, "inst-2", "not-hex", "not-hex",
				null, "user-1", "conn-1", Instant.now(), Map.of());
		assertThatThrownBy(() -> validator.validate(badRoom, 128))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("roomId");

		// Oversized payload rejected
		assertThatThrownBy(() -> validator.validate(valid, 10_000))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("exceeds max size");

		// Forbidden credential fields rejected
		DistributedEventEnvelope leakedSecret = new DistributedEventEnvelope(
				"evt-4", DistributedEventType.PRESENCE_JOIN, 1, "inst-2", roomId, roomId,
				null, "user-1", "conn-1", Instant.now(), Map.of("jwt", "eyJ..."));
		assertThatThrownBy(() -> validator.validate(leakedSecret, 128))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Forbidden sensitive field");

		assertThatThrownBy(() -> serializer.deserialize("{broken-json".getBytes(StandardCharsets.UTF_8)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@SuppressWarnings("unchecked")
	void ignoresSelfOriginatedAndDuplicateEventsAndRoutesRemoteEvents() {
		DocumentCollaborationManager collabMgr = mock(DocumentCollaborationManager.class);
		PresenceEventRouter presenceRouter = mock(PresenceEventRouter.class);
		WebSocketMessageSender sender = mock(WebSocketMessageSender.class);

		DistributedEventRouter router = new DistributedEventRouter(
				identityService,
				providerOf(collabMgr),
				providerOf(presenceRouter),
				providerOf(sender));

		// Self-originated -> ignored
		DistributedEventEnvelope selfEvent = new DistributedEventEnvelope(
				"evt-self", DistributedEventType.CRDT_OPERATION, 1, "unit-inst-1", roomId, roomId,
				"doc-1", "u1", "c1", Instant.now(), Map.of());
		assertThat(router.route(selfEvent)).isFalse();

		// Remote CRDT event -> routed once, duplicate eventId -> ignored
		DistributedEventEnvelope remoteCrdt = new DistributedEventEnvelope(
				"evt-remote-1", DistributedEventType.CRDT_OPERATION, 1, "inst-peer-2", roomId, roomId,
				"doc-1", "u2", "c2", Instant.now(), Map.of("operation", Map.of()));
		assertThat(router.route(remoteCrdt)).isTrue();
		assertThat(router.route(remoteCrdt)).isFalse();
		verify(collabMgr, times(1)).handleDistributedOperation(remoteCrdt);

		// Subscriber drops malformed frames safely without crashing
		RedisEventSubscriber subscriber = new RedisEventSubscriber(
				props, serializer, validator, router, healthTracker);
		subscriber.onMessage(new DefaultMessage("sync-engine:v1:crdt".getBytes(), "not-json".getBytes()), null);
	}

	@Test
	void handlesPublishFailuresWithoutCrashingAndReportsDegradedHealth() {
		StringRedisTemplate brokenTemplate = mock(StringRedisTemplate.class);
		doThrow(new RedisConnectionFailureException("Connection refused"))
				.when(brokenTemplate).convertAndSend(anyString(), anyString());

		RedisEventPublisher publisher = new RedisEventPublisher(
				providerOf(brokenTemplate), props, channelRegistry, serializer, validator,
				identityService, healthTracker, dateTimeUtil);

		healthTracker.markOperational(true);
		assertThat(healthTracker.getOverallStatus()).isEqualTo(DistributedHealthStatus.UP);

		boolean sent = publisher.publish(
				DistributedEventType.ROOM_JOINED, roomId, null, "u1", "c1", Map.of("ok", true));
		assertThat(sent).isFalse();
		assertThat(healthTracker.getOverallStatus()).isEqualTo(DistributedHealthStatus.DEGRADED);

		DistributedCommunicationHealthIndicator indicator = new DistributedCommunicationHealthIndicator(healthTracker);
		var health = indicator.health();
		assertThat(health.getStatus().getCode()).isEqualTo("DEGRADED");
		assertThat(health.getDetails()).containsEntry("instanceId", "unit-inst-1");
		assertThat(health.getDetails()).containsEntry("redisConnected", false);
	}

	private static <T> ObjectProvider<T> providerOf(T instance) {
		return new ObjectProvider<>() {
			@Override
			public T getObject() {
				return instance;
			}

			@Override
			public T getIfAvailable() {
				return instance;
			}

			@Override
			public T getIfUnique() {
				return instance;
			}
		};
	}
}
