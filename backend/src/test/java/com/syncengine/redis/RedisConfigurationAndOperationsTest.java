package com.syncengine.redis;

import static org.assertj.core.api.Assertions.assertThat;

import com.syncengine.crdt.model.ElementId;
import com.syncengine.presence.model.AnchorBias;
import com.syncengine.presence.model.CrdtAnchor;
import com.syncengine.presence.model.PresenceConnectionRecord;
import com.syncengine.presence.model.RemoteCursorState;
import com.syncengine.presence.model.RemoteSelectionState;
import com.syncengine.redis.channel.RedisChannelRegistry;
import com.syncengine.redis.config.RedisDistributedProperties;
import com.syncengine.redis.health.RedisDiagnosticClassifier;
import com.syncengine.redis.health.RedisDiagnosticClassifier.Category;
import com.syncengine.redis.health.RedisHealthTracker;
import com.syncengine.redis.presence.DistributedPresenceStore;
import com.syncengine.redis.service.InstanceIdentityService;
import com.syncengine.util.DateTimeUtil;
import java.net.ConnectException;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import javax.net.ssl.SSLException;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import redis.embedded.RedisServer;
import tools.jackson.databind.ObjectMapper;

/**
 * Verifies Spring Boot Redis/Lettuce property binding across profiles, sanitized root-cause
 * diagnostics, and end-to-end Redis presence/cursor/selection/cleanup operations.
 */
class RedisConfigurationAndOperationsTest {

	@EnableConfigurationProperties(RedisDistributedProperties.class)
	static class TestConfig {
	}

	@Test
	void bindsHostPortUsernamePasswordAndNonTlsSslSettingToLettuceConnectionFactory() {
		ApplicationContextRunner runner = new ApplicationContextRunner()
				.withInitializer(new ConfigDataApplicationContextInitializer())
				.withUserConfiguration(TestConfig.class, DataRedisAutoConfiguration.class)
				.withPropertyValues(
						"MONGODB_URI=mongodb://localhost:27017",
						"JWT_SECRET=unit-test-secret-0123456789abcdef0123456789abcdef",
						"REDIS_ENABLED=true",
						"REDIS_HOST=friction-step-joyous-89285.db.redis.io",
						"REDIS_PORT=15939",
						"REDIS_USERNAME=default",
						"REDIS_PASSWORD=unit-test-secret",
						"REDIS_SSL_ENABLED=false",
						"app.redis.enabled=true",
						"app.redis.channel-prefix=sync-engine:v1",
						"app.redis.key-prefix=sync-engine:v1",
						"app.redis.presence-ttl-seconds=45",
						"app.redis.heartbeat-refresh-ms=15000",
						"app.redis.max-event-bytes=131072",
						"app.redis.publish-timeout-ms=2000");

		runner.run(context -> {
			assertThat(context).hasSingleBean(RedisConnectionFactory.class);
			RedisConnectionFactory factory = context.getBean(RedisConnectionFactory.class);
			assertThat(factory).isInstanceOf(LettuceConnectionFactory.class);

			LettuceConnectionFactory lettuce = (LettuceConnectionFactory) factory;
			assertThat(lettuce.getHostName()).isEqualTo("friction-step-joyous-89285.db.redis.io");
			assertThat(lettuce.getPort()).isEqualTo(15939);
			assertThat(lettuce.isUseSsl()).isFalse();
			assertThat(lettuce.getStandaloneConfiguration().getUsername()).isEqualTo("default");
			assertThat(lettuce.getStandaloneConfiguration().getPassword().isPresent()).isTrue();
			assertThat(new String(lettuce.getStandaloneConfiguration().getPassword().get()))
					.isEqualTo("unit-test-secret");
		});
	}

	@Test
	void prodProfileDefaultsRedisSslDisabledToMatchNonTlsEndpointUnlessExplicitlyOverridden() {
		ApplicationContextRunner prodRunner = new ApplicationContextRunner()
				.withInitializer(new ConfigDataApplicationContextInitializer())
				.withUserConfiguration(DataRedisAutoConfiguration.class)
				.withPropertyValues(
						"spring.profiles.active=prod",
						"MONGODB_URI=mongodb://localhost:27017",
						"JWT_SECRET=unit-test-secret-0123456789abcdef0123456789abcdef",
						"FRONTEND_ORIGIN=https://sync.example.com",
						"REDIS_HOST=friction-step-joyous-89285.db.redis.io",
						"REDIS_PORT=15939",
						"REDIS_USERNAME=default",
						"REDIS_PASSWORD=prod-test-secret");

		prodRunner.run(context -> {
			LettuceConnectionFactory lettuce = context.getBean(LettuceConnectionFactory.class);
			assertThat(lettuce.getHostName()).isEqualTo("friction-step-joyous-89285.db.redis.io");
			assertThat(lettuce.getPort()).isEqualTo(15939);
			assertThat(lettuce.isUseSsl()).isFalse();
			assertThat(lettuce.getStandaloneConfiguration().getUsername()).isEqualTo("default");
			assertThat(lettuce.getStandaloneConfiguration().getPassword().isPresent()).isTrue();
		});
	}

