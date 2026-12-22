package com.syncengine.performance;

import static org.assertj.core.api.Assertions.assertThat;

import com.syncengine.SyncEngineApplication;
import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.collaboration.persistence.repository.RgaDocumentRepository;
import com.syncengine.collaboration.persistence.repository.RgaOperationRepository;
import com.syncengine.collaboration.persistence.service.RgaAsyncPersistenceCoordinator;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService;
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
import java.util.Collections;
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
 * Phase 19 Redis multi-instance performance, Redis outage/recovery, stress ramp,
 * and configurable controlled endurance soak test.
 */
class Phase19RedisAndEnduranceTest {

	private int redisPort;
	private RedisServer redisServer;
	private ConfigurableApplicationContext instance1;
	private ConfigurableApplicationContext instance2;
	private WebSocketStompClient stompClient;

	private User userA;
	private User userB;
	private Workspace workspace;
	private WorkspaceFile file;

	@BeforeEach
	void setUp() throws Exception {
		redisPort = findFreePort();
		redisServer = new RedisServer(redisPort);
		redisServer.start();

		var wsContainer = jakarta.websocket.ContainerProvider.getWebSocketContainer();
		wsContainer.setDefaultMaxTextMessageBufferSize(2 * 1024 * 1024);
		stompClient = new WebSocketStompClient(new StandardWebSocketClient(wsContainer));
		stompClient.setInboundMessageSizeLimit(2 * 1024 * 1024);
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());

		instance1 = startBackendInstance("perf-inst-1", true, redisPort);
		instance2 = startBackendInstance("perf-inst-2", true, redisPort);

		UserRepository userRepo = instance1.getBean(UserRepository.class);
		WorkspaceRepository wsRepo = instance1.getBean(WorkspaceRepository.class);
		WorkspaceFileRepository fileRepo = instance1.getBean(WorkspaceFileRepository.class);
		fileRepo.deleteAll();
		wsRepo.deleteAll();
		userRepo.deleteAll();

