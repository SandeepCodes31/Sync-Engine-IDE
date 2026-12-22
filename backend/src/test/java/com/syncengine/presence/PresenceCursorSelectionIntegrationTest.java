package com.syncengine.presence;

import static org.assertj.core.api.Assertions.assertThat;

import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.presence.manager.PresenceColorAssigner;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import java.lang.reflect.Type;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
class PresenceCursorSelectionIntegrationTest {

	@LocalServerPort
	private int port;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	@Autowired
	private WorkspaceFileRepository workspaceFileRepository;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private com.syncengine.websocket.session.ConnectionRegistry connectionRegistry;

	@Autowired
	private com.syncengine.websocket.heartbeat.WebSocketHeartbeatMonitor heartbeatMonitor;

	private User userA;
	private User userB;
	private User userC;
	private User outsider;
	private Workspace workspace;
	private WorkspaceFile fileA;
	private WorkspaceFile fileB;
	private WebSocketStompClient stompClient;

	@BeforeEach
	void setUp() {
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();

		Instant now = Instant.now();
		userA = userRepository.save(new User("pres_alice", "pres_a@example.com", "hash", now, now, true));
		userB = userRepository.save(new User("pres_bob", "pres_b@example.com", "hash", now, now, true));
		userC = userRepository.save(new User("pres_carol", "pres_c@example.com", "hash", now, now, true));
		outsider = userRepository.save(new User("pres_out", "pres_out@example.com", "hash", now, now, true));

		workspace = workspaceRepository.save(new Workspace(
				"Phase11 Presence Room",
				"Live collaborator presence & cursors",
				userA.getId(),
				List.of(
						new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(userB.getId(), userB.getUsername(), userB.getEmail(), WorkspaceRole.MEMBER, now),
						new WorkspaceMember(userC.getId(), userC.getUsername(), userC.getEmail(), WorkspaceRole.MEMBER, now)),
				now,
				now));

		fileA = workspaceFileRepository.save(new WorkspaceFile(
				workspace.getId(), "app.ts", "/app.ts", null, WorkspaceFileType.FILE, "typescript",
				"const x = 42;", 1L, userA.getId(), userA.getId(), now, now));
		fileB = workspaceFileRepository.save(new WorkspaceFile(
				workspace.getId(), "notes.md", "/notes.md", null, WorkspaceFileType.FILE, "markdown",
				"# Notes", 1L, userA.getId(), userA.getId(), now, now));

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
	void streamsPresenceCursorsSelectionsMultiTabReconnectionAndEnforcesSecurity() throws Exception {
		String roomId = workspace.getId();
		String docA = fileA.getId();
		String docB = fileB.getId();

		// Outsider cannot join room presence without room membership
		ClientHarness clientOut = connectAuthenticated(outsider);
		clientOut.session.send("/app/ws", WsEnvelope.of(
				"out-join", WsMessageType.PRESENCE_JOIN, roomId, null, Instant.now(),
				Map.of("roomId", roomId, "activeDocumentId", docA)));
		WsEnvelope outErr = awaitType(clientOut.inbox, WsMessageType.PRESENCE_ERROR);
		assertThat(outErr.payload().get("code")).isEqualTo("NOT_IN_ROOM");

		// 1. User A joins room + fileA and receives PRESENCE_SNAPSHOT
		ClientHarness clientA = connectAndJoinRoom(userA, roomId);
		sendPresenceJoin(clientA, roomId, docA);
		WsEnvelope snapA = awaitType(clientA.inbox, WsMessageType.PRESENCE_SNAPSHOT);
		assertThat((List<?>) snapA.payload().get("collaborators")).hasSize(1);
		assertThat(awaitType(clientA.inbox, WsMessageType.DOCUMENT_VIEWERS_UPDATED).payload().get("documentId"))
				.isEqualTo(docA);

		// 2. User B joins room + fileA -> A gets USER_JOINED + DOCUMENT_VIEWERS_UPDATED
		ClientHarness clientB = connectAndJoinRoom(userB, roomId);
		sendPresenceJoin(clientB, roomId, docA);

		WsEnvelope snapB = awaitType(clientB.inbox, WsMessageType.PRESENCE_SNAPSHOT);
		assertThat((List<?>) snapB.payload().get("collaborators")).hasSize(2);
		WsEnvelope joinedAtA = awaitType(clientA.inbox, WsMessageType.USER_JOINED);
		assertThat(((Map<?, ?>) joinedAtA.payload().get("collaborator")).get("userId")).isEqualTo(userB.getId());

		// 3. User A broadcasts CRDT-anchored cursor + selection -> User B receives scoped broadcasts
		Map<String, Object> anchor = Map.of(
				"leftElementId", Map.of("counter", 2, "replicaId", "seed"),
				"rightElementId", Map.of("counter", 3, "replicaId", "seed"),
				"bias", "AFTER_LEFT");
		Map<String, Object> head = Map.of(
				"leftElementId", Map.of("counter", 6, "replicaId", "seed"),
				"rightElementId", Map.of("counter", 7, "replicaId", "seed"),
				"bias", "AFTER_LEFT");

		clientA.session.send("/app/ws", WsEnvelope.of(
				"cur-a1", WsMessageType.CURSOR_UPDATE, roomId, null, Instant.now(),
				Map.of("documentId", docA, "anchor", anchor, "lineNumber", 1, "column", 3)));
		WsEnvelope cursorForB = awaitType(clientB.inbox, WsMessageType.CURSOR_BROADCAST);
		assertThat(cursorForB.payload().get("userId")).isEqualTo(userA.getId());
		assertThat(cursorForB.payload().get("cursorColor"))
				.isEqualTo(PresenceColorAssigner.colorForUserId(userA.getId()));
		assertThat(cursorForB.payload().get("active")).isEqualTo(true);

		clientA.session.send("/app/ws", WsEnvelope.of(
				"sel-a1", WsMessageType.SELECTION_UPDATE, roomId, null, Instant.now(),
				Map.of("documentId", docA, "anchor", anchor, "head", head, "empty", false)));
		WsEnvelope selForB = awaitType(clientB.inbox, WsMessageType.SELECTION_BROADCAST);
		assertThat(selForB.payload().get("userId")).isEqualTo(userA.getId());
		assertThat(selForB.payload().get("empty")).isEqualTo(false);
		assertThat(selForB.payload().get("active")).isEqualTo(true);

		// 4. User C joins room on fileB -> isolated from fileA cursor/selection traffic
		ClientHarness clientC = connectAndJoinRoom(userC, roomId);
		sendPresenceJoin(clientC, roomId, docB);
		awaitType(clientC.inbox, WsMessageType.PRESENCE_SNAPSHOT);
		Thread.sleep(100);
		clientC.inbox.clear();

		clientB.session.send("/app/ws", WsEnvelope.of(
				"cur-b1", WsMessageType.CURSOR_UPDATE, roomId, null, Instant.now(),
				Map.of("documentId", docA, "anchor", anchor, "lineNumber", 1, "column", 5)));
		assertThat(awaitType(clientA.inbox, WsMessageType.CURSOR_BROADCAST).payload().get("userId"))
				.isEqualTo(userB.getId());
		assertThat(pollForType(clientC.inbox, WsMessageType.CURSOR_BROADCAST, 250)).isNull();

		// Late-joining User C switches to fileA -> immediately receives A & B cursors and A selection
		clientC.session.send("/app/ws", WsEnvelope.of(
				"view-c-a", WsMessageType.DOCUMENT_VIEW_STARTED, roomId, null, Instant.now(),
				Map.of("documentId", docA)));
		assertThat(awaitType(clientC.inbox, WsMessageType.CURSOR_BROADCAST)).isNotNull();
		assertThat(awaitType(clientC.inbox, WsMessageType.SELECTION_BROADCAST)).isNotNull();

		// 5. Multi-tab: A opens tab 2 -> connectionCount=2; tab 2 leaves -> cursor removed while A stays online
		ClientHarness clientATab2 = connectAndJoinRoom(userA, roomId);
		sendPresenceJoin(clientATab2, roomId, docA);
		WsEnvelope tab2Update = awaitMatching(clientB.inbox, WsMessageType.USER_STATUS_CHANGED, env -> {
			Map<?, ?> collab = (Map<?, ?>) env.payload().get("collaborator");
			return collab != null
					&& userA.getId().equals(collab.get("userId"))
					&& Integer.valueOf(2).equals(collab.get("connectionCount"));
		});
		assertThat(((Map<?, ?>) tab2Update.payload().get("collaborator")).get("connectionCount")).isEqualTo(2);

		clientATab2.session.send("/app/ws", WsEnvelope.of(
				"cur-atab2", WsMessageType.CURSOR_UPDATE, roomId, null, Instant.now(),
				Map.of("documentId", docA, "anchor", anchor, "lineNumber", 1, "column", 2)));
		awaitMatching(clientB.inbox, WsMessageType.CURSOR_BROADCAST,
				env -> clientATab2.connectionId.equals(env.payload().get("connectionId")));

		clientATab2.session.disconnect();
		WsEnvelope partialLeft = awaitType(clientB.inbox, WsMessageType.USER_LEFT);
		assertThat(partialLeft.payload().get("userFullyOfflineInRoom")).isEqualTo(false);
		WsEnvelope removedCursor = awaitMatching(clientB.inbox, WsMessageType.CURSOR_BROADCAST,
				env -> Boolean.FALSE.equals(env.payload().get("active")));
		assertThat(removedCursor.payload().get("userId")).isEqualTo(userA.getId());

		// 6. Idle -> Active activity transition
		clientA.session.send("/app/ws", WsEnvelope.of(
				"idle-a", WsMessageType.PRESENCE_ACTIVITY, roomId, null, Instant.now(),
				Map.of("status", "IDLE", "activeDocumentId", docA)));
		WsEnvelope statusChanged = awaitMatching(clientB.inbox, WsMessageType.USER_STATUS_CHANGED, env -> {
			Map<?, ?> collab = (Map<?, ?>) env.payload().get("collaborator");
			return collab != null
					&& userA.getId().equals(collab.get("userId"))
					&& "IDLE".equals(collab.get("status"));
		});
		assertThat(((Map<?, ?>) statusChanged.payload().get("collaborator")).get("status")).isEqualTo("IDLE");

		// 7. Reconnect restoration: B drops and reconnects cleanly
		clientB.session.disconnect();
		awaitMatching(clientA.inbox, WsMessageType.USER_LEFT,
				env -> Boolean.TRUE.equals(env.payload().get("userFullyOfflineInRoom")));

		ClientHarness clientBRecovered = connectAndJoinRoom(userB, roomId);
		sendPresenceJoin(clientBRecovered, roomId, docA);
		assertThat(awaitType(clientBRecovered.inbox, WsMessageType.PRESENCE_SNAPSHOT)).isNotNull();
		assertThat(awaitType(clientBRecovered.inbox, WsMessageType.CURSOR_BROADCAST).payload().get("userId"))
				.isEqualTo(userA.getId());

		clientA.session.disconnect();
		clientBRecovered.session.disconnect();
		clientC.session.disconnect();
		clientOut.session.disconnect();
	}

	@Test
	void handlesDuplicateJoinBrowserRefreshAndHeartbeatTimeoutExpiry() throws Exception {
		String roomId = workspace.getId();
		String docA = fileA.getId();

		// 1. User A joins and opens fileA -> collaborators == 1
		ClientHarness clientA = connectAndJoinRoom(userA, roomId);
		sendPresenceJoin(clientA, roomId, docA);
		WsEnvelope initialSnapA = awaitType(clientA.inbox, WsMessageType.PRESENCE_SNAPSHOT);
		assertThat((List<?>) initialSnapA.payload().get("collaborators")).hasSize(1);
		awaitType(clientA.inbox, WsMessageType.DOCUMENT_VIEWERS_UPDATED);

		// Duplicate JOIN_ROOM + duplicate PRESENCE_JOIN from same connection keeps collaborators == 1
		clientA.session.send("/app/ws", WsEnvelope.of(
				"dup-room-" + UUID.randomUUID(), WsMessageType.JOIN_ROOM, roomId, null, Instant.now(),
				Map.of("roomId", roomId)));
		awaitType(clientA.inbox, WsMessageType.ROOM_JOINED);
		sendPresenceJoin(clientA, roomId, docA);
		WsEnvelope dupSnapA = awaitType(clientA.inbox, WsMessageType.PRESENCE_SNAPSHOT);
		assertThat((List<?>) dupSnapA.payload().get("collaborators")).hasSize(1);

		// 2. User B joins -> both see 2 collaborators & 2 viewers
		ClientHarness clientB = connectAndJoinRoom(userB, roomId);
		sendPresenceJoin(clientB, roomId, docA);
		WsEnvelope snapB = awaitType(clientB.inbox, WsMessageType.PRESENCE_SNAPSHOT);
		assertThat((List<?>) snapB.payload().get("collaborators")).hasSize(2);
		WsEnvelope joinedA = awaitType(clientA.inbox, WsMessageType.USER_JOINED);
		assertThat((List<?>) joinedA.payload().get("collaborators")).hasSize(2);

		// 3. Simulated browser refresh for User B: new connection arrives before old connection disconnects
		ClientHarness clientBRefreshed = connectAndJoinRoom(userB, roomId);
		sendPresenceJoin(clientBRefreshed, roomId, docA);
		WsEnvelope refreshedSnap = awaitType(clientBRefreshed.inbox, WsMessageType.PRESENCE_SNAPSHOT);
		assertThat((List<?>) refreshedSnap.payload().get("collaborators")).hasSize(2);

		clientB.session.disconnect();
		WsEnvelope oldTabLeft = awaitMatching(clientA.inbox, WsMessageType.USER_LEFT,
				env -> userB.getId().equals(env.payload().get("userId")));
		assertThat(oldTabLeft.payload().get("userFullyOfflineInRoom")).isEqualTo(false);
		assertThat((List<?>) oldTabLeft.payload().get("collaborators")).hasSize(2);

		// 4. Unexpected browser vanish -> heartbeat timeout sweep removes stale User B presence
		connectionRegistry.touchHeartbeat(clientBRefreshed.connectionId, Instant.now().minusSeconds(300));
		heartbeatMonitor.sweepConnections();

		WsEnvelope expiredLeft = awaitMatching(clientA.inbox, WsMessageType.USER_LEFT,
				env -> Boolean.TRUE.equals(env.payload().get("userFullyOfflineInRoom")));
		assertThat((List<?>) expiredLeft.payload().get("collaborators")).hasSize(1);

		WsEnvelope viewersAfterExpiry = awaitMatching(clientA.inbox, WsMessageType.DOCUMENT_VIEWERS_UPDATED,
				env -> ((List<?>) env.payload().get("viewers")).size() == 1);
		assertThat((List<?>) viewersAfterExpiry.payload().get("viewers")).hasSize(1);

		clientA.session.disconnect();
	}

	private ClientHarness connectAndJoinRoom(User user, String roomId) throws Exception {
		ClientHarness harness = connectAuthenticated(user);
		harness.session.send("/app/ws", WsEnvelope.of(
				"join-" + UUID.randomUUID(), WsMessageType.JOIN_ROOM, roomId, null, Instant.now(),
				Map.of("roomId", roomId)));
		awaitType(harness.inbox, WsMessageType.ROOM_JOINED);
		return harness;
	}

	private void sendPresenceJoin(ClientHarness harness, String roomId, String activeDocId) {
		harness.session.send("/app/ws", WsEnvelope.of(
				"pjoin-" + UUID.randomUUID(), WsMessageType.PRESENCE_JOIN, roomId, null, Instant.now(),
				Map.of("roomId", roomId, "activeDocumentId", activeDocId)));
	}

	private ClientHarness connectAuthenticated(User user) throws Exception {
		String jwt = jwtService.generateAccessToken(user);
		BlockingQueue<WsEnvelope> inbox = new LinkedBlockingQueue<>();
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

		session.send("/app/ws", WsEnvelope.of(
				"conn-" + UUID.randomUUID(), WsMessageType.CONNECTED, null, null, Instant.now(), Map.of()));
		WsEnvelope ack = awaitType(inbox, WsMessageType.CONNECTION_ACK);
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
			java.util.function.Predicate<WsEnvelope> predicate) throws InterruptedException {
		List<WsEnvelope> skipped = new java.util.ArrayList<>();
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
		List<WsEnvelope> skipped = new java.util.ArrayList<>();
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