	@Test
	void classifiesAndSanitizesAuthTlsTimeoutAndConnectionDiagnosticsWithoutLeakingSecrets() {
		var authEx = new RedisConnectionFailureException(
				"Unable to connect to Redis",
				new RuntimeException("WRONGPASS invalid username-password pair; AUTH mySuperSecret123 redis://default:mySuperSecret123@redis.io:15939"));
		var authDiag = RedisDiagnosticClassifier.diagnose(authEx);
		assertThat(authDiag.category()).isEqualTo(Category.AUTH_ERROR);
		assertThat(authDiag.formattedMessage())
				.contains("AUTH ***")
				.contains("redis://***@")
				.doesNotContain("mySuperSecret123");

		var tlsEx = new RedisConnectionFailureException(
				"Unable to connect to Redis",
				new SSLException("SSL_connect failed: wrong version number"));
		var tlsDiag = RedisDiagnosticClassifier.diagnose(tlsEx);
		assertThat(tlsDiag.category()).isEqualTo(Category.TLS_ERROR);
		assertThat(tlsDiag.formattedMessage()).contains("REDIS_SSL_ENABLED");

		var timeoutEx = new RedisConnectionFailureException(
				"Unable to connect to Redis",
				new SocketTimeoutException("Connect timed out"));
		assertThat(RedisDiagnosticClassifier.diagnose(timeoutEx).category()).isEqualTo(Category.TIMEOUT_ERROR);

		var connEx = new RedisConnectionFailureException(
				"Unable to connect to Redis",
				new ConnectException("Connection refused"));
		assertThat(RedisDiagnosticClassifier.diagnose(connEx).category()).isEqualTo(Category.CONNECTION_FAILURE);

		String sanitized = RedisDiagnosticClassifier.sanitize("Failed with password=Secret99 and AUTH TopSecret");
		assertThat(sanitized).doesNotContain("Secret99").doesNotContain("TopSecret");
	}

