package com.syncengine.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.syncengine.SyncEngineApplication;
import com.syncengine.chat.dto.CreateChatMessageRequest;
import com.syncengine.chat.dto.UpdateChatMessageRequest;
import com.syncengine.chat.repository.ChatMessageRepository;
import com.syncengine.chat.repository.ChatReadPositionRepository;
import com.syncengine.chat.service.ChatService;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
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
import java.util.function.Predicate;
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
 * Multi-instance distributed Phase 17 integration test using embedded Redis Pub/Sub
 * and two independent Spring Boot backend nodes sharing MongoDB.
 */
class ChatDistributedIntegrationTest {

	private int redisPort;
	private RedisServer redisServer;
	private ConfigurableApplicationContext instance1;
	private ConfigurableApplicationContext instance2;
	private WebSocketStompClient stompClient;

	private User userA;
	private User userB;
	private User outsiderC;
	private Workspace sharedWorkspace;
	private Workspace isolatedWorkspace;

	@BeforeEach
	void setUp() throws Exception {
		redisPort = findFreePort();
		redisServer = new RedisServer(redisPort);
		redisServer.start();

		stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());

		instance1 = startBackendInstance("chat-alpha", redisPort);
		instance2 = startBackendInstance("chat-beta", redisPort);

		ChatReadPositionRepository readRepo = instance1.getBean(ChatReadPositionRepository.class);
		ChatMessageRepository msgRepo = instance1.getBean(ChatMessageRepository.class);
		WorkspaceRepository wsRepo = instance1.getBean(WorkspaceRepository.class);
		UserRepository userRepo = instance1.getBean(UserRepository.class);

		readRepo.deleteAll();
		msgRepo.deleteAll();
		wsRepo.deleteAll();
		userRepo.deleteAll();

		Instant now = Instant.now();
		userA = userRepo.save(new User("dist_chat_a", "dist_chat_a@example.com", "hash", now, now, true));
		userB = userRepo.save(new User("dist_chat_b", "dist_chat_b@example.com", "hash", now, now, true));
		outsiderC = userRepo.save(new User("dist_chat_c", "dist_chat_c@example.com", "hash", now, now, true));

		sharedWorkspace = wsRepo.save(new Workspace(
				"Distributed Chat Room",
				"Shared across Redis nodes",
				userA.getId(),
				List.of(
						new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(userB.getId(), userB.getUsername(), userB.getEmail(), WorkspaceRole.MEMBER, now)),
				now,
				now));

