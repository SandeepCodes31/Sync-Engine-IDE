package com.syncengine.activity;

import static org.assertj.core.api.Assertions.assertThat;

import com.syncengine.SyncEngineApplication;
import com.syncengine.activity.dto.ActivityPageResponse;
import com.syncengine.activity.model.WorkspaceActivityType;
import com.syncengine.activity.repository.WorkspaceActivityRepository;
import com.syncengine.activity.service.WorkspaceActivityService;
import com.syncengine.dto.request.CreateFileRequest;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import com.syncengine.service.WorkspaceFileService;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import java.lang.reflect.Type;
import java.net.ServerSocket;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import redis.embedded.RedisServer;
import tools.jackson.databind.ObjectMapper;

/**
 * Verifies Tests 11 and 12:
 * Redis multi-instance Pub/Sub real-time activity delivery with outsider authorization isolation,
 * and durable MongoDB activity survival across backend instance restarts.
 */
class ActivityRedisDistributedAndPersistenceTest {

	private int redisPort;
	private RedisServer redisServer;
	private ConfigurableApplicationContext instance1;
	private ConfigurableApplicationContext instance2;
	private ConfigurableApplicationContext restartedInstance;
	private WebSocketStompClient stompClient;

	@BeforeEach
	void setUp() throws Exception {
		redisPort = findFreePort();
		redisServer = new RedisServer(redisPort);
		redisServer.start();

		stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());

