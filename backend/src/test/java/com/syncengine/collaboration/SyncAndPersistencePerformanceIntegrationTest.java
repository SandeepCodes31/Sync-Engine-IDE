package com.syncengine.collaboration;

import static org.assertj.core.api.Assertions.assertThat;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.collaboration.persistence.repository.RgaDocumentRepository;
import com.syncengine.collaboration.persistence.repository.RgaOperationRepository;
import com.syncengine.collaboration.persistence.repository.RgaSnapshotRepository;
import com.syncengine.collaboration.persistence.service.RgaAsyncPersistenceCoordinator;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService;
import com.syncengine.collaboration.service.DocumentCollaborationManager;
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
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import java.lang.reflect.Type;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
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
class SyncAndPersistencePerformanceIntegrationTest {

	@LocalServerPort
	private int port;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	@Autowired
	private WorkspaceFileRepository workspaceFileRepository;

	@Autowired
	private RgaDocumentRepository rgaDocumentRepository;

	@Autowired
	private RgaSnapshotRepository rgaSnapshotRepository;

	@Autowired
	private RgaOperationRepository rgaOperationRepository;

	@Autowired
	private RgaPersistenceService rgaPersistenceService;

	@Autowired
	private RgaAsyncPersistenceCoordinator asyncPersistenceCoordinator;

	@Autowired
	private DocumentCollaborationManager collaborationManager;

	@Autowired
	private SyncPerformanceMetrics syncPerformanceMetrics;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private DocumentSerializer documentSerializer;

	@Autowired
	private ObjectMapper objectMapper;

	private User userA;
	private User userB;
	private Workspace workspace;
	private WorkspaceFile fileOne;
	private WorkspaceFile fileTwo;
	private WebSocketStompClient stompClient;

