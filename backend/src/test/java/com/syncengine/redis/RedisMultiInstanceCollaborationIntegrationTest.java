package com.syncengine.redis;

import static org.assertj.core.api.Assertions.assertThat;

import com.syncengine.SyncEngineApplication;
import com.syncengine.crdt.model.CrdtElement;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.ElementId;
import com.syncengine.crdt.serializer.DocumentSerializer;
import com.syncengine.crdt.service.CrdtDocumentSession;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.presence.manager.PresenceColorAssigner;
import com.syncengine.redis.health.DistributedHealthStatus;
import com.syncengine.redis.health.RedisHealthTracker;
import com.syncengine.redis.health.RedisRecoveryCoordinator;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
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

class RedisMultiInstanceCollaborationIntegrationTest {

	private int redisPort;
	private RedisServer redisServer;
	private ConfigurableApplicationContext instance1;
	private ConfigurableApplicationContext instance2;
	private ConfigurableApplicationContext instance3;
	private WebSocketStompClient stompClient;

	private User userA;
	private User userB;
	private User userC;
	private Workspace sharedWorkspace;
	private Workspace otherWorkspace;
	private WorkspaceFile sharedFile;
	private WorkspaceFile triFile;
	private WorkspaceFile otherRoomFile;

	@BeforeEach
	void setUp() throws Exception {
		redisPort = findFreePort();
		redisServer = new RedisServer(redisPort);
		redisServer.start();

		stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());

		instance1 = startBackendInstance("instance-alpha", redisPort);
		instance2 = startBackendInstance("instance-beta", redisPort);

		UserRepository userRepo = instance1.getBean(UserRepository.class);
		WorkspaceRepository wsRepo = instance1.getBean(WorkspaceRepository.class);
		WorkspaceFileRepository fileRepo = instance1.getBean(WorkspaceFileRepository.class);
		fileRepo.deleteAll();
		wsRepo.deleteAll();
		userRepo.deleteAll();

		Instant now = Instant.now();
		userA = userRepo.save(new User("dist_alice", "dist_a@example.com", "hash", now, now, true));
		userB = userRepo.save(new User("dist_bob", "dist_b@example.com", "hash", now, now, true));
		userC = userRepo.save(new User("dist_carol", "dist_c@example.com", "hash", now, now, true));

		sharedWorkspace = wsRepo.save(new Workspace(
				"Phase12 Shared", "Redis Pub/Sub Room", userA.getId(),
				List.of(
						new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(userB.getId(), userB.getUsername(), userB.getEmail(), WorkspaceRole.MEMBER, now),
						new WorkspaceMember(userC.getId(), userC.getUsername(), userC.getEmail(), WorkspaceRole.MEMBER, now)),
				now, now));

		otherWorkspace = wsRepo.save(new Workspace(
				"Phase12 Isolated", "Unrelated Room", userC.getId(),
				List.of(new WorkspaceMember(userC.getId(), userC.getUsername(), userC.getEmail(), WorkspaceRole.OWNER, now)),
				now, now));

		sharedFile = fileRepo.save(new WorkspaceFile(
				sharedWorkspace.getId(), "Main.java", "/Main.java", null, WorkspaceFileType.FILE, "java",
				"ABC", 1L, userA.getId(), userA.getId(), now, now));

		triFile = fileRepo.save(new WorkspaceFile(
				sharedWorkspace.getId(), "TriNode.java", "/TriNode.java", null, WorkspaceFileType.FILE, "java",
				"TRI", 1L, userA.getId(), userA.getId(), now, now));