		instance1 = startBackendInstance("act-alpha", redisPort);
		instance2 = startBackendInstance("act-beta", redisPort);
	}

	@AfterEach
	void tearDown() throws Exception {
		if (stompClient != null) stompClient.stop();
		if (restartedInstance != null && restartedInstance.isActive()) restartedInstance.close();
		if (instance2 != null && instance2.isActive()) instance2.close();
		if (instance1 != null && instance1.isActive()) instance1.close();
		if (redisServer != null) redisServer.stop();
	}

	@Test
	void distributesActivityAcrossInstancesAndSurvivesBackendRestart() throws Exception {
		UserRepository userRepo = instance1.getBean(UserRepository.class);
		WorkspaceRepository wsRepo = instance1.getBean(WorkspaceRepository.class);
		WorkspaceFileRepository fileRepo = instance1.getBean(WorkspaceFileRepository.class);
		WorkspaceActivityRepository actRepo = instance1.getBean(WorkspaceActivityRepository.class);
		actRepo.deleteAll();
		fileRepo.deleteAll();
		wsRepo.deleteAll();
		userRepo.deleteAll();

		Instant now = Instant.now();
		User owner = userRepo.save(new User("act_owner", "act_owner@example.com", "hash", now, now, true));
		User collab = userRepo.save(new User("act_collab", "act_collab@example.com", "hash", now, now, true));
		User outsider = userRepo.save(new User("act_out", "act_out@example.com", "hash", now, now, true));

		Workspace ws = wsRepo.save(new Workspace(
				"Activity Dist WS", "Multi-instance feed", owner.getId(),
				List.of(
						new WorkspaceMember(owner.getId(), owner.getUsername(), owner.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(collab.getId(), collab.getUsername(), collab.getEmail(), WorkspaceRole.MEMBER, now)),
				now, now));

		// Collaborator and outsider connect over WebSocket to Instance 2
		StompHarness collabClient = connectUser(instance2, collab);
		StompHarness outsiderClient = connectUser(instance2, outsider);

		// Owner creates a file on Instance 1 -> Instance 2 delivers ACTIVITY_CREATED via Redis Pub/Sub
		WorkspaceFileService fileSvc1 = instance1.getBean(WorkspaceFileService.class);
		fileSvc1.createFile(ws.getId(), owner.getId(), owner.getUsername(), new CreateFileRequest("app.ts", null, "typescript", "const x = 1;"));

		WsEnvelope collabEvent = awaitType(collabClient.inbox, WsMessageType.ACTIVITY_CREATED);
		assertThat(collabEvent.payload().get("workspaceId")).isEqualTo(ws.getId());
		@SuppressWarnings("unchecked")
		Map<String, Object> activityObj = (Map<String, Object>) collabEvent.payload().get("activity");
		assertThat(activityObj.get("eventType")).isEqualTo(WorkspaceActivityType.FILE_CREATED.name());
		assertThat(activityObj.get("resourceName")).isEqualTo("app.ts");

		// Outsider MUST NOT receive private workspace activity events
		Thread.sleep(300);
		assertThat(outsiderClient.inbox.stream()
				.filter(e -> e.type() == WsMessageType.ACTIVITY_CREATED || e.type() == WsMessageType.ACTIVITY_UPDATED)
				.toList()).isEmpty();

		collabClient.session.disconnect();
		outsiderClient.session.disconnect();

		// Simulate full backend restart: stop Instance 1 & Instance 2, boot fresh Instance 3
		instance1.close();
		instance2.close();
		restartedInstance = startBackendInstance("act-gamma", redisPort);

		WorkspaceActivityService activitySvc3 = restartedInstance.getBean(WorkspaceActivityService.class);
		ActivityPageResponse recoveredFeed = activitySvc3.listActivities(
				collab.getId(), ws.getId(), null, null, null, null, null, null, "newest", 0, 20);
		assertThat(recoveredFeed.activities()).hasSize(1);
		assertThat(recoveredFeed.activities().get(0).resourceName()).isEqualTo("app.ts");
		assertThat(recoveredFeed.activities().get(0).eventType()).isEqualTo(WorkspaceActivityType.FILE_CREATED);
	}

	private ConfigurableApplicationContext startBackendInstance(String instanceId, int portRedis) throws Exception {
		int httpPort = findFreePort();
		return new SpringApplicationBuilder(SyncEngineApplication.class)
				.profiles("test")
				.run(
						"--server.port=" + httpPort,
						"--spring.jmx.enabled=false",
						"--app.redis.enabled=true",
						"--app.redis.instance-id=" + instanceId,
						"--app.redis.channel-prefix=sync-engine-activity-test:v1",
						"--app.redis.key-prefix=sync-engine-activity-test:v1",
						"--spring.data.redis.host=localhost",
						"--spring.data.redis.port=" + portRedis,
						"--spring.data.redis.timeout=800ms");
	}

	private StompHarness connectUser(ConfigurableApplicationContext ctx, User user) throws Exception {
		int httpPort = ctx.getEnvironment().getProperty("local.server.port", Integer.class);
		String jwt = ctx.getBean(JwtService.class).generateAccessToken(user);
		ObjectMapper mapper = ctx.getBean(ObjectMapper.class);
		BlockingQueue<WsEnvelope> inbox = new LinkedBlockingQueue<>();
		StompHeaders headers = new StompHeaders();
		headers.add("Authorization", "Bearer " + jwt);
		StompSession session = stompClient
				.connectAsync("ws://localhost:" + httpPort + "/ws", new WebSocketHttpHeaders(), headers, new StompSessionHandlerAdapter() {})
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

		session.send("/app/ws", WsEnvelope.of(
				"c-" + UUID.randomUUID(), WsMessageType.CONNECTED, null, null, Instant.now(), Map.of()));
		String connId = String.valueOf(awaitType(inbox, WsMessageType.CONNECTION_ACK).payload().get("connectionId"));
		return new StompHarness(session, inbox, connId);
	}

	private static WsEnvelope awaitType(BlockingQueue<WsEnvelope> queue, WsMessageType type) throws InterruptedException {
		List<WsEnvelope> skipped = new ArrayList<>();
		long deadline = System.currentTimeMillis() + 6000;
		while (System.currentTimeMillis() < deadline) {
			WsEnvelope env = queue.poll(100, TimeUnit.MILLISECONDS);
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
		try (ServerSocket s = new ServerSocket(0)) {
			return s.getLocalPort();
		}
	}

	private record StompHarness(StompSession session, BlockingQueue<WsEnvelope> inbox, String connectionId) {
	}
}
