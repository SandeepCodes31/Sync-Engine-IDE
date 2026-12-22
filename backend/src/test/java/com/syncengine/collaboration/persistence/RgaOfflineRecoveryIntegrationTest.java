package com.syncengine.collaboration.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.syncengine.collaboration.persistence.repository.RgaDocumentRepository;
import com.syncengine.collaboration.persistence.repository.RgaOperationRepository;
import com.syncengine.collaboration.persistence.repository.RgaSnapshotRepository;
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

/**
 * Phase 14 backend integration tests verifying cross-connection offline CRDT replay,
 * user-scoped replica identity enforcement, concurrent online/offline merge convergence,
 * duplicate operation idempotency after lost ACKs, and MongoDB recovery.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class RgaOfflineRecoveryIntegrationTest {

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
	private JwtService jwtService;

	@Autowired
	private DocumentSerializer documentSerializer;

	@Autowired
	private DocumentCollaborationManager collaborationManager;

	@Autowired
	private ObjectMapper objectMapper;

	private User userA;
	private User userB;
	private Workspace workspace;
	private WorkspaceFile file;
	private WebSocketStompClient stompClient;

	@BeforeEach
	void setUp() {
		rgaOperationRepository.deleteAll();
		rgaSnapshotRepository.deleteAll();
		rgaDocumentRepository.deleteAll();
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();

		Instant now = Instant.now();
		userA = userRepository.save(new User("offline_a", "offline_a@example.com", "hash", now, now, true));
		userB = userRepository.save(new User("offline_b", "offline_b@example.com", "hash", now, now, true));

		workspace = workspaceRepository.save(new Workspace(
				"Phase14 Offline Workspace",
				"Offline recovery verification",
				userA.getId(),
				List.of(
						new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(userB.getId(), userB.getUsername(), userB.getEmail(), WorkspaceRole.MEMBER, now)),
				now,
				now));

		file = workspaceFileRepository.save(new WorkspaceFile(
				workspace.getId(),
				"App.tsx",
				"/App.tsx",
				null,
				WorkspaceFileType.FILE,
				"typescript",
				"const x = 1;",
				1L,
				userA.getId(),
				userA.getId(),
				now,
				now));

		collaborationManager.evictWorkspaceSessions(workspace.getId());
		stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());
	}

	@AfterEach
	void tearDown() {
		if (stompClient != null) {
			stompClient.stop();
		}
		if (workspace != null) {
			collaborationManager.evictWorkspaceSessions(workspace.getId());
		}
	}

	@Test
	void offlineEditsFromUserReplicaConvergeAcrossNewConnectionAndPersistInMongo() throws Exception {
		String roomId = workspace.getId();
		String fileId = file.getId();
		String replicaAId = "u-" + userA.getId() + "-dev1";
		String replicaBId = "u-" + userB.getId() + "-dev1";

		// 1. Both users sync initial document
		ClientHarness clientA1 = connectClient(userA, roomId);
		ClientHarness clientB = connectClient(userB, roomId);
		CrdtDocumentSession localA = syncDocument(clientA1, roomId, fileId, replicaAId);
		CrdtDocumentSession localB = syncDocument(clientB, roomId, fileId, replicaBId);
		assertThat(localA.getVisibleText()).isEqualTo("const x = 1;");
		assertThat(localB.getVisibleText()).isEqualTo("const x = 1;");

		// 2. Client A goes offline (browser closes / disconnects completely)
		clientA1.session.disconnect();

		// 3. Client B edits online while A is offline
		List<CrdtOperation> onlineOpsB = localB.insert(localB.getVisibleLength(), " //B");
		sendOperations(clientB, roomId, fileId, onlineOpsB);
		drainMessages(clientB, localB, onlineOpsB.size(), 0);
		assertThat(localB.getVisibleText()).isEqualTo("const x = 1; //B");

		// 4. Offline Client A edits using saved user-scoped replica ID
		List<CrdtOperation> offlineOpsA = localA.insert(0, "/*A*/ ");
		assertThat(localA.getVisibleText()).isEqualTo("/*A*/ const x = 1;");

		// 5. Client A reopens browser on a brand-new WebSocket connection, syncs, and replays offline ops
		ClientHarness clientA2 = connectClient(userA, roomId);
		CrdtDocumentSession recoveredA = syncDocument(clientA2, roomId, fileId, replicaAId);
		// Apply recoveredA's server state into localA + apply offline ops seamlessly as DocumentSession does
		reconcileInto(localA, recoveredA);

		sendOperations(clientA2, roomId, fileId, offlineOpsA);
		drainMessages(clientA2, localA, offlineOpsA.size(), 0);
		drainMessages(clientB, localB, 0, offlineOpsA.size());

		String expectedConverged = "/*A*/ const x = 1; //B";
		assertThat(localA.getVisibleText()).isEqualTo(expectedConverged);
		assertThat(localB.getVisibleText()).isEqualTo(expectedConverged);
		assertThat(collaborationManager.getAuthoritativeVisibleText(roomId, fileId)).contains(expectedConverged);

		// 6. Evict in-memory collaboration session (simulating backend restart) and verify MongoDB recovery
		collaborationManager.evictWorkspaceSessions(roomId);
		ClientHarness clientVerify = connectClient(userA, roomId);
		CrdtDocumentSession postRestartA = syncDocument(clientVerify, roomId, fileId, replicaAId);
		assertThat(postRestartA.getVisibleText()).isEqualTo(expectedConverged);

		clientB.session.disconnect();
		clientA2.session.disconnect();
		clientVerify.session.disconnect();
	}

	@Test
	void rejectsCrossUserScopedReplicaSpoofingAndPreservesIdempotencyOnLostAck() throws Exception {
		String roomId = workspace.getId();
		String fileId = file.getId();
		String userAReplica = "u-" + userA.getId() + "-laptop";
		String userBReplica = "u-" + userB.getId() + "-desktop";

		ClientHarness clientA = connectClient(userA, roomId);
		ClientHarness clientB = connectClient(userB, roomId);

		CrdtDocumentSession localA = syncDocument(clientA, roomId, fileId, userAReplica);
		syncDocument(clientB, roomId, fileId, userBReplica);

		// Security: User B attempts to replay an operation claiming User A's scoped replica ID
		List<CrdtOperation> spoofedOps = localA.insert(localA.getVisibleLength(), "_SPOOF");
		sendOperations(clientB, roomId, fileId, spoofedOps);

		WsEnvelope errorEnv = awaitType(clientB.inbox, WsMessageType.ROOM_ERROR);
		assertThat(errorEnv.payload().get("code")).isEqualTo("REPLICA_IDENTITY_MISMATCH");
		assertThat(collaborationManager.getAuthoritativeVisibleText(roomId, fileId))
				.contains("const x = 1;");

		// Lost ACK simulation: User A sends valid offline operation on connection 1,
		// then replays the exact same operation on connection 2 -> DUPLICATE_IGNORED, persisted=true
		List<CrdtOperation> validOpsA = CrdtDocumentSession.create(fileId, userAReplica)
				.insert(0, "//ok\n");
		// Build a fresh op with matching base replica state
		CrdtDocumentSession senderReplica = syncDocument(clientA, roomId, fileId, userAReplica);
		validOpsA = senderReplica.insert(senderReplica.getVisibleLength(), " //valid");

		sendOperations(clientA, roomId, fileId, validOpsA);
		drainMessages(clientA, senderReplica, validOpsA.size(), 0);
		assertThat(collaborationManager.getAuthoritativeVisibleText(roomId, fileId))
				.contains("const x = 1; //valid");
		long opCountAfterFirst = rgaOperationRepository.count();

		// Reconnect as User A on brand-new connection and replay same offline queue after simulated lost ACK
		clientA.session.disconnect();
		ClientHarness clientARetry = connectClient(userA, roomId);
		syncDocument(clientARetry, roomId, fileId, userAReplica);
		sendOperations(clientARetry, roomId, fileId, validOpsA);

		int dupAcks = 0;
		long deadline = System.currentTimeMillis() + 5000;
		while (dupAcks < validOpsA.size() && System.currentTimeMillis() < deadline) {
			WsEnvelope env = clientARetry.inbox.poll(250, TimeUnit.MILLISECONDS);
			if (env != null && env.type() == WsMessageType.DOCUMENT_OPERATION_ACK) {
				assertThat(env.payload().get("status")).isEqualTo("DUPLICATE_IGNORED");
				assertThat(env.payload().get("persisted")).isEqualTo(true);
				dupAcks++;
			}
		}
		assertThat(dupAcks).isEqualTo(validOpsA.size());
		assertThat(rgaOperationRepository.count()).isEqualTo(opCountAfterFirst);
		assertThat(collaborationManager.getAuthoritativeVisibleText(roomId, fileId))
				.contains("const x = 1; //valid");

		clientB.session.disconnect();
		clientARetry.session.disconnect();
	}

	private void reconcileInto(CrdtDocumentSession target, CrdtDocumentSession serverState) {
		for (CrdtElement el : serverState.getDocumentState()) {
			target.applyOperation(CrdtOperation.insert(
					el.id().toString(), file.getId(), el.id(), el.predecessorId(), el.value()));
			if (el.deleted()) {
				target.applyOperation(CrdtOperation.delete(
						"rec-del-" + el.id(), file.getId(), el.id(), el.id()));
			}
		}
	}

	private ClientHarness connectClient(User user, String roomId) throws Exception {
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
				"conn-" + user.getUsername() + "-" + System.nanoTime(),
				WsMessageType.CONNECTED, null, null, Instant.now(), Map.of()));
		WsEnvelope ack = awaitType(inbox, WsMessageType.CONNECTION_ACK);
		String connId = String.valueOf(ack.payload().get("connectionId"));

		session.send("/app/ws", WsEnvelope.of(
				"join-" + user.getUsername() + "-" + System.nanoTime(),
				WsMessageType.JOIN_ROOM, roomId, null, Instant.now(), Map.of("roomId", roomId)));
		awaitType(inbox, WsMessageType.ROOM_JOINED);

		return new ClientHarness(session, inbox, connId);
	}

	private CrdtDocumentSession syncDocument(
			ClientHarness client, String roomId, String fileId, String requestedReplicaId) throws Exception {
		client.session.send("/app/ws", WsEnvelope.of(
				"sync-" + UUID.randomUUID(),
				WsMessageType.DOCUMENT_SYNC_REQUEST,
				roomId,
				null,
				Instant.now(),
				Map.of("documentId", fileId, "replicaId", requestedReplicaId, "versionVector", Map.of())));

		WsEnvelope syncResp = awaitType(client.inbox, WsMessageType.DOCUMENT_SYNC_RESPONSE);
		assertThat(syncResp.payload().get("accepted")).isEqualTo(true);
		String snapshotJson = String.valueOf(syncResp.payload().get("snapshotJson"));
		String boundReplicaId = String.valueOf(syncResp.payload().get("replicaId"));

		CrdtDocumentSession imported = documentSerializer.importJson(snapshotJson);
		long maxCounter = Math.max(
				imported.getReplicaState().localCounter(),
				imported.getDocumentState().stream().mapToLong(el -> el.id().getCounter()).max().orElse(0L));

		CrdtDocumentSession clientSession = CrdtDocumentSession.create(fileId, boundReplicaId);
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
		clientSession.applyOperations(bootstrapInserts);
		clientSession.applyOperations(bootstrapDeletes);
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

	private void drainMessages(
			ClientHarness client,
			CrdtDocumentSession localReplica,
			int expectedAcks,
			int expectedRemoteOps) throws Exception {
		int acksSeen = 0;
		int opsSeen = 0;
		long deadline = System.currentTimeMillis() + 6000;
		while ((acksSeen < expectedAcks || opsSeen < expectedRemoteOps)
				&& System.currentTimeMillis() < deadline) {
			WsEnvelope env = client.inbox.poll(250, TimeUnit.MILLISECONDS);
			if (env == null) {
				continue;
			}
			if (env.type() == WsMessageType.DOCUMENT_OPERATION_ACK) {
				String status = String.valueOf(env.payload().get("status"));
				if ("PENDING_DEPENDENCY".equals(status)) {
					continue;
				}
				assertThat(status).isIn("ACCEPTED_AND_ROUTED", "DUPLICATE_IGNORED");
				assertThat(env.payload().get("persisted")).isEqualTo(true);
				acksSeen++;
			} else if (env.type() == WsMessageType.DOCUMENT_OPERATION) {
				CrdtOperation remoteOp = objectMapper.convertValue(
						env.payload().get("operation"), CrdtOperation.class);
				localReplica.applyOperation(remoteOp);
				opsSeen++;
			}
		}
		assertThat(acksSeen).isEqualTo(expectedAcks);
		assertThat(opsSeen).isEqualTo(expectedRemoteOps);
	}

	private WsEnvelope awaitType(BlockingQueue<WsEnvelope> inbox, WsMessageType expected) throws Exception {
		long deadline = System.currentTimeMillis() + 5000;
		while (System.currentTimeMillis() < deadline) {
			WsEnvelope env = inbox.poll(300, TimeUnit.MILLISECONDS);
			if (env != null && env.type() == expected) {
				return env;
			}
		}
		throw new AssertionError("Timed out waiting for WebSocket message type " + expected);
	}

	private record ClientHarness(StompSession session, BlockingQueue<WsEnvelope> inbox, String connectionId) {
	}
}
