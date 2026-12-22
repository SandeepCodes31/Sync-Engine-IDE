package com.syncengine.redis;

import static org.assertj.core.api.Assertions.assertThat;

import com.syncengine.SyncEngineApplication;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.serializer.DocumentSerializer;
import com.syncengine.crdt.service.CrdtDocumentSession;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.redis.health.DistributedHealthStatus;
import com.syncengine.redis.health.RedisHealthTracker;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import java.lang.reflect.Type;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import tools.jackson.databind.ObjectMapper;

/**
 * Isolated live Redis Cloud connectivity & two-instance Pub/Sub verification suite.
 * Runs automatically whenever {@code REDIS_PASSWORD} is supplied in the environment.
 */
@EnabledIfEnvironmentVariable(named = "REDIS_PASSWORD", matches = ".+")
class RedisCloudLiveConnectivityTest {

	@Test
	void verifyLettuceBasicConnectivityAndCleanup() {
		String host = envOrDefault("REDIS_HOST", "friction-step-joyous-89285.db.redis.io");
		int port = Integer.parseInt(envOrDefault("REDIS_PORT", "15939"));
		String username = envOrDefault("REDIS_USERNAME", "default");
		String password = System.getenv("REDIS_PASSWORD");
		boolean ssl = Boolean.parseBoolean(envOrDefault("REDIS_SSL_ENABLED", "false"));

		RedisURI uri = RedisURI.Builder
				.redis(host, port)
				.withAuthentication(username, password)
				.withSsl(ssl)
				.withTimeout(Duration.ofSeconds(5))
				.build();

		String testKey = "sync-engine:test:" + UUID.randomUUID();
		RedisClient client = RedisClient.create(uri);
		try (StatefulRedisConnection<String, String> connection = client.connect()) {
			RedisCommands<String, String> commands = connection.sync();
			assertThat(commands.ping()).isEqualToIgnoringCase("PONG");
			assertThat(commands.set(testKey, "connected")).isEqualTo("OK");
			assertThat(commands.get(testKey)).isEqualTo("connected");
			assertThat(commands.del(testKey)).isEqualTo(1L);
		} finally {
			client.shutdown();
		}
	}

	@Test
	void verifyTwoBackendInstancesAgainstLiveRedisCloud() throws Exception {
		String host = envOrDefault("REDIS_HOST", "friction-step-joyous-89285.db.redis.io");
		String port = envOrDefault("REDIS_PORT", "15939");
		String username = envOrDefault("REDIS_USERNAME", "default");
		String password = System.getenv("REDIS_PASSWORD");
		String ssl = envOrDefault("REDIS_SSL_ENABLED", "false");
		String isolatedPrefix = "sync-engine-cloud-test-" + UUID.randomUUID().toString().substring(0, 6);

		WebSocketStompClient stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());

		ConfigurableApplicationContext instA = null;
		ConfigurableApplicationContext instB = null;
		try {
			instA = startCloudInstance("cloud-inst-a", host, port, username, password, ssl, isolatedPrefix);
			instB = startCloudInstance("cloud-inst-b", host, port, username, password, ssl, isolatedPrefix);

			assertThat(instA.getBean(RedisHealthTracker.class).getOverallStatus())
					.isEqualTo(DistributedHealthStatus.UP);
			assertThat(instB.getBean(RedisHealthTracker.class).getOverallStatus())
					.isEqualTo(DistributedHealthStatus.UP);

			UserRepository userRepo = instA.getBean(UserRepository.class);
			WorkspaceRepository wsRepo = instA.getBean(WorkspaceRepository.class);
			WorkspaceFileRepository fileRepo = instA.getBean(WorkspaceFileRepository.class);
			fileRepo.deleteAll();
			wsRepo.deleteAll();
			userRepo.deleteAll();

			Instant now = Instant.now();
			User userA = userRepo.save(new User("cloud_a", "cloud_a@example.com", "hash", now, now, true));
			User userB = userRepo.save(new User("cloud_b", "cloud_b@example.com", "hash", now, now, true));
			Workspace ws = wsRepo.save(new Workspace(
					"Cloud Multi-Instance", "Live Redis Cloud", userA.getId(),
					List.of(
							new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now),
							new WorkspaceMember(userB.getId(), userB.getUsername(), userB.getEmail(), WorkspaceRole.MEMBER, now)),
					now, now));
			WorkspaceFile file = fileRepo.save(new WorkspaceFile(
					ws.getId(), "Cloud.java", "/Cloud.java", null, WorkspaceFileType.FILE, "java",
					"BASE", 1L, userA.getId(), userA.getId(), now, now));