		otherRoomFile = fileRepo.save(new WorkspaceFile(
				otherWorkspace.getId(), "Secret.java", "/Secret.java", null, WorkspaceFileType.FILE, "java",
				"XYZ", 1L, userC.getId(), userC.getId(), now, now));
	}

	@AfterEach
	void tearDown() {
		if (stompClient != null) {
			stompClient.stop();
		}
		closeContext(instance3);
		closeContext(instance2);
		closeContext(instance1);
		if (redisServer != null && redisServer.isActive()) {
			try {
				redisServer.stop();
			} catch (Exception ignored) {
				// Ignore teardown stop error
			}
		}
	}

	@Test
	void startsCleanlyInDegradedModeWhenRedisUnavailableAtStartup() throws Exception {
		int deadPort = findFreePort();
		try (ConfigurableApplicationContext degradedCtx = startBackendInstance("instance-degraded", deadPort)) {
			RedisHealthTracker tracker = degradedCtx.getBean(RedisHealthTracker.class);
			assertThat(tracker.getOverallStatus()).isEqualTo(DistributedHealthStatus.DEGRADED);

			ClientHarness client = connect(degradedCtx, userA);
			WsEnvelope statusMsg = awaitMatching(client.inbox, WsMessageType.SERVER_MESSAGE,
					env -> "DEGRADED".equals(env.payload().get("status")));
			assertThat(statusMsg.payload().get("category")).isEqualTo("DISTRIBUTED_STATUS");
			client.session.disconnect();
		}
	}

	@Test
	void collaboratesAcrossTwoAndThreeInstancesWithMultiTabIsolationAndRedisOutageRecovery() throws Exception {
		String room1 = sharedWorkspace.getId();
		String file1 = sharedFile.getId();
		String fileTri = triFile.getId();
		String room2 = otherWorkspace.getId();
		String file2 = otherRoomFile.getId();

		// 1. Connect User A -> Instance 1, User B -> Instance 2
		ClientHarness clientA = connectAndJoinRoom(instance1, userA, room1);
		sendPresenceJoin(clientA, room1, file1);
		awaitType(clientA.inbox, WsMessageType.PRESENCE_SNAPSHOT);
		CrdtDocumentSession repA = syncDocument(instance1, clientA, room1, file1);

		ClientHarness clientB = connectAndJoinRoom(instance2, userB, room1);
		sendPresenceJoin(clientB, room1, file1);
		WsEnvelope snapB = awaitType(clientB.inbox, WsMessageType.PRESENCE_SNAPSHOT);
		assertThat((List<?>) snapB.payload().get("collaborators")).hasSize(2);
		WsEnvelope joinedAtA = awaitMatching(clientA.inbox, WsMessageType.USER_JOINED,
				env -> userB.getId().equals(((Map<?, ?>) env.payload().get("collaborator")).get("userId")));
		assertThat(joinedAtA).isNotNull();
		CrdtDocumentSession repB = syncDocument(instance2, clientB, room1, file1);

		// 2. Concurrent CRDT edits across instances converge deterministically
		List<CrdtOperation> opsA = repA.insert(1, "X");
		List<CrdtOperation> opsB = repB.insert(1, "Y");
		sendOperations(clientA, room1, file1, opsA);
		sendOperations(clientB, room1, file1, opsB);

		drainOperations(instance1, clientA, repA, opsA.size(), opsB.size());
		drainOperations(instance2, clientB, repB, opsB.size(), opsA.size());
		assertThat(repA.getVisibleText()).isEqualTo(repB.getVisibleText()).hasSize(5);

		// Duplicate operation sent again stays idempotent
		sendOperations(clientA, room1, file1, opsA);
		WsEnvelope dupAck = awaitMatching(clientA.inbox, WsMessageType.DOCUMENT_OPERATION_ACK,
				env -> "DUPLICATE_IGNORED".equals(env.payload().get("status")));
		assertThat(dupAck).isNotNull();
		assertThat(repB.getVisibleText()).isEqualTo(repA.getVisibleText());

		// 3. Cross-instance Cursor & Selection synchronization
		Map<String, Object> anchor = Map.of(
				"leftElementId", Map.of("counter", 2, "replicaId", "server-" + file1),
				"rightElementId", Map.of("counter", 3, "replicaId", "server-" + file1),
				"bias", "AFTER_LEFT");
		Map<String, Object> head = Map.of(
				"leftElementId", Map.of("counter", 3, "replicaId", "server-" + file1),
				"rightElementId", Map.of("counter", 1, "replicaId", clientA.connectionId),
				"bias", "AFTER_LEFT");

		clientA.session.send("/app/ws", WsEnvelope.of(
				"cur-a-dist", WsMessageType.CURSOR_UPDATE, room1, null, Instant.now(),
				Map.of("documentId", file1, "anchor", anchor, "lineNumber", 1, "column", 3)));
		WsEnvelope cursorAtB = awaitType(clientB.inbox, WsMessageType.CURSOR_BROADCAST);
		assertThat(cursorAtB.payload().get("userId")).isEqualTo(userA.getId());
		assertThat(cursorAtB.payload().get("cursorColor"))
				.isEqualTo(PresenceColorAssigner.colorForUserId(userA.getId()));

		clientB.session.send("/app/ws", WsEnvelope.of(
				"sel-b-dist", WsMessageType.SELECTION_UPDATE, room1, null, Instant.now(),
				Map.of("documentId", file1, "anchor", anchor, "head", head, "empty", false)));
		WsEnvelope selAtA = awaitType(clientA.inbox, WsMessageType.SELECTION_BROADCAST);
		assertThat(selAtA.payload().get("userId")).isEqualTo(userB.getId());
		assertThat(selAtA.payload().get("empty")).isEqualTo(false);

		// 4. Multi-tab across instances: User A opens Tab 2 on Instance 2; Tab 1 disconnects -> A stays online
		ClientHarness clientAOnInst2 = connectAndJoinRoom(instance2, userA, room1);
		sendPresenceJoin(clientAOnInst2, room1, file1);
		WsEnvelope multiTabSnap = awaitType(clientAOnInst2.inbox, WsMessageType.PRESENCE_SNAPSHOT);
		@SuppressWarnings("unchecked")
		List<Map<String, Object>> multiTabCollabs =
				(List<Map<String, Object>>) multiTabSnap.payload().get("collaborators");
		Map<String, Object> aliceView = multiTabCollabs.stream()
				.filter(c -> userA.getId().equals(c.get("userId")))
				.findFirst()
				.orElseThrow();
		assertThat(aliceView.get("connectionCount")).isEqualTo(2);

		clientA.session.disconnect();
		WsEnvelope partialLeft = awaitMatching(clientB.inbox, WsMessageType.USER_LEFT,
				env -> userA.getId().equals(env.payload().get("userId")));
		assertThat(partialLeft.payload().get("userFullyOfflineInRoom")).isEqualTo(false);

		// 5. Three-instance test (Inst 1, Inst 2, Inst 3 concurrently collaborate + room isolation)
		instance3 = startBackendInstance("instance-gamma", redisPort);
		ClientHarness clientAInst1Again = connectAndJoinRoom(instance1, userA, room1);
		sendPresenceJoin(clientAInst1Again, room1, fileTri);
		awaitType(clientAInst1Again.inbox, WsMessageType.PRESENCE_SNAPSHOT);

		ClientHarness clientCShared = connectAndJoinRoom(instance3, userC, room1);
		sendPresenceJoin(clientCShared, room1, fileTri);
		WsEnvelope snapC = awaitType(clientCShared.inbox, WsMessageType.PRESENCE_SNAPSHOT);
		assertThat((List<?>) snapC.payload().get("collaborators")).hasSize(3);

		CrdtDocumentSession repTri1 = syncDocument(instance1, clientAInst1Again, room1, fileTri);
		CrdtDocumentSession repTri2 = syncDocument(instance2, clientB, room1, fileTri);
		CrdtDocumentSession repTri3 = syncDocument(instance3, clientCShared, room1, fileTri);

		// Separate room on Instance 3 receives zero room1 traffic
		ClientHarness clientCOtherRoom = connectAndJoinRoom(instance3, userC, room2);
		sendPresenceJoin(clientCOtherRoom, room2, file2);
		awaitType(clientCOtherRoom.inbox, WsMessageType.PRESENCE_SNAPSHOT);
		clientCOtherRoom.inbox.clear();

		// Concurrent edits across all 3 instances converge deterministically!
		List<CrdtOperation> t1 = repTri1.insert(1, "1");
		List<CrdtOperation> t2 = repTri2.insert(1, "2");
		List<CrdtOperation> t3 = repTri3.insert(1, "3");
		sendOperations(clientAInst1Again, room1, fileTri, t1);
		sendOperations(clientB, room1, fileTri, t2);
		sendOperations(clientCShared, room1, fileTri, t3);

		drainOperations(instance1, clientAInst1Again, repTri1, t1.size(), t2.size() + t3.size());
		drainOperations(instance2, clientB, repTri2, t2.size(), t1.size() + t3.size());
		drainOperations(instance3, clientCShared, repTri3, t3.size(), t1.size() + t2.size());
		assertThat(repTri1.getVisibleText())
				.isEqualTo(repTri2.getVisibleText())
				.isEqualTo(repTri3.getVisibleText())
				.hasSize(6);
		assertThat(pollForType(clientCOtherRoom.inbox, WsMessageType.DOCUMENT_OPERATION, 250)).isNull();

		// 6. Redis Outage mid-session -> degraded notice + local editing works -> Redis Restart recovers cleanly
		redisServer.stop();
		instance1.getBean(RedisRecoveryCoordinator.class).checkHealthAndReconcile();
		instance2.getBean(RedisRecoveryCoordinator.class).checkHealthAndReconcile();

		assertThat(instance2.getBean(RedisHealthTracker.class).getOverallStatus())
				.isEqualTo(DistributedHealthStatus.DEGRADED);
		WsEnvelope degradedNotice = awaitMatching(clientB.inbox, WsMessageType.SERVER_MESSAGE,
				env -> "DEGRADED".equals(env.payload().get("status")));
		assertThat(degradedNotice).isNotNull();

		// Local collaboration on Instance 2 (clientAOnInst2 -> clientB) continues working offline from Redis
		CrdtDocumentSession repA2 = syncDocument(instance2, clientAOnInst2, room1, file1);
		List<CrdtOperation> localOnlyOps = repA2.insert(repA2.getVisibleLength(), "L");
		sendOperations(clientAOnInst2, room1, file1, localOnlyOps);
		drainOperations(instance2, clientB, repB, 0, localOnlyOps.size());
		assertThat(repB.getVisibleText()).endsWith("L");

		// Restart Redis -> wait for instances to recover subscriptions & rejoin UP
		redisServer.start();
		long recoveryDeadline = System.currentTimeMillis() + 8_000;
		while (System.currentTimeMillis() < recoveryDeadline) {
			instance1.getBean(RedisRecoveryCoordinator.class).checkHealthAndReconcile();
			instance2.getBean(RedisRecoveryCoordinator.class).checkHealthAndReconcile();
			instance3.getBean(RedisRecoveryCoordinator.class).checkHealthAndReconcile();
			if (instance1.getBean(RedisHealthTracker.class).getOverallStatus() == DistributedHealthStatus.UP
					&& instance2.getBean(RedisHealthTracker.class).getOverallStatus() == DistributedHealthStatus.UP
					&& instance3.getBean(RedisHealthTracker.class).getOverallStatus() == DistributedHealthStatus.UP) {
				break;
			}
			Thread.sleep(150);
		}

		assertThat(instance2.getBean(RedisHealthTracker.class).getOverallStatus())
				.isEqualTo(DistributedHealthStatus.UP);
		assertThat(instance3.getBean(RedisHealthTracker.class).getOverallStatus())
				.isEqualTo(DistributedHealthStatus.UP);
		awaitMatching(clientB.inbox, WsMessageType.SERVER_MESSAGE,
				env -> "UP".equals(env.payload().get("status")));

		// Cross-instance editing from Instance 2 -> Instance 3 on fileTri works immediately after recovery
		List<CrdtOperation> postRecoveryOps = repTri2.insert(repTri2.getVisibleLength(), "R");
		sendOperations(clientB, room1, fileTri, postRecoveryOps);
		drainOperations(instance3, clientCShared, repTri3, 0, postRecoveryOps.size());
		assertThat(repTri3.getVisibleText()).endsWith("R");

		clientAInst1Again.session.disconnect();
		clientAOnInst2.session.disconnect();
		clientB.session.disconnect();
		clientCShared.session.disconnect();
		clientCOtherRoom.session.disconnect();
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
		ClientHarness harness = connect(ctx, user);
		harness.session.send("/app/ws", WsEnvelope.of(
				"join-" + UUID.randomUUID(), WsMessageType.JOIN_ROOM, roomId, null, Instant.now(),
				Map.of("roomId", roomId)));
		awaitType(harness.inbox, WsMessageType.ROOM_JOINED);
		return harness;
	}

	private ClientHarness connect(ConfigurableApplicationContext ctx, User user) throws Exception {
		int port = ctx.getEnvironment().getProperty("local.server.port", Integer.class);
		JwtService jwtService = ctx.getBean(JwtService.class);
		ObjectMapper mapper = ctx.getBean(ObjectMapper.class);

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
					inbox.offer(mapper.convertValue(payload, WsEnvelope.class));
				}
			}
		});

		session.send("/app/ws", WsEnvelope.of(
				"conn-" + UUID.randomUUID(), WsMessageType.CONNECTED, null, null, Instant.now(), Map.of()));
		WsEnvelope ack = awaitType(inbox, WsMessageType.CONNECTION_ACK);
		return new ClientHarness(session, inbox, String.valueOf(ack.payload().get("connectionId")));
	}

	private void sendPresenceJoin(ClientHarness harness, String roomId, String activeDocId) {
		harness.session.send("/app/ws", WsEnvelope.of(
				"pjoin-" + UUID.randomUUID(), WsMessageType.PRESENCE_JOIN, roomId, null, Instant.now(),
				Map.of("roomId", roomId, "activeDocumentId", activeDocId)));
	}

	private CrdtDocumentSession syncDocument(
			ConfigurableApplicationContext ctx,
			ClientHarness client,
			String roomId,
			String fileId) throws Exception {
		DocumentSerializer serializer = ctx.getBean(DocumentSerializer.class);
		client.session.send("/app/ws", WsEnvelope.of(
				"sync-" + client.connectionId + "-" + fileId,
				WsMessageType.DOCUMENT_SYNC_REQUEST,
				roomId,
				null,
				Instant.now(),
				Map.of("documentId", fileId, "replicaId", client.connectionId, "versionVector", Map.of())));

		WsEnvelope syncResp = awaitType(client.inbox, WsMessageType.DOCUMENT_SYNC_RESPONSE);
		String snapshotJson = String.valueOf(syncResp.payload().get("snapshotJson"));
		String boundReplicaId = String.valueOf(syncResp.payload().get("replicaId"));

		CrdtDocumentSession imported = serializer.importJson(snapshotJson);
		long maxCounter = Math.max(
				imported.getReplicaState().localCounter(),
				imported.getDocumentState().stream().mapToLong(el -> el.id().getCounter()).max().orElse(0L));

		CrdtDocumentSession clientSession = CrdtDocumentSession.create(fileId, boundReplicaId);
		List<CrdtOperation> inserts = new ArrayList<>();
		List<CrdtOperation> deletes = new ArrayList<>();
		for (CrdtElement el : imported.getDocumentState()) {
			inserts.add(CrdtOperation.insert(el.id().toString(), fileId, el.id(), el.predecessorId(), el.value()));
			if (el.deleted()) {
				deletes.add(CrdtOperation.delete("boot-del-" + el.id(), fileId, el.id(), el.id()));
			}
		}
		clientSession.applyOperations(inserts);
		clientSession.applyOperations(deletes);
		if (maxCounter > clientSession.replicaManager().getLocalCounter()) {
			clientSession.replicaManager().markApplied("sync-floor-" + maxCounter,
					new ElementId(maxCounter, "server-floor"));
		}
		return clientSession;
	}

	private void sendOperations(ClientHarness client, String roomId, String fileId, List<CrdtOperation> ops) {
		for (CrdtOperation op : ops) {
			client.session.send("/app/ws", WsEnvelope.of(
					"opmsg-" + UUID.randomUUID(),
					WsMessageType.DOCUMENT_OPERATION,
					roomId,
					null,
					Instant.now(),
					Map.of(
							"documentId", fileId,
							"operationId", op.operationId(),
							"operationType", op.type().name(),
							"operation", op)));
		}
	}

	private void drainOperations(
			ConfigurableApplicationContext ctx,
			ClientHarness client,
			CrdtDocumentSession localReplica,
			int expectedAcks,
			int expectedRemoteOps) throws Exception {
		ObjectMapper mapper = ctx.getBean(ObjectMapper.class);
		int acksSeen = 0;
		int opsSeen = 0;
		List<WsEnvelope> other = new ArrayList<>();
		long deadline = System.currentTimeMillis() + 6000;
		while ((acksSeen < expectedAcks || opsSeen < expectedRemoteOps)
				&& System.currentTimeMillis() < deadline) {
			WsEnvelope env = client.inbox.poll(200, TimeUnit.MILLISECONDS);
			if (env == null) {
				continue;
			}
			if (env.type() == WsMessageType.DOCUMENT_OPERATION_ACK
					&& acksSeen < expectedAcks
					&& !"PENDING_DEPENDENCY".equals(env.payload().get("status"))) {
				acksSeen++;
			} else if (env.type() == WsMessageType.DOCUMENT_OPERATION && opsSeen < expectedRemoteOps) {
				CrdtOperation remoteOp = mapper.convertValue(env.payload().get("operation"), CrdtOperation.class);
				localReplica.applyOperation(remoteOp);
				opsSeen++;
			} else {
				other.add(env);
			}
		}
		client.inbox.addAll(other);
		assertThat(acksSeen).isEqualTo(expectedAcks);
		assertThat(opsSeen).isEqualTo(expectedRemoteOps);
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
