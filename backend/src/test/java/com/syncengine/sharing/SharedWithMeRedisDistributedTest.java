package com.syncengine.sharing;

import static org.assertj.core.api.Assertions.assertThat;

import com.syncengine.SyncEngineApplication;
import com.syncengine.dto.request.AddWorkspaceMemberRequest;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import com.syncengine.service.WorkspaceService;
import com.syncengine.sharing.dto.CreateInvitationRequest;
import com.syncengine.sharing.repository.WorkspaceInvitationRepository;
import com.syncengine.sharing.service.WorkspaceInvitationService;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.room.RoomManager;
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
 * Multi-instance distributed test proving workspace sharing, invitation events, and
 * immediate remote-instance room revocation propagate reliably across Redis Pub/Sub.
 */
class SharedWithMeRedisDistributedTest {

	private int redisPort;
	private RedisServer redisServer;
	private ConfigurableApplicationContext instance1;
	private ConfigurableApplicationContext instance2;
	private WebSocketStompClient stompClient;

	@BeforeEach
	void setUp() throws Exception {
		redisPort = findFreePort();
		redisServer = new RedisServer(redisPort);
		redisServer.start();

		stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());

		instance1 = startBackendInstance("share-alpha", redisPort);
		instance2 = startBackendInstance("share-beta", redisPort);
	}

	@AfterEach
	void tearDown() throws Exception {
		if (stompClient != null) stompClient.stop();
		if (instance2 != null && instance2.isActive()) instance2.close();
		if (instance1 != null && instance1.isActive()) instance1.close();
		if (redisServer != null) redisServer.stop();
	}

	@Test
	void deliversSharingInvitationAndRemoteRemovalEvictionAcrossBackendInstances() throws Exception {
		UserRepository userRepo = instance1.getBean(UserRepository.class);
		WorkspaceRepository wsRepo = instance1.getBean(WorkspaceRepository.class);
		WorkspaceInvitationRepository invRepo = instance1.getBean(WorkspaceInvitationRepository.class);
		invRepo.deleteAll();
		wsRepo.deleteAll();
		userRepo.deleteAll();

		Instant now = Instant.now();
		User userA = userRepo.save(new User("dist_owner", "dist_owner@example.com", "hash", now, now, true));
		User userB = userRepo.save(new User("dist_collab", "dist_collab@example.com", "hash", now, now, true));

		Workspace ws = wsRepo.save(new Workspace(
				"Distributed Share", "Redis sharing test", userA.getId(),
				List.of(new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now)),
				now, now));

		// User B connects over WebSocket to Instance 2 while sitting on /shared (not joined to room yet)
		StompHarness clientB = connectUser(instance2, userB);

		// User A on Instance 1 sends invitation -> User B on Instance 2 receives WORKSPACE_INVITATION_RECEIVED
		WorkspaceInvitationService inviteSvc1 = instance1.getBean(WorkspaceInvitationService.class);
		inviteSvc1.createInvitation(ws.getId(), userA.getId(), new CreateInvitationRequest(userB.getId(), null, null, "VIEWER"));

		WsEnvelope inviteEnv = awaitType(clientB.inbox, WsMessageType.WORKSPACE_INVITATION_RECEIVED);
		assertThat(inviteEnv.payload().get("workspaceName")).isEqualTo("Distributed Share");

		// User A grants direct membership to User C or switches via addMember on a second workspace
		Workspace directWs = wsRepo.save(new Workspace(
				"Marathon Distributed", "Direct share test", userA.getId(),
				List.of(new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now)),
				now, now));
		WorkspaceService wsSvc1 = instance1.getBean(WorkspaceService.class);
		wsSvc1.addMember(directWs.getId(), userA.getId(), new AddWorkspaceMemberRequest(userB.getEmail(), "MEMBER"));

		WsEnvelope sharedEnv = awaitType(clientB.inbox, WsMessageType.WORKSPACE_SHARED);
		assertThat(sharedEnv.payload().get("workspaceId")).isEqualTo(directWs.getId());

		// User B joins directWs room on Instance 2
		clientB.session.send("/app/ws", WsEnvelope.of(
				"j-dist", WsMessageType.JOIN_ROOM, directWs.getId(), null, Instant.now(), Map.of("roomId", directWs.getId())));
		awaitType(clientB.inbox, WsMessageType.ROOM_JOINED);

		RoomManager roomMgr2 = instance2.getBean(RoomManager.class);
		assertThat(roomMgr2.isConnectionInRoom(clientB.connectionId, directWs.getId())).isTrue();

		// User A on Instance 1 removes User B -> Instance 2 evicts clientB immediately via Redis Pub/Sub!
		wsSvc1.removeMember(directWs.getId(), userA.getId(), userB.getId());

		WsEnvelope removedEnv = awaitType(clientB.inbox, WsMessageType.WORKSPACE_MEMBER_REMOVED);
		assertThat(removedEnv.payload().get("targetUserId")).isEqualTo(userB.getId());
		assertThat(roomMgr2.isConnectionInRoom(clientB.connectionId, directWs.getId())).isFalse();

		clientB.session.disconnect();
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
						"--app.redis.channel-prefix=sync-engine-share-test:v1",
						"--app.redis.key-prefix=sync-engine-share-test:v1",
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