			ClientHarness clientA = connectAndJoin(stompClient, instA, userA, ws.getId(), file.getId());
			ClientHarness clientB = connectAndJoin(stompClient, instB, userB, ws.getId(), file.getId());

			WsEnvelope snapB = awaitType(clientB.inbox, WsMessageType.PRESENCE_SNAPSHOT);
			assertThat((List<?>) snapB.payload().get("collaborators")).hasSize(2);

			CrdtDocumentSession repA = syncDoc(instA, clientA, ws.getId(), file.getId());
			CrdtDocumentSession repB = syncDoc(instB, clientB, ws.getId(), file.getId());

			List<CrdtOperation> opsA = repA.insert(0, "A:");
			List<CrdtOperation> opsB = repB.insert(repB.getVisibleLength(), ":B");
			sendOps(clientA, ws.getId(), file.getId(), opsA);
			sendOps(clientB, ws.getId(), file.getId(), opsB);

			drainOps(instA, clientA, repA, opsA.size(), opsB.size());
			drainOps(instB, clientB, repB, opsB.size(), opsA.size());
			assertThat(repA.getVisibleText()).isEqualTo(repB.getVisibleText()).isEqualTo("A:BASE:B");

			clientA.session.disconnect();
			clientB.session.disconnect();
		} finally {
			stompClient.stop();
			if (instB != null && instB.isActive()) instB.close();
			if (instA != null && instA.isActive()) instA.close();
		}
	}

	private static ConfigurableApplicationContext startCloudInstance(
			String instanceId,
			String host,
			String port,
			String username,
			String password,
			String ssl,
			String prefix) throws Exception {
		int httpPort = findFreePort();
		return new SpringApplicationBuilder(SyncEngineApplication.class)
				.profiles("test")
				.run(
						"--server.port=" + httpPort,
						"--spring.jmx.enabled=false",
						"--app.redis.enabled=true",
						"--app.redis.instance-id=" + instanceId,
						"--app.redis.channel-prefix=" + prefix,
						"--app.redis.key-prefix=" + prefix,
						"--spring.data.redis.host=" + host,
						"--spring.data.redis.port=" + port,
						"--spring.data.redis.username=" + username,
						"--spring.data.redis.password=" + password,
						"--spring.data.redis.ssl.enabled=" + ssl);
	}

	private static ClientHarness connectAndJoin(
			WebSocketStompClient stompClient,
			ConfigurableApplicationContext ctx,
			User user,
			String roomId,
			String docId) throws Exception {
		int port = ctx.getEnvironment().getProperty("local.server.port", Integer.class);
		String jwt = ctx.getBean(JwtService.class).generateAccessToken(user);
		ObjectMapper mapper = ctx.getBean(ObjectMapper.class);
		BlockingQueue<WsEnvelope> inbox = new LinkedBlockingQueue<>();

		StompHeaders headers = new StompHeaders();
		headers.add("Authorization", "Bearer " + jwt);
		StompSession session = stompClient
				.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), headers, new StompSessionHandlerAdapter() {})
				.get(6, TimeUnit.SECONDS);

		session.subscribe("/user/queue/ws", new StompFrameHandler() {
			@Override
			public Type getPayloadType(StompHeaders h) {
				return WsEnvelope.class;
			}

			@Override
			public void handleFrame(StompHeaders h, Object payload) {
				if (payload instanceof WsEnvelope env) inbox.offer(env);
				else if (payload != null) inbox.offer(mapper.convertValue(payload, WsEnvelope.class));
			}
		});

		session.send("/app/ws", WsEnvelope.of("c-" + UUID.randomUUID(), WsMessageType.CONNECTED, null, null, Instant.now(), Map.of()));
		String connId = String.valueOf(awaitType(inbox, WsMessageType.CONNECTION_ACK).payload().get("connectionId"));

		session.send("/app/ws", WsEnvelope.of("j-" + UUID.randomUUID(), WsMessageType.JOIN_ROOM, roomId, null, Instant.now(), Map.of("roomId", roomId)));
		awaitType(inbox, WsMessageType.ROOM_JOINED);

		session.send("/app/ws", WsEnvelope.of("pj-" + UUID.randomUUID(), WsMessageType.PRESENCE_JOIN, roomId, null, Instant.now(),
				Map.of("roomId", roomId, "activeDocumentId", docId)));
		return new ClientHarness(session, inbox, connId);
	}

	private static CrdtDocumentSession syncDoc(
			ConfigurableApplicationContext ctx,
			ClientHarness client,
			String roomId,
			String fileId) throws Exception {
		DocumentSerializer serializer = ctx.getBean(DocumentSerializer.class);
		client.session.send("/app/ws", WsEnvelope.of("sync-" + client.connectionId, WsMessageType.DOCUMENT_SYNC_REQUEST,
				roomId, null, Instant.now(), Map.of("documentId", fileId, "replicaId", client.connectionId, "versionVector", Map.of())));
		WsEnvelope resp = awaitType(client.inbox, WsMessageType.DOCUMENT_SYNC_RESPONSE);
		CrdtDocumentSession imported = serializer.importJson(String.valueOf(resp.payload().get("snapshotJson")));
		CrdtDocumentSession local = CrdtDocumentSession.create(fileId, client.connectionId);
		List<CrdtOperation> ops = new ArrayList<>();
		imported.getDocumentState().forEach(el -> ops.add(CrdtOperation.insert(el.id().toString(), fileId, el.id(), el.predecessorId(), el.value())));
		local.applyOperations(ops);
		return local;
	}

	private static void sendOps(ClientHarness client, String roomId, String fileId, List<CrdtOperation> ops) {
		for (CrdtOperation op : ops) {
			client.session.send("/app/ws", WsEnvelope.of("op-" + UUID.randomUUID(), WsMessageType.DOCUMENT_OPERATION,
					roomId, null, Instant.now(), Map.of("documentId", fileId, "operationId", op.operationId(), "operationType", op.type().name(), "operation", op)));
		}
	}

	private static void drainOps(
			ConfigurableApplicationContext ctx,
			ClientHarness client,
			CrdtDocumentSession rep,
			int expAck,
			int expRemote) throws Exception {
		ObjectMapper mapper = ctx.getBean(ObjectMapper.class);
		int acks = 0;
		int ops = 0;
		long deadline = System.currentTimeMillis() + 8000;
		while ((acks < expAck || ops < expRemote) && System.currentTimeMillis() < deadline) {
			WsEnvelope env = client.inbox.poll(200, TimeUnit.MILLISECONDS);
			if (env == null) continue;
			if (env.type() == WsMessageType.DOCUMENT_OPERATION_ACK && acks < expAck) acks++;
			else if (env.type() == WsMessageType.DOCUMENT_OPERATION && ops < expRemote) {
				rep.applyOperation(mapper.convertValue(env.payload().get("operation"), CrdtOperation.class));
				ops++;
			}
		}
		assertThat(acks).isEqualTo(expAck);
		assertThat(ops).isEqualTo(expRemote);
	}

	private static WsEnvelope awaitType(BlockingQueue<WsEnvelope> queue, WsMessageType type) throws InterruptedException {
		List<WsEnvelope> skipped = new ArrayList<>();
		long deadline = System.currentTimeMillis() + 6000;
		while (System.currentTimeMillis() < deadline) {
			WsEnvelope env = queue.poll(150, TimeUnit.MILLISECONDS);
			if (env == null) continue;
			if (env.type() == type) {
				queue.addAll(skipped);
				return env;
			}
			skipped.add(env);
		}
		queue.addAll(skipped);
		throw new AssertionError("Timed out waiting for " + type);
	}

	private static int findFreePort() throws Exception {
		try (ServerSocket socket = new ServerSocket(0)) {
			return socket.getLocalPort();
		}
	}

	private static String envOrDefault(String name, String fallback) {
		String val = System.getenv(name);
		return (val == null || val.isBlank()) ? fallback : val;
	}

	private record ClientHarness(StompSession session, BlockingQueue<WsEnvelope> inbox, String connectionId) {
	}
}