		Instant now = Instant.now();
		userA = userRepo.save(new User("redis_perf_a", "rpa@example.com", "hash", now, now, true));
		userB = userRepo.save(new User("redis_perf_b", "rpb@example.com", "hash", now, now, true));
		workspace = wsRepo.save(new Workspace(
				"Phase19 Redis WS",
				"Distributed bench",
				userA.getId(),
				List.of(
						new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(userB.getId(), userB.getUsername(), userB.getEmail(), WorkspaceRole.MEMBER, now)),
				now,
				now));
		file = fileRepo.save(new WorkspaceFile(
				workspace.getId(), "DistBench.java", "/DistBench.java", null,
				WorkspaceFileType.FILE, "java", "INIT", 1L, userA.getId(), userA.getId(), now, now));
	}

	@AfterEach
	void tearDown() {
		if (stompClient != null) {
			stompClient.stop();
		}
		closeContext(instance2);
		closeContext(instance1);
		if (redisServer != null && redisServer.isActive()) {
			try {
				redisServer.stop();
			} catch (Exception ignored) {
			}
		}
	}

	@Test
	void phaseH_redisMultiInstanceOutageRecoveryAndEnduranceSoak() throws Exception {
		// 1. Multi-instance cross-node CRDT + Chat latency benchmark
		ClientHarness clientA = connectAndJoin(instance1, userA, workspace.getId());
		ClientHarness clientB = connectAndJoin(instance2, userB, workspace.getId());
		CrdtDocumentSession repA = syncDoc(instance1, clientA, workspace.getId(), file.getId());
		CrdtDocumentSession repB = syncDoc(instance2, clientB, workspace.getId(), file.getId());
		clientA.inbox.clear();
		clientB.inbox.clear();

		List<Long> crossInstanceNanos = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			List<CrdtOperation> ops = repA.insert(repA.getVisibleLength(), String.valueOf((char) ('A' + (i % 26))));
			long t0 = System.nanoTime();
			clientA.session.send("/app/ws", WsEnvelope.of(
					"ri-" + i, WsMessageType.DOCUMENT_OPERATION, workspace.getId(), null, Instant.now(),
					Map.of("documentId", file.getId(), "operation", ops.get(0))));
			WsEnvelope remoteOpEnv = awaitMatching(clientB.inbox, e -> e.type() == WsMessageType.DOCUMENT_OPERATION);
			crossInstanceNanos.add(System.nanoTime() - t0);
			CrdtOperation remoteOp = instance2.getBean(ObjectMapper.class)
					.convertValue(remoteOpEnv.payload().get("operation"), CrdtOperation.class);
			repB.applyOperation(remoteOp);
			awaitMatching(clientA.inbox, e -> e.type() == WsMessageType.DOCUMENT_OPERATION_ACK
					&& Boolean.TRUE.equals(e.payload().get("persisted")));
		}
		assertThat(repB.getVisibleText()).isEqualTo(repA.getVisibleText());
		Collections.sort(crossInstanceNanos);
		double crossP50Ms = pct(crossInstanceNanos, 0.50);
		double crossP95Ms = pct(crossInstanceNanos, 0.95);

		// 2. Redis disconnect & automatic recovery verification
		long downT0 = System.nanoTime();
		redisServer.stop();
		RedisRecoveryCoordinator recovery1 = instance1.getBean(RedisRecoveryCoordinator.class);
		RedisRecoveryCoordinator recovery2 = instance2.getBean(RedisRecoveryCoordinator.class);
		recovery1.checkHealthAndReconcile();
		recovery2.checkHealthAndReconcile();
		assertThat(instance1.getBean(RedisHealthTracker.class).getOverallStatus())
				.isEqualTo(DistributedHealthStatus.DEGRADED);

		// Restart Redis & trigger recovery check
		redisServer = new RedisServer(redisPort);
		redisServer.start();
		long recDeadline = System.currentTimeMillis() + 8_000L;
		while (System.currentTimeMillis() < recDeadline) {
			recovery1.checkHealthAndReconcile();
			recovery2.checkHealthAndReconcile();
			if (instance1.getBean(RedisHealthTracker.class).getOverallStatus() == DistributedHealthStatus.UP
					&& instance2.getBean(RedisHealthTracker.class).getOverallStatus() == DistributedHealthStatus.UP) {
				break;
			}
			Thread.sleep(150);
		}
		double redisRecoveryMs = (System.nanoTime() - downT0) / 1_000_000.0;
		assertThat(instance1.getBean(RedisHealthTracker.class).getOverallStatus())
				.isEqualTo(DistributedHealthStatus.UP);
		assertThat(instance2.getBean(RedisHealthTracker.class).getOverallStatus())
				.isEqualTo(DistributedHealthStatus.UP);

		// Confirm post-recovery cross-instance traffic flows again
		clientB.inbox.clear();
		clientA.inbox.clear();
		List<CrdtOperation> recOps = repA.insert(repA.getVisibleLength(), "!");
		clientA.session.send("/app/ws", WsEnvelope.of(
				"post-rec", WsMessageType.DOCUMENT_OPERATION, workspace.getId(), null, Instant.now(),
				Map.of("documentId", file.getId(), "operation", recOps.get(0))));
		WsEnvelope postRecEnv = awaitMatching(clientB.inbox, e -> e.type() == WsMessageType.DOCUMENT_OPERATION);
		repB.applyOperation(instance2.getBean(ObjectMapper.class)
				.convertValue(postRecEnv.payload().get("operation"), CrdtOperation.class));
		assertThat(repB.getVisibleText()).isEqualTo(repA.getVisibleText());

		System.out.printf(
				"[PHASE19_REDIS_DIST] crossInstanceCrdtP50Ms=%.2f crossInstanceCrdtP95Ms=%.2f redisOutageRecoveryMs=%.2f statusPostRecovery=UP%n",
				crossP50Ms, crossP95Ms, redisRecoveryMs);

		// 3. Controlled Endurance Soak (configurable via -Dsyncengine.perf.enduranceSeconds, default 12s)
		int soakSeconds = Integer.getInteger("syncengine.perf.enduranceSeconds", 12);
		long initialHeapMb = usedHeapMb();
		int initialThreads = Thread.activeCount();
		long soakEnd = System.currentTimeMillis() + (soakSeconds * 1000L);
		int opsSent = 0;
		int chatSent = 0;
		int errors = 0;

		while (System.currentTimeMillis() < soakEnd) {
			try {
				if (opsSent % 20 == 0) {
					clientA.session.send("/app/ws", WsEnvelope.of(
							"hb-a-" + opsSent, WsMessageType.PING, workspace.getId(), null, Instant.now(), Map.of()));
					clientB.session.send("/app/ws", WsEnvelope.of(
							"hb-b-" + opsSent, WsMessageType.PING, workspace.getId(), null, Instant.now(), Map.of()));
				}
				List<CrdtOperation> ops = repA.insert(repA.getVisibleLength(), "s");
				clientA.session.send("/app/ws", WsEnvelope.of(
						"soak-op-" + opsSent, WsMessageType.DOCUMENT_OPERATION, workspace.getId(), null, Instant.now(),
						Map.of("documentId", file.getId(), "operation", ops.get(0))));
				awaitMatching(clientA.inbox, e -> e.type() == WsMessageType.DOCUMENT_OPERATION_ACK
						&& Boolean.TRUE.equals(e.payload().get("persisted")));
				opsSent++;

				if (opsSent % 5 == 0) {
					String cid = "soak-chat-" + chatSent + "-" + UUID.randomUUID();
					clientB.session.send("/app/ws", WsEnvelope.of(
							cid, WsMessageType.CHAT_MESSAGE, workspace.getId(), null, Instant.now(),
							Map.of("content", "Soak msg " + chatSent, "messageType", "TEXT", "clientMessageId", cid)));
					awaitMatching(clientB.inbox, e -> e.type() == WsMessageType.CHAT_DELIVERY_ACK);
					chatSent++;
				}
				clientB.inbox.clear();
				clientA.inbox.clear();
				Thread.sleep(80);
			} catch (Exception ex) {
				errors++;
				Thread.sleep(50);
			}
		}

		instance1.getBean(RgaAsyncPersistenceCoordinator.class).flushAll(5_000L);
		var metricsSnap = instance1.getBean(SyncPerformanceMetrics.class).snapshot();
		String soakDocId = RgaPersistenceService.buildDocumentId(workspace.getId(), file.getId());
		long opSequenceCounter = instance1.getBean(RgaDocumentRepository.class)
				.findById(soakDocId).orElseThrow().getOpSequenceCounter();
		long uncompactedOpRows = instance1.getBean(RgaOperationRepository.class)
				.findByDocumentIdOrderBySequenceAsc(soakDocId).size();
		String recoveredText = instance1.getBean(RgaPersistenceService.class)
				.recoverDocumentSession(file).crdtSession().getVisibleText();
		long endHeapMb = usedHeapMb();
		int endThreads = Thread.activeCount();

		assertThat(errors).isZero();
		assertThat(opSequenceCounter).isEqualTo(21 + opsSent);
		assertThat(recoveredText).hasSize(4 + 21 + opsSent);
		assertThat(metricsSnap.pendingQueueDepth()).isZero();

		System.out.printf(
				"[PHASE19_ENDURANCE] durationSec=%d crdtOps=%d chatMsgs=%d opSeq=%d uncompactedRows=%d errors=%d queueDepthEnd=%d startHeapMb=%d endHeapMb=%d startThreads=%d endThreads=%d%n",
				soakSeconds,
				opsSent,
				chatSent,
				opSequenceCounter,
				uncompactedOpRows,
				errors,
				metricsSnap.pendingQueueDepth(),
				initialHeapMb,
				endHeapMb,
				initialThreads,
				endThreads);

		clientA.session.disconnect();
		clientB.session.disconnect();
	}

	private static ConfigurableApplicationContext startBackendInstance(
			String instanceId,
			boolean redisEnabled,
			int targetRedisPort) throws Exception {
		int httpPort = findFreePort();
		return new SpringApplicationBuilder(SyncEngineApplication.class)
				.profiles("test")
				.run(
						"--server.port=" + httpPort,
						"--spring.jmx.enabled=false",
						"--app.redis.enabled=" + redisEnabled,
						"--app.redis.instance-id=" + instanceId,
						"--app.redis.heartbeat-refresh-ms=30000",
						"--app.websocket.max-messages-per-window=20000",
						"--app.chat.rate-limit-max-messages=5000",
						"--spring.data.redis.host=localhost",
						"--spring.data.redis.port=" + targetRedisPort,
						"--spring.data.redis.timeout=800ms");
	}

	private ClientHarness connectAndJoin(ConfigurableApplicationContext ctx, User user, String roomId)
			throws Exception {
		int port = ctx.getEnvironment().getProperty("local.server.port", Integer.class);
		JwtService jwtService = ctx.getBean(JwtService.class);
		ObjectMapper mapper = ctx.getBean(ObjectMapper.class);

		BlockingQueue<WsEnvelope> inbox = new LinkedBlockingQueue<>();
		StompHeaders headers = new StompHeaders();
		headers.add("Authorization", "Bearer " + jwtService.generateAccessToken(user));
		StompSession session = stompClient
				.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), headers,
						new StompSessionHandlerAdapter() {})
				.get(10, TimeUnit.SECONDS);
		session.subscribe("/user/queue/ws", frameHandler(inbox, mapper));
		session.subscribe("/topic/rooms/" + roomId, frameHandler(inbox, mapper));
		session.send("/app/ws", WsEnvelope.of(
				"c-" + UUID.randomUUID(), WsMessageType.CONNECTED, null, null, Instant.now(), Map.of()));
		WsEnvelope ack = awaitMatching(inbox, e -> e.type() == WsMessageType.CONNECTION_ACK);
		session.send("/app/ws", WsEnvelope.of(
				"j-" + UUID.randomUUID(), WsMessageType.JOIN_ROOM, roomId, null, Instant.now(),
				Map.of("roomId", roomId)));
		awaitMatching(inbox, e -> e.type() == WsMessageType.ROOM_JOINED);
		return new ClientHarness(session, inbox, String.valueOf(ack.payload().get("connectionId")));
	}

	private CrdtDocumentSession syncDoc(
			ConfigurableApplicationContext ctx,
			ClientHarness client,
			String roomId,
			String fileId) throws Exception {
		DocumentSerializer serializer = ctx.getBean(DocumentSerializer.class);
		client.session.send("/app/ws", WsEnvelope.of(
				"s-" + UUID.randomUUID(), WsMessageType.DOCUMENT_SYNC_REQUEST, roomId, null, Instant.now(),
				Map.of("documentId", fileId, "replicaId", client.connectionId, "versionVector", Map.of())));
		WsEnvelope resp = awaitMatching(client.inbox,
				e -> e.type() == WsMessageType.DOCUMENT_SYNC_RESPONSE && fileId.equals(e.payload().get("documentId")));
		CrdtDocumentSession imported = serializer.importJson(String.valueOf(resp.payload().get("snapshotJson")));
		long maxCounter = Math.max(
				imported.getReplicaState().localCounter(),
				imported.getDocumentState().stream().mapToLong(el -> el.id().getCounter()).max().orElse(0L));
		CrdtDocumentSession bound = CrdtDocumentSession.create(fileId, client.connectionId);
		List<CrdtOperation> inserts = new ArrayList<>();
		List<CrdtOperation> deletes = new ArrayList<>();
		for (CrdtElement el : imported.getDocumentState()) {
			inserts.add(CrdtOperation.insert(el.id().toString(), fileId, el.id(), el.predecessorId(), el.value()));
			if (el.deleted()) {
				deletes.add(CrdtOperation.delete("boot-del-" + el.id(), fileId, el.id(), el.id()));
			}
		}
		bound.applyOperations(inserts);
		bound.applyOperations(deletes);
		if (maxCounter > bound.replicaManager().getLocalCounter()) {
			bound.replicaManager().markApplied("sync-floor-" + maxCounter,
					new ElementId(maxCounter, "server-floor"));
		}
		return bound;
	}

	private static StompFrameHandler frameHandler(BlockingQueue<WsEnvelope> inbox, ObjectMapper mapper) {
		return new StompFrameHandler() {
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
		};
	}

	private static WsEnvelope awaitMatching(BlockingQueue<WsEnvelope> inbox, Predicate<WsEnvelope> predicate)
			throws InterruptedException {
		List<WsEnvelope> skipped = new ArrayList<>();
		long deadline = System.currentTimeMillis() + 8_000L;
		while (System.currentTimeMillis() < deadline) {
			WsEnvelope env = inbox.poll(100, TimeUnit.MILLISECONDS);
			if (env == null) {
				continue;
			}
			if (predicate.test(env)) {
				inbox.addAll(skipped);
				return env;
			}
			skipped.add(env);
		}
		inbox.addAll(skipped);
		throw new AssertionError("Timed out waiting for STOMP envelope");
	}

	private static double pct(List<Long> sortedNanos, double p) {
		if (sortedNanos.isEmpty()) {
			return 0;
		}
		int idx = Math.min(sortedNanos.size() - 1, Math.max(0, (int) Math.ceil(p * sortedNanos.size()) - 1));
		return sortedNanos.get(idx) / 1_000_000.0;
	}

	private static long usedHeapMb() {
		return (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024 * 1024);
	}

	private static int findFreePort() throws Exception {
		try (ServerSocket socket = new ServerSocket(0)) {
			return socket.getLocalPort();
		}
	}

	private static void closeContext(ConfigurableApplicationContext ctx) {
		if (ctx != null && ctx.isActive()) {
			ctx.close();
		}
	}

	private record ClientHarness(StompSession session, BlockingQueue<WsEnvelope> inbox, String connectionId) {
	}
}