		isolatedWorkspace = wsRepo.save(new Workspace(
				"Isolated Chat Room",
				"Should never receive cross-workspace chat",
				outsiderC.getId(),
				List.of(new WorkspaceMember(
						outsiderC.getId(), outsiderC.getUsername(), outsiderC.getEmail(), WorkspaceRole.OWNER, now)),
				now,
				now));
	}

	@AfterEach
	void tearDown() throws Exception {
		closeContext(instance2);
		closeContext(instance1);
		if (redisServer != null && redisServer.isActive()) {
			redisServer.stop();
		}
	}

	@Test
	void chatMessagesEditsDeletesTypingAndReadReceiptsSyncAcrossInstancesWithoutDuplicates() throws Exception {
		ClientHarness aliceOnAlpha = connectAndJoinRoom(instance1, userA, sharedWorkspace.getId());
		ClientHarness bobOnBeta = connectAndJoinRoom(instance2, userB, sharedWorkspace.getId());
		ClientHarness bobSecondTabOnBeta = connectAndJoinRoom(instance2, userB, sharedWorkspace.getId());
		ClientHarness outsiderOnBeta = connectAndJoinRoom(instance2, outsiderC, isolatedWorkspace.getId());

		// Alice types on Alpha -> Bob on Beta receives typing=true
		aliceOnAlpha.session.send("/app/ws", WsEnvelope.of(
				"dtyp-1",
				WsMessageType.CHAT_TYPING,
				sharedWorkspace.getId(),
				null,
				Instant.now(),
				Map.of("typing", true)));
		WsEnvelope bobTypingStart = awaitMatching(
				bobOnBeta.inbox,
				WsMessageType.CHAT_TYPING,
				env -> Boolean.TRUE.equals(env.payload().get("typing")));
		assertThat(bobTypingStart.payload().get("userId")).isEqualTo(userA.getId());

		// Alice sends chat message via Alpha -> Bob on Beta receives exactly once, outsider receives nothing
		aliceOnAlpha.session.send("/app/ws", WsEnvelope.of(
				"dmsg-1",
				WsMessageType.CHAT_MESSAGE,
				sharedWorkspace.getId(),
				null,
				Instant.now(),
				Map.of("content", "Hello from Alpha!", "messageType", "TEXT", "clientMessageId", "dist-msg-1")));

		WsEnvelope aliceAck = awaitMatching(
				aliceOnAlpha.inbox,
				WsMessageType.CHAT_DELIVERY_ACK,
				env -> "dist-msg-1".equals(env.payload().get("clientMessageId")));
		assertThat(aliceAck.payload().get("persisted")).isEqualTo(true);

		WsEnvelope bobCreated = awaitMatching(
				bobOnBeta.inbox,
				WsMessageType.CHAT_MESSAGE_CREATED,
				env -> sharedWorkspace.getId().equals(env.roomId()));
		@SuppressWarnings("unchecked")
		Map<String, Object> createdDto = (Map<String, Object>) bobCreated.payload().get("message");
		String createdId = String.valueOf(createdDto.get("id"));
		assertThat(createdDto.get("content")).isEqualTo("Hello from Alpha!");

		// Confirm Redis fan-out does not re-echo or duplicate CHAT_MESSAGE_CREATED into outsider room
		assertThat(pollForType(outsiderOnBeta.inbox, WsMessageType.CHAT_MESSAGE_CREATED, 250)).isNull();
		// Confirm Bob's inbox doesn't get a duplicate CHAT_MESSAGE_CREATED for dist-msg-1
		assertThat(pollForType(bobOnBeta.inbox, WsMessageType.CHAT_MESSAGE_CREATED, 200)).isNull();

		// Alice edits via Alpha service -> Bob on Beta receives CHAT_MESSAGE_UPDATED
		ChatService alphaChatService = instance1.getBean(ChatService.class);
		alphaChatService.editMessage(
				sharedWorkspace.getId(),
				createdId,
				userA.getId(),
				new UpdateChatMessageRequest("Updated across Redis!"),
				aliceOnAlpha.connectionId);
		WsEnvelope bobUpdated = awaitType(bobOnBeta.inbox, WsMessageType.CHAT_MESSAGE_UPDATED);
		@SuppressWarnings("unchecked")
		Map<String, Object> updatedDto = (Map<String, Object>) bobUpdated.payload().get("message");
		assertThat(updatedDto.get("content")).isEqualTo("Updated across Redis!");
		assertThat(updatedDto.get("edited")).isEqualTo(true);

		// Alice deletes via Alpha service -> Bob on Beta receives CHAT_MESSAGE_DELETED
		alphaChatService.deleteMessage(
				sharedWorkspace.getId(),
				createdId,
				userA.getId(),
				aliceOnAlpha.connectionId);
		WsEnvelope bobDeleted = awaitType(bobOnBeta.inbox, WsMessageType.CHAT_MESSAGE_DELETED);
		assertThat(bobDeleted.payload().get("messageId")).isEqualTo(createdId);

		// Read receipt sync across Beta tabs & instances when Bob marks read on Alpha/Beta
		ChatService betaChatService = instance2.getBean(ChatService.class);
		var msg2 = alphaChatService.createMessage(
				sharedWorkspace.getId(),
				userA.getId(),
				new CreateChatMessageRequest("Ping for receipt", "TEXT", null, null, "dist-msg-2"),
				aliceOnAlpha.connectionId,
				true);
		awaitType(bobOnBeta.inbox, WsMessageType.CHAT_MESSAGE_CREATED);

		// Trigger Bob read on Alpha instance -> Beta second tab receives CHAT_READ_RECEIPT
		alphaChatService.markAsRead(
				sharedWorkspace.getId(),
				userB.getId(),
				msg2.message().id(),
				null,
				true);
		WsEnvelope tab2Receipt = awaitMatching(
				bobSecondTabOnBeta.inbox,
				WsMessageType.CHAT_READ_RECEIPT,
				env -> msg2.message().id().equals(env.payload().get("lastReadMessageId")));
		assertThat(tab2Receipt.payload().get("unreadCount")).isEqualTo(0);

		// Even if Redis stops, persisted messages in MongoDB remain intact & REST send succeeds
		redisServer.stop();
		var offlineFallback = betaChatService.createMessage(
				sharedWorkspace.getId(),
				userB.getId(),
				new CreateChatMessageRequest("Saved while Redis stopped", "TEXT", null, null, "no-redis-1"),
				bobOnBeta.connectionId,
				true);
		assertThat(offlineFallback.createdNew()).isTrue();
		assertThat(instance1.getBean(ChatMessageRepository.class).findById(offlineFallback.message().id())).isPresent();

		aliceOnAlpha.session.disconnect();
		bobOnBeta.session.disconnect();
		bobSecondTabOnBeta.session.disconnect();
		outsiderOnBeta.session.disconnect();
	}

	private static ConfigurableApplicationContext startBackendInstance(String instanceId, int targetRedisPort)
			throws Exception {
		int httpPort = findFreePort();
		return new SpringApplicationBuilder(SyncEngineApplication.class)
				.profiles("test")
				.run(
						"--server.port=" + httpPort,
						"--spring.jmx.enabled=false",
						"--app.redis.enabled=true",
						"--app.redis.instance-id=" + instanceId,
						"--app.redis.heartbeat-refresh-ms=30000",
						"--spring.data.redis.host=localhost",
						"--spring.data.redis.port=" + targetRedisPort,
						"--spring.data.redis.timeout=800ms");
	}

	private static void closeContext(ConfigurableApplicationContext ctx) {
		if (ctx != null && ctx.isActive()) {
			ctx.close();
		}
	}

	private static int findFreePort() throws Exception {
		try (ServerSocket socket = new ServerSocket(0)) {
			return socket.getLocalPort();
		}
	}

	private ClientHarness connectAndJoinRoom(
			ConfigurableApplicationContext ctx,
			User user,
			String roomId) throws Exception {
		int port = ctx.getEnvironment().getProperty("local.server.port", Integer.class);
		JwtService jwtService = ctx.getBean(JwtService.class);
		ObjectMapper mapper = ctx.getBean(ObjectMapper.class);

		String jwt = jwtService.generateAccessToken(user);
		BlockingQueue<WsEnvelope> inbox = new LinkedBlockingQueue<>();
		StompHeaders connectHeaders = new StompHeaders();
		connectHeaders.add("Authorization", "Bearer " + jwt);

		StompSession session = stompClient
				.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), connectHeaders,
						new StompSessionHandlerAdapter() {})
				.get(5, TimeUnit.SECONDS);

		session.subscribe("/user/queue/ws", new StompFrameHandler() {
			@Override
			public Type getPayloadType(StompHeaders headers) {
				return WsEnvelope.class;
			}

			@Override
			public void handleFrame(StompHeaders headers, Object payload) {
				if (payload instanceof WsEnvelope env) {
					inbox.offer(env);
				} else if (payload != null) {
					inbox.offer(mapper.convertValue(payload, WsEnvelope.class));
				}
			}
		});

		session.send("/app/ws", WsEnvelope.of(
				"conn-" + UUID.randomUUID(), WsMessageType.CONNECTED, null, null, Instant.now(), Map.of()));
		WsEnvelope ack = awaitType(inbox, WsMessageType.CONNECTION_ACK);

		session.send("/app/ws", WsEnvelope.of(
				"join-" + UUID.randomUUID(), WsMessageType.JOIN_ROOM, roomId, null, Instant.now(),
				Map.of("roomId", roomId)));
		awaitType(inbox, WsMessageType.ROOM_JOINED);

		return new ClientHarness(session, inbox, String.valueOf(ack.payload().get("connectionId")));
	}

	private WsEnvelope awaitType(BlockingQueue<WsEnvelope> queue, WsMessageType type) throws InterruptedException {
		WsEnvelope found = pollForType(queue, type, 5000);
		assertThat(found).withFailMessage("Timed out waiting for %s", type).isNotNull();
		return found;
	}

	private WsEnvelope awaitMatching(
			BlockingQueue<WsEnvelope> queue,
			WsMessageType type,
			Predicate<WsEnvelope> predicate) throws InterruptedException {
		List<WsEnvelope> skipped = new ArrayList<>();
		long deadline = System.currentTimeMillis() + 5000;
		while (System.currentTimeMillis() < deadline) {
			WsEnvelope env = queue.poll(150, TimeUnit.MILLISECONDS);
			if (env == null) {
				continue;
			}
			if (env.type() == type && predicate.test(env)) {
				queue.addAll(skipped);
				return env;
			}
			skipped.add(env);
		}
		queue.addAll(skipped);
		throw new AssertionError("Timed out waiting for matching " + type);
	}

	private WsEnvelope pollForType(BlockingQueue<WsEnvelope> queue, WsMessageType type, long timeoutMs)
			throws InterruptedException {
		List<WsEnvelope> skipped = new ArrayList<>();
		long deadline = System.currentTimeMillis() + timeoutMs;
		while (System.currentTimeMillis() < deadline) {
			WsEnvelope env = queue.poll(100, TimeUnit.MILLISECONDS);
			if (env == null) {
				continue;
			}
			if (env.type() == type) {
				queue.addAll(skipped);
				return env;
			}
			skipped.add(env);
		}
		queue.addAll(skipped);
		return null;
	}

	private record ClientHarness(StompSession session, BlockingQueue<WsEnvelope> inbox, String connectionId) {
	}
}