	@Test
	void verifiesPingSetGetPresenceCursorSelectionAndDisconnectCleanupOperations() throws Exception {
		int redisPort;
		try (ServerSocket socket = new ServerSocket(0)) {
			redisPort = socket.getLocalPort();
		}

		RedisServer redisServer = new RedisServer(redisPort);
		redisServer.start();
		LettuceConnectionFactory factory = new LettuceConnectionFactory("localhost", redisPort);
		factory.afterPropertiesSet();
		factory.start();
		try {
			StringRedisTemplate template = new StringRedisTemplate(factory);
			template.afterPropertiesSet();

			// 1. PING + temporary SET/GET/DEL
			String pong = template.execute((RedisCallback<String>) conn -> conn.ping());
			assertThat(pong).isEqualToIgnoringCase("PONG");
			String tempKey = "sync-engine:verify:" + System.nanoTime();
			template.opsForValue().set(tempKey, "ok");
			assertThat(template.opsForValue().get(tempKey)).isEqualTo("ok");
			assertThat(template.delete(tempKey)).isTrue();

			// 2. DistributedPresenceStore collaborator registration, retrieval, cursors, selections, cleanup
			RedisDistributedProperties props = new RedisDistributedProperties(
					true, "verify-inst-1", "sync-engine:verify", "sync-engine:verify",
					45, 15000, 131072, 2000);
			InstanceIdentityService identity = new InstanceIdentityService(props);
			RedisChannelRegistry channels = new RedisChannelRegistry(props);
			DateTimeUtil dt = new DateTimeUtil(Clock.systemUTC());
			RedisHealthTracker tracker = new RedisHealthTracker(props, identity, dt);
			DistributedPresenceStore store = new DistributedPresenceStore(
					providerOf(template), props, channels, identity, tracker, new ObjectMapper(), dt);

			String roomId = new ObjectId().toHexString();
			String docId = new ObjectId().toHexString();
			PresenceConnectionRecord record = new PresenceConnectionRecord(
					"conn-verify-1", "user-verify-1", "verifier", roomId, "#3B82F6", Instant.now());
			record.setActiveDocumentId(docId);

			store.syncConnection(record, null);
			assertThat(store.findLiveRoomRecords(roomId)).hasSize(1);
			assertThat(store.findLiveDocumentRecords(roomId, docId)).hasSize(1);

			CrdtAnchor anchor1 = new CrdtAnchor(new ElementId(1, "user-verify-1"), null, AnchorBias.AFTER_LEFT);
			CrdtAnchor anchor2 = new CrdtAnchor(new ElementId(2, "user-verify-1"), null, AnchorBias.AFTER_LEFT);

			RemoteCursorState cursor = new RemoteCursorState(
					"conn-verify-1", "user-verify-1", "verifier", "#3B82F6",
					roomId, docId, anchor1, 4, 12, Instant.now());
			store.saveCursor(cursor);
			assertThat(store.findLiveDocumentCursors(roomId, docId, null)).hasSize(1);

			RemoteSelectionState selection = new RemoteSelectionState(
					"conn-verify-1", "user-verify-1", "verifier", "#3B82F6",
					roomId, docId, anchor1, anchor2, false, Instant.now());
			store.saveSelection(selection);
			assertThat(store.findLiveDocumentSelections(roomId, docId, null)).hasSize(1);

			// Disconnect cleanup removes connection, viewer, cursor, and selection state
			store.removeOwnedConnection("conn-verify-1", roomId, docId);
			assertThat(store.findLiveRoomRecords(roomId)).isEmpty();
			assertThat(store.findLiveDocumentRecords(roomId, docId)).isEmpty();
			assertThat(store.findLiveDocumentCursors(roomId, docId, null)).isEmpty();
			assertThat(store.findLiveDocumentSelections(roomId, docId, null)).isEmpty();
		} finally {
			factory.destroy();
			redisServer.stop();
		}
	}

	@Test
	void distributedPresenceStoreFastCircuitsWhenRedisCircuitIsOpen() throws Exception {
		int unusedPort;
		try (ServerSocket socket = new ServerSocket(0)) {
			unusedPort = socket.getLocalPort();
		}

		RedisDistributedProperties props = new RedisDistributedProperties(
				true, "verify-inst-1", "sync-engine:v1", "sync-engine:v1",
				45, 15000, 131072, 2000);
		InstanceIdentityService identity = new InstanceIdentityService(props);
		RedisChannelRegistry channels = new RedisChannelRegistry(props);
		DateTimeUtil dt = new DateTimeUtil(Clock.systemUTC());
		RedisHealthTracker tracker = new RedisHealthTracker(props, identity, dt);

		LettuceConnectionFactory unreachableFactory = new LettuceConnectionFactory("127.0.0.1", unusedPort);
		unreachableFactory.afterPropertiesSet();
		try {
			StringRedisTemplate template = new StringRedisTemplate(unreachableFactory);
			template.afterPropertiesSet();
			DistributedPresenceStore store = new DistributedPresenceStore(
					providerOf(template), props, channels, identity, tracker, new ObjectMapper(), dt);

			assertThat(store.isActive()).isTrue();
			tracker.markPublishFailure("Connection refused");
			assertThat(tracker.isCircuitOpen()).isTrue();
			assertThat(store.isActive()).isFalse();

			long startNs = System.nanoTime();
			String roomId = new ObjectId().toHexString();
			String docId = new ObjectId().toHexString();
			store.syncConnection(
					new PresenceConnectionRecord("conn-fast", "user-fast", "fast", roomId, "#3B82F6", Instant.now()),
					null);
			assertThat(store.findLiveRoomRecords(roomId)).isEmpty();
			assertThat(store.findLiveDocumentRecords(roomId, docId)).isEmpty();
			assertThat(store.findLiveDocumentCursors(roomId, docId, null)).isEmpty();
			assertThat(store.findLiveDocumentSelections(roomId, docId, null)).isEmpty();
			long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
			assertThat(elapsedMs).isLessThan(100L);

			tracker.markOperational(true);
			assertThat(tracker.isCircuitOpen()).isFalse();
			assertThat(store.isActive()).isTrue();
		} finally {
			unreachableFactory.destroy();
		}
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