	@BeforeEach
	void setUp() {
		rgaOperationRepository.deleteAll();
		rgaSnapshotRepository.deleteAll();
		rgaDocumentRepository.deleteAll();
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();
		syncPerformanceMetrics.reset();

		Instant now = Instant.now();
		userA = userRepository.save(new User("perfA", "perfa@example.com", "hash", now, now, true));
		userB = userRepository.save(new User("perfB", "perfb@example.com", "hash", now, now, true));

		Workspace ws = new Workspace(
				"Perf Space",
				"Benchmark workspace",
				userA.getId(),
				List.of(
						new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(userB.getId(), userB.getUsername(), userB.getEmail(), WorkspaceRole.MEMBER, now)),
				now,
				now);
		workspace = workspaceRepository.save(ws);

		fileOne = workspaceFileRepository.save(new WorkspaceFile(
				workspace.getId(), "Bench.java", "/Bench.java", null, WorkspaceFileType.FILE,
				"java", "base", 1L, userA.getId(), userA.getId(), now, now));
		fileTwo = workspaceFileRepository.save(new WorkspaceFile(
				workspace.getId(), "Other.java", "/Other.java", null, WorkspaceFileType.FILE,
				"java", "OTHER", 1L, userA.getId(), userA.getId(), now, now));

		var wsContainer = jakarta.websocket.ContainerProvider.getWebSocketContainer();
		wsContainer.setDefaultMaxTextMessageBufferSize(3 * 1024 * 1024);
		stompClient = new WebSocketStompClient(new StandardWebSocketClient(wsContainer));
		stompClient.setInboundMessageSizeLimit(3 * 1024 * 1024);
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());
	}

	@AfterEach
	void tearDown() {
		asyncPersistenceCoordinator.flushAll(5_000L);
		collaborationManager.evictWorkspaceSessions(workspace.getId());
		if (stompClient != null) {
			stompClient.stop();
		}
	}

	@Test
	void batchesLarge350CharPasteUnderSubSecondAndMaintainsConvergenceAndDurability() throws Exception {
		ClientHandle clientA = connectJoinAndSync(userA, workspace.getId(), fileOne.getId());
		ClientHandle clientB = connectJoinAndSync(userB, workspace.getId(), fileOne.getId());
		ClientHandle clientBFileTwo = connectJoinAndSync(userB, workspace.getId(), fileTwo.getId());
		syncDocSession(clientBFileTwo, workspace.getId(), fileTwo.getId());
		clientBFileTwo.inbox.clear();

		CrdtDocumentSession repA = syncDocSession(clientA, workspace.getId(), fileOne.getId());
		CrdtDocumentSession repB = syncDocSession(clientB, workspace.getId(), fileOne.getId());
		assertThat(repA.getVisibleText()).isEqualTo("base");
		assertThat(repB.getVisibleText()).isEqualTo("base");

		// Simulate pasting 350 characters (split into frontend chunk sizes of 100 ops)
		String pasteText = ("line_payload_for_benchmark_test_1234567890\n").repeat(8) + "TAIL12";
		assertThat(pasteText).hasSize(350);
		List<CrdtOperation> ops = repA.insert(4, pasteText);
		assertThat(ops).hasSize(350);

		long startNanos = System.nanoTime();
		for (int i = 0; i < ops.size(); i += 100) {
			List<CrdtOperation> chunk = ops.subList(i, Math.min(i + 100, ops.size()));
			clientA.session.send("/app/ws", WsEnvelope.of(
					"batch-" + i,
					WsMessageType.DOCUMENT_OPERATION_BATCH,
					workspace.getId(),
					null,
					Instant.now(),
					Map.of("documentId", fileOne.getId(), "operations", chunk)));
		}

		// Client B receives remote updates via batch frames rapidly
		int receivedRemoteOps = 0;
		long remoteDoneNanos = 0L;
		long deadline = System.currentTimeMillis() + 5_000L;
		while (receivedRemoteOps < 350 && System.currentTimeMillis() < deadline) {
			WsEnvelope env = clientB.inbox.poll(250, TimeUnit.MILLISECONDS);
			if (env == null) {
				continue;
			}
			if (env.type() == WsMessageType.DOCUMENT_OPERATION_BATCH) {
				@SuppressWarnings("unchecked")
				List<Map<String, Object>> rawOps = (List<Map<String, Object>>) env.payload().get("operations");
				for (Map<String, Object> raw : rawOps) {
					CrdtOperation op = objectMapper.convertValue(raw, CrdtOperation.class);
					repB.applyOperation(op);
					receivedRemoteOps++;
				}
				if (receivedRemoteOps >= 350) {
					remoteDoneNanos = System.nanoTime();
				}
			} else if (env.type() == WsMessageType.DOCUMENT_OPERATION) {
				CrdtOperation op = objectMapper.convertValue(env.payload().get("operation"), CrdtOperation.class);
				repB.applyOperation(op);
				receivedRemoteOps++;
				if (receivedRemoteOps >= 350) {
					remoteDoneNanos = System.nanoTime();
				}
			}
		}

		// Client A receives persisted=true batch acks strictly after MongoDB writes complete
		int ackedOps = 0;
		long ackDoneNanos = 0L;
		deadline = System.currentTimeMillis() + 5_000L;
		while (ackedOps < 350 && System.currentTimeMillis() < deadline) {
			WsEnvelope ack = clientA.inbox.poll(250, TimeUnit.MILLISECONDS);
			if (ack == null) {
				continue;
			}
			if (ack.type() == WsMessageType.DOCUMENT_OPERATION_BATCH_ACK) {
				assertThat(ack.payload().get("persisted")).isEqualTo(true);
				assertThat(ack.payload().get("status")).isEqualTo("ACCEPTED_AND_ROUTED");
				@SuppressWarnings("unchecked")
				List<String> opIds = (List<String>) ack.payload().get("operationIds");
				ackedOps += opIds.size();
			} else if (ack.type() == WsMessageType.DOCUMENT_OPERATION_ACK) {
				assertThat(ack.payload().get("persisted")).isEqualTo(true);
				ackedOps += 1;
			}
			if (ackedOps >= 350) {
				ackDoneNanos = System.nanoTime();
			}
		}

		double remoteMs = (remoteDoneNanos - startNanos) / 1_000_000.0;
		double persistAckMs = (ackDoneNanos - startNanos) / 1_000_000.0;

		assertThat(receivedRemoteOps).isEqualTo(350);
		assertThat(ackedOps).isEqualTo(350);
		assertThat(remoteMs).isLessThan(1_000.0);
		assertThat(persistAckMs).isLessThan(2_000.0);
		assertThat(repB.getVisibleText()).isEqualTo(repA.getVisibleText()).isEqualTo("base" + pasteText);

		// Multi-file isolation: unrelated fileTwo must receive zero operations
		List<WsEnvelope> fileTwoOps = clientBFileTwo.inbox.stream()
				.filter(e -> e.type() == WsMessageType.DOCUMENT_OPERATION
						|| e.type() == WsMessageType.DOCUMENT_OPERATION_BATCH)
				.toList();
		assertThat(fileTwoOps).isEmpty();

		// Evict session & verify cold MongoDB recovery matches exact 354-char content
		assertThat(asyncPersistenceCoordinator.flushDocument(workspace.getId(), fileOne.getId(), 5_000L)).isTrue();
		collaborationManager.evictWorkspaceSessions(workspace.getId());
		var recovered = rgaPersistenceService.recoverDocumentSession(fileOne);
		assertThat(recovered.crdtSession().getVisibleText()).isEqualTo("base" + pasteText);

		SyncPerformanceMetrics.Snapshot snap = syncPerformanceMetrics.snapshot();
		assertThat(snap.operationsPersisted()).isEqualTo(350L);
		assertThat(snap.persistedBatches()).isLessThanOrEqualTo(4L);
		assertThat(snap.pendingQueueDepth()).isZero();
		assertThat(snap.failedPersistenceWrites()).isZero();

		System.out.printf(
				"[PERF_BENCHMARK] 350-char batch sync: remoteDoneMs=%.2f ms, persistAckMs=%.2f ms, batches=%d, queueDepth=%d%n",
				remoteMs, persistAckMs, snap.persistedBatches(), snap.pendingQueueDepth());

		clientA.session.disconnect();
		clientB.session.disconnect();
		clientBFileTwo.session.disconnect();
	}

	@Test
	void demonstratesSequentialSingleOpVsBatchedMongoPersistenceSpeedup() {
		String singleDocFileId = fileTwo.getId();
		CrdtDocumentSession singleSession = CrdtDocumentSession.create(singleDocFileId, "bench-single");
		List<CrdtOperation> singleOps = singleSession.insert(0, "s".repeat(100));

		long singleStartNanos = System.nanoTime();
		for (CrdtOperation op : singleOps) {
			rgaPersistenceService.persistAcceptedOperations(
					workspace.getId(), singleDocFileId, List.of(op), null, userA.getId(), "bench-single");
		}
		double single100Ms = (System.nanoTime() - singleStartNanos) / 1_000_000.0;

		String batchDocFileId = fileOne.getId();
		CrdtDocumentSession batchSession = CrdtDocumentSession.create(batchDocFileId, "bench-batch");
		List<CrdtOperation> batchOps = batchSession.insert(0, "b".repeat(100));

		long batchStartNanos = System.nanoTime();
		var batchOutcome = rgaPersistenceService.persistAcceptedOperations(
				workspace.getId(), batchDocFileId, batchOps, null, userA.getId(), "bench-batch");
		double batch100Ms = (System.nanoTime() - batchStartNanos) / 1_000_000.0;

		assertThat(batchOutcome.durable()).isTrue();
		assertThat(batchOutcome.newlyPersistedCount()).isEqualTo(100);
		assertThat(batch100Ms).isLessThan(single100Ms);
		System.out.printf(
				"[PERF_BENCHMARK] 100 ops Mongo persistence: sequential_1x100=%.2f ms vs single_batch_100=%.2f ms (speedup=%.1fx)%n",
				single100Ms, batch100Ms, single100Ms / Math.max(0.01, batch100Ms));
	}

	@Test
	void coalescesRapidSingleKeystrokeBurstAndConvergesConcurrentTwoClientEdits() throws Exception {
		ClientHandle clientA = connectJoinAndSync(userA, workspace.getId(), fileOne.getId());
		ClientHandle clientB = connectJoinAndSync(userB, workspace.getId(), fileOne.getId());
		CrdtDocumentSession repA = syncDocSession(clientA, workspace.getId(), fileOne.getId());
		CrdtDocumentSession repB = syncDocSession(clientB, workspace.getId(), fileOne.getId());

		// Concurrent single-op rapid bursts from both clients
		List<CrdtOperation> opsA = new ArrayList<>();
		for (int i = 0; i < 40; i++) {
			opsA.addAll(repA.insert(repA.getVisibleLength(), "a"));
		}
		List<CrdtOperation> opsB = new ArrayList<>();
		for (int i = 0; i < 40; i++) {
			opsB.addAll(repB.insert(repB.getVisibleLength(), "b"));
		}

		List<Long> remoteLatenciesMs = Collections.synchronizedList(new ArrayList<>());
		for (CrdtOperation op : opsA) {
			clientA.session.send("/app/ws", WsEnvelope.of(
					"ka-" + op.operationId(),
					WsMessageType.DOCUMENT_OPERATION,
					workspace.getId(),
					null,
					Instant.now(),
					Map.of(
							"documentId", fileOne.getId(),
							"operationId", op.operationId(),
							"operationType", op.type().name(),
							"operation", op)));
		}
		for (CrdtOperation op : opsB) {
			clientB.session.send("/app/ws", WsEnvelope.of(
					"kb-" + op.operationId(),
					WsMessageType.DOCUMENT_OPERATION,
					workspace.getId(),
					null,
					Instant.now(),
					Map.of(
							"documentId", fileOne.getId(),
							"operationId", op.operationId(),
							"operationType", op.type().name(),
							"operation", op)));
		}

		drainSingleClient(clientA, repA, 40, 40, remoteLatenciesMs);
		drainSingleClient(clientB, repB, 40, 40, remoteLatenciesMs);

		assertThat(repA.getVisibleText()).isEqualTo(repB.getVisibleText()).hasSize(84);
		assertThat(asyncPersistenceCoordinator.flushDocument(workspace.getId(), fileOne.getId(), 5_000L)).isTrue();

		SyncPerformanceMetrics.Snapshot snap = syncPerformanceMetrics.snapshot();
		assertThat(snap.operationsPersisted()).isEqualTo(80L);
		// Write-behind coalescing collapses 80 single-keystroke WS messages into significantly fewer DB writes
		assertThat(snap.persistedBatches()).isLessThan(80L);
		assertThat(snap.pendingQueueDepth()).isZero();
		assertThat(snap.ackLatency().p95Ms()).isLessThan(2_000.0);

		clientA.session.disconnect();
		clientB.session.disconnect();
	}

	private void drainSingleClient(
			ClientHandle client,
			CrdtDocumentSession replica,
			int expectedAcks,
			int expectedRemoteOps,
			List<Long> latenciesOut) throws Exception {
		int acks = 0;
		int remote = 0;
		long deadline = System.currentTimeMillis() + 8_000L;
		while ((acks < expectedAcks || remote < expectedRemoteOps) && System.currentTimeMillis() < deadline) {
			WsEnvelope env = client.inbox.poll(200, TimeUnit.MILLISECONDS);
			if (env == null) {
				continue;
			}
			if (env.type() == WsMessageType.DOCUMENT_OPERATION_ACK) {
				assertThat(env.payload().get("persisted")).isEqualTo(true);
				acks++;
			} else if (env.type() == WsMessageType.DOCUMENT_OPERATION) {
				CrdtOperation op = objectMapper.convertValue(env.payload().get("operation"), CrdtOperation.class);
				replica.applyOperation(op);
				remote++;
				if (env.timestamp() != null) {
					latenciesOut.add(Math.max(0L, System.currentTimeMillis() - env.timestamp().toEpochMilli()));
				}
			}
		}
		assertThat(acks).isEqualTo(expectedAcks);
		assertThat(remote).isEqualTo(expectedRemoteOps);
	}

	private ClientHandle connectJoinAndSync(User user, String workspaceId, String fileId) throws Exception {
		String token = jwtService.generateAccessToken(user);
		BlockingQueue<WsEnvelope> inbox = new LinkedBlockingQueue<>();
		StompHeaders headers = new StompHeaders();
		headers.add("Authorization", "Bearer " + token);

		StompSession session = stompClient
				.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), headers,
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
					inbox.offer(objectMapper.convertValue(payload, WsEnvelope.class));
				}
			}
		});
		session.subscribe("/topic/rooms/" + workspaceId, new StompFrameHandler() {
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
				"conn-" + user.getUsername() + "-" + System.nanoTime(),
				WsMessageType.CONNECTED,
				null,
				null,
				Instant.now(),
				Map.of()));
		WsEnvelope connAck = awaitMatching(inbox, e -> e.type() == WsMessageType.CONNECTION_ACK);
		String connId = String.valueOf(connAck.payload().get("connectionId"));

		session.send("/app/ws", WsEnvelope.of(
				"join-" + connId, WsMessageType.JOIN_ROOM, workspaceId, null, Instant.now(),
				Map.of("roomId", workspaceId)));
		awaitMatching(inbox, e -> e.type() == WsMessageType.ROOM_JOINED);

		return new ClientHandle(session, inbox, connId);
	}

	private CrdtDocumentSession syncDocSession(ClientHandle client, String workspaceId, String fileId) throws Exception {
		client.session.send("/app/ws", WsEnvelope.of(
				"sync-" + client.connectionId + "-" + fileId,
				WsMessageType.DOCUMENT_SYNC_REQUEST,
				workspaceId,
				null,
				Instant.now(),
				Map.of("documentId", fileId, "replicaId", client.connectionId, "versionVector", Map.of())));
		WsEnvelope syncResp = awaitMatching(client.inbox,
				e -> e.type() == WsMessageType.DOCUMENT_SYNC_RESPONSE && fileId.equals(e.payload().get("documentId")));
		String snapshotJson = String.valueOf(syncResp.payload().get("snapshotJson"));
		CrdtDocumentSession imported = documentSerializer.importJson(snapshotJson);
		long maxCounter = Math.max(
				imported.getReplicaState().localCounter(),
				imported.getDocumentState().stream().mapToLong(el -> el.id().getCounter()).max().orElse(0L));

		CrdtDocumentSession bound = CrdtDocumentSession.create(fileId, client.connectionId);
		List<CrdtOperation> bootstrapInserts = new ArrayList<>();
		List<CrdtOperation> bootstrapDeletes = new ArrayList<>();
		for (CrdtElement el : imported.getDocumentState()) {
			bootstrapInserts.add(CrdtOperation.insert(
					el.id().toString(), fileId, el.id(), el.predecessorId(), el.value()));
			if (el.deleted()) {
				bootstrapDeletes.add(CrdtOperation.delete(
						"boot-del-" + el.id(), fileId, el.id(), el.id()));
			}
		}
		bound.applyOperations(bootstrapInserts);
		bound.applyOperations(bootstrapDeletes);
		if (maxCounter > bound.replicaManager().getLocalCounter()) {
			bound.replicaManager().markApplied("sync-floor-" + maxCounter,
					new ElementId(maxCounter, "server-floor"));
		}
		return bound;
	}

	private static WsEnvelope awaitMatching(BlockingQueue<WsEnvelope> inbox, Predicate<WsEnvelope> predicate)
			throws InterruptedException {
		long deadline = System.currentTimeMillis() + 5_000L;
		while (System.currentTimeMillis() < deadline) {
			WsEnvelope env = inbox.poll(100, TimeUnit.MILLISECONDS);
			if (env != null && predicate.test(env)) {
				return env;
			}
		}
		throw new AssertionError("Timed out awaiting expected STOMP envelope");
	}

	private record ClientHandle(StompSession session, BlockingQueue<WsEnvelope> inbox, String connectionId) {
	}
}
