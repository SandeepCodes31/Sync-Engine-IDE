package com.syncengine.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.session.ConnectionRegistry;
import java.lang.reflect.Type;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class WebSocketEndToEndIntegrationTest {

	@LocalServerPort
	private int port;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private ConnectionRegistry connectionRegistry;

	@Autowired
	private RoomManager roomManager;

	@Autowired
	private ObjectMapper objectMapper;

	private User userA;
	private User userB;
	private User userOutsider;
	private Workspace sharedWorkspace;
	private Workspace outsiderWorkspace;
	private String tokenA;
	private String tokenB;
	private String tokenOutsider;
	private WebSocketStompClient stompClient;

	@BeforeEach
	void setUp() {
		workspaceRepository.deleteAll();
		userRepository.deleteAll();

		Instant now = Instant.now();
		userA = userRepository.save(new User("alice_ws", "alice_ws@example.com", "hash", now, now, true));
		userB = userRepository.save(new User("bob_ws", "bob_ws@example.com", "hash", now, now, true));
		userOutsider = userRepository.save(new User("outsider_ws", "outsider_ws@example.com", "hash", now, now, true));

		sharedWorkspace = workspaceRepository.save(new Workspace(
				"Shared Room",
				"Shared collaboration space",
				userA.getId(),
				List.of(
						new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(userB.getId(), userB.getUsername(), userB.getEmail(), WorkspaceRole.MEMBER, now)),
				now,
				now));

		outsiderWorkspace = workspaceRepository.save(new Workspace(
				"Isolated Room",
				"Outsider private workspace",
				userOutsider.getId(),
				List.of(new WorkspaceMember(
						userOutsider.getId(), userOutsider.getUsername(), userOutsider.getEmail(), WorkspaceRole.OWNER, now)),
				now,
				now));

		tokenA = jwtService.generateAccessToken(userA);
		tokenB = jwtService.generateAccessToken(userB);
		tokenOutsider = jwtService.generateAccessToken(userOutsider);

		stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());
	}

	@AfterEach
	void tearDown() {
		if (stompClient != null) {
			stompClient.stop();
		}
	}

	@Test
	void rejectsUnauthenticatedOrInvalidJwtHandshake() {
		assertThatThrownBy(() -> connectSession("invalid.jwt.token", new LinkedBlockingQueue<>()))
				.isInstanceOf(Exception.class);
	}

	@Test
	void supportsTwoAuthenticatedClientsRoomIsolationLeavePingAndMultiTabLifecycle() throws Exception {
		BlockingQueue<WsEnvelope> inboxA1 = new LinkedBlockingQueue<>();
		BlockingQueue<WsEnvelope> inboxB = new LinkedBlockingQueue<>();
		BlockingQueue<WsEnvelope> inboxC = new LinkedBlockingQueue<>();

		StompSession sessionA1 = connectAndSubscribe(tokenA, inboxA1);
		StompSession sessionB = connectAndSubscribe(tokenB, inboxB);
		StompSession sessionC = connectAndSubscribe(tokenOutsider, inboxC);

		// 1-3: CONNECTION_ACK delivered to each connected user
		WsEnvelope ackA = awaitType(inboxA1, WsMessageType.CONNECTION_ACK);
		WsEnvelope ackB = awaitType(inboxB, WsMessageType.CONNECTION_ACK);
		WsEnvelope ackC = awaitType(inboxC, WsMessageType.CONNECTION_ACK);
		assertThat(ackA.payload().get("userId")).isEqualTo(userA.getId());
		assertThat(ackB.payload().get("userId")).isEqualTo(userB.getId());
		assertThat(ackC.payload().get("userId")).isEqualTo(userOutsider.getId());

		String roomX = sharedWorkspace.getId();
		String roomY = outsiderWorkspace.getId();

		// 4-5: User A and User B join Room X; User C joins Room Y and fails unauthorized join on Room X
		sessionA1.send("/app/ws", WsEnvelope.of("join-a1", WsMessageType.JOIN_ROOM, roomX, null, Instant.now(), Map.of("roomId", roomX)));
		assertThat(awaitType(inboxA1, WsMessageType.ROOM_JOINED).roomId()).isEqualTo(roomX);

		sessionB.send("/app/ws", WsEnvelope.of("join-b", WsMessageType.JOIN_ROOM, roomX, null, Instant.now(), Map.of("roomId", roomX)));
		assertThat(awaitType(inboxB, WsMessageType.ROOM_JOINED).roomId()).isEqualTo(roomX);

		sessionC.send("/app/ws", WsEnvelope.of("join-c-y", WsMessageType.JOIN_ROOM, roomY, null, Instant.now(), Map.of("roomId", roomY)));
		assertThat(awaitType(inboxC, WsMessageType.ROOM_JOINED).roomId()).isEqualTo(roomY);

		sessionC.send("/app/ws", WsEnvelope.of("join-c-x-denied", WsMessageType.JOIN_ROOM, roomX, null, Instant.now(), Map.of("roomId", roomX)));
		WsEnvelope deniedError = awaitType(inboxC, WsMessageType.ROOM_ERROR);
		assertThat(deniedError.payload().get("code")).isEqualTo("ROOM_ACCESS_DENIED");

		// 6-8: User A broadcasts test message to Room X -> User B receives, User C does NOT
		inboxB.clear();
		inboxC.clear();
		sessionA1.send("/app/ws", WsEnvelope.of(
				"msg-1", WsMessageType.CLIENT_MESSAGE, roomX, null, Instant.now(), Map.of("content", "hello room X")));

		WsEnvelope msgAckA = awaitType(inboxA1, WsMessageType.MESSAGE_ACK);
		assertThat(msgAckA.payload().get("acknowledgedMessageId")).isEqualTo("msg-1");

		WsEnvelope receivedByB = awaitType(inboxB, WsMessageType.ROOM_BROADCAST);
		assertThat(receivedByB.payload().get("content")).isEqualTo("hello room X");
		assertThat(receivedByB.payload().get("senderUserId")).isEqualTo(userA.getId());
		assertThat(inboxC.poll(350, TimeUnit.MILLISECONDS)).isNull();

		// Heartbeat PING -> PONG
		sessionA1.send("/app/ws", WsEnvelope.of("ping-1", WsMessageType.PING, null, null, Instant.now(), Map.of("clientTimestampEpochMs", 12345L)));
		WsEnvelope pong = awaitType(inboxA1, WsMessageType.PONG);
		assertThat(pong.correlationId()).isEqualTo("ping-1");

		// Multi-tab: open second tab for User A joined to Room X, disconnect Tab 1 -> Tab 2 keeps working
		BlockingQueue<WsEnvelope> inboxA2 = new LinkedBlockingQueue<>();
		StompSession sessionA2 = connectAndSubscribe(tokenA, inboxA2);
		awaitType(inboxA2, WsMessageType.CONNECTION_ACK);
		sessionA2.send("/app/ws", WsEnvelope.of("join-a2", WsMessageType.JOIN_ROOM, roomX, null, Instant.now(), Map.of("roomId", roomX)));
		awaitType(inboxA2, WsMessageType.ROOM_JOINED);

		sessionA1.disconnect();
		long closeDeadline = System.currentTimeMillis() + 3000;
		while (roomManager.getRoomConnectionIds(roomX).contains(ackA.payload().get("connectionId"))
				&& System.currentTimeMillis() < closeDeadline) {
			Thread.sleep(50);
		}
		// User A2 still receives broadcasts from User B while joined to Room X
		sessionB.send("/app/ws", WsEnvelope.of(
				"msg-tab2-still-up", WsMessageType.CLIENT_MESSAGE, roomX, null, Instant.now(), Map.of("content", "still up")));
		assertThat(awaitType(inboxA2, WsMessageType.ROOM_BROADCAST).payload().get("content")).isEqualTo("still up");

		// 9-10: User A2 leaves Room X cleanly -> no longer receives User B broadcasts
		sessionA2.send("/app/ws", WsEnvelope.of("leave-a2", WsMessageType.LEAVE_ROOM, roomX, null, Instant.now(), Map.of("roomId", roomX)));
		assertThat(awaitType(inboxA2, WsMessageType.ROOM_LEFT).roomId()).isEqualTo(roomX);
		inboxA2.clear();

		sessionB.send("/app/ws", WsEnvelope.of(
				"msg-after-leave", WsMessageType.CLIENT_MESSAGE, roomX, null, Instant.now(), Map.of("content", "after leave")));
		awaitType(inboxB, WsMessageType.ROOM_BROADCAST);
		assertThat(inboxA2.poll(350, TimeUnit.MILLISECONDS)).isNull();

		// Reconnect User A cleanly & rejoin Room X
		BlockingQueue<WsEnvelope> inboxA3 = new LinkedBlockingQueue<>();
		StompSession sessionA3 = connectAndSubscribe(tokenA, inboxA3);
		awaitType(inboxA3, WsMessageType.CONNECTION_ACK);
		sessionA3.send("/app/ws", WsEnvelope.of("rejoin-a3", WsMessageType.JOIN_ROOM, roomX, null, Instant.now(), Map.of("roomId", roomX)));
		assertThat(awaitType(inboxA3, WsMessageType.ROOM_JOINED).roomId()).isEqualTo(roomX);

		sessionA2.disconnect();
		sessionA3.disconnect();
		sessionB.disconnect();
		sessionC.disconnect();
		Thread.sleep(250);
		assertThat(roomManager.getRoomConnectionIds(roomX)).isEmpty();
	}

	private StompSession connectAndSubscribe(String jwt, BlockingQueue<WsEnvelope> inbox) throws Exception {
		return connectSession(jwt, inbox);
	}

	private StompSession connectSession(String jwt, BlockingQueue<WsEnvelope> inbox) throws Exception {
		StompHeaders connectHeaders = new StompHeaders();
		connectHeaders.add("Authorization", "Bearer " + jwt);

		String url = "ws://localhost:" + port + "/ws";
		StompSession session = stompClient
				.connectAsync(url, new WebSocketHttpHeaders(), connectHeaders, new StompSessionHandlerAdapter() {})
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
					inbox.offer(objectMapper.convertValue(payload, WsEnvelope.class));
				}
			}
		});
		return session;
	}

	private WsEnvelope awaitType(BlockingQueue<WsEnvelope> inbox, WsMessageType expected) throws Exception {
		long deadline = System.currentTimeMillis() + 5000;
		while (System.currentTimeMillis() < deadline) {
			WsEnvelope env = inbox.poll(500, TimeUnit.MILLISECONDS);
			if (env != null && env.type() == expected) {
				return env;
			}
		}
		throw new AssertionError("Timed out waiting for WebSocket message type " + expected);
	}
}
