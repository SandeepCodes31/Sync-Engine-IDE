package com.syncengine.collaboration;

import static org.assertj.core.api.Assertions.assertThat;

import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.crdt.model.CrdtElement;
import com.syncengine.crdt.model.CrdtOperation;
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
class RealtimeCollaborativeEditingIntegrationTest {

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
	private DocumentSerializer documentSerializer;

	@Autowired
	private DocumentCollaborationManager collaborationManager;

	@Autowired
	private ObjectMapper objectMapper;

	private User userA;
	private User userB;
	private User userC;
	private User outsider;
	private Workspace sharedWorkspace;
	private WorkspaceFile fileOne;
	private WorkspaceFile fileTwo;
	private WebSocketStompClient stompClient;

	@BeforeEach
	void setUp() {
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();

		Instant now = Instant.now();
		userA = userRepository.save(new User("collab_a", "collab_a@example.com", "hash", now, now, true));
		userB = userRepository.save(new User("collab_b", "collab_b@example.com", "hash", now, now, true));
		userC = userRepository.save(new User("collab_c", "collab_c@example.com", "hash", now, now, true));
		outsider = userRepository.save(new User("collab_out", "collab_out@example.com", "hash", now, now, true));

		sharedWorkspace = workspaceRepository.save(new Workspace(
				"Phase10 Collab Workspace",
				"Real-time CRDT room",
				userA.getId(),
				List.of(
						new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(userB.getId(), userB.getUsername(), userB.getEmail(), WorkspaceRole.MEMBER, now),
						new WorkspaceMember(userC.getId(), userC.getUsername(), userC.getEmail(), WorkspaceRole.MEMBER, now)),
				now,
				now));

		fileOne = workspaceFileRepository.save(new WorkspaceFile(
				sharedWorkspace.getId(),
				"index.ts",
				"/index.ts",
				null,
				WorkspaceFileType.FILE,
				"typescript",
				"ABC",
				1L,
				userA.getId(),
				userA.getId(),
				now,
				now));

		fileTwo = workspaceFileRepository.save(new WorkspaceFile(
				sharedWorkspace.getId(),
				"other.ts",
				"/other.ts",
				null,
				WorkspaceFileType.FILE,
				"typescript",
				"OTHER",
				1L,
				userA.getId(),
				userA.getId(),
				now,
				now));

		collaborationManager.evictWorkspaceSessions(sharedWorkspace.getId());
		stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());
	}

	@AfterEach
	void tearDown() {
		if (stompClient != null) {
			stompClient.stop();
		}
		if (sharedWorkspace != null) {
			collaborationManager.evictWorkspaceSessions(sharedWorkspace.getId());
		}
	}

	@Test
	void convergesAcrossTwoAndThreeConcurrentClientsLateJoinReconnectFileIsolationAndSecurity() throws Exception {
		String roomId = sharedWorkspace.getId();
		String fileId = fileOne.getId();
		String otherFileId = fileTwo.getId();

		// Connect A, B, and Outsider
		ClientHarness clientA = connectClient(userA, roomId);
		ClientHarness clientB = connectClient(userB, roomId);
		ClientHarness clientOut = connectUnauthorizedClient(outsider);

		// Outsider cannot sync with unauthorized workspace/file
		clientOut.session.send("/app/ws", WsEnvelope.of(
				"out-sync", WsMessageType.DOCUMENT_SYNC_REQUEST, roomId, null, Instant.now(),
				Map.of("documentId", fileId, "replicaId", clientOut.connectionId, "versionVector", Map.of())));
		WsEnvelope outErr = awaitType(clientOut.inbox, WsMessageType.ROOM_ERROR);
		assertThat(outErr.payload().get("code")).isEqualTo("NOT_IN_ROOM");

		// A and B open fileOne via DOCUMENT_SYNC_REQUEST -> receive initial "ABC" snapshot
		CrdtDocumentSession replicaA = syncDocument(clientA, roomId, fileId);
		CrdtDocumentSession replicaB = syncDocument(clientB, roomId, fileId);
		assertThat(replicaA.getVisibleText()).isEqualTo("ABC");
		assertThat(replicaB.getVisibleText()).isEqualTo("ABC");

		// Scenario 1 + 2: Concurrent same-location edit on "ABC" (index 1: A inserts 'X', B inserts 'Y')
		List<CrdtOperation> opsA = replicaA.insert(1, "X");
		List<CrdtOperation> opsB = replicaB.insert(1, "Y");

		sendOperations(clientA, roomId, fileId, opsA);
		sendOperations(clientB, roomId, fileId, opsB);

		drainAndApplyRemoteOperations(clientA, replicaA, opsA.size(), opsB.size());
		drainAndApplyRemoteOperations(clientB, replicaB, opsB.size(), opsA.size());

		assertThat(replicaA.getVisibleText()).isEqualTo(replicaB.getVisibleText());
		assertThat(collaborationManager.getAuthoritativeVisibleText(roomId, fileId))
				.contains(replicaA.getVisibleText());
		String afterTwoPeers = replicaA.getVisibleText();
		assertThat(afterTwoPeers).contains("X").contains("Y").startsWith("A").endsWith("BC");

		// Duplicate delivery check: replay opsA[0] -> server returns DUPLICATE_IGNORED, text unchanged
		sendOperations(clientA, roomId, fileId, List.of(opsA.get(0)));
		WsEnvelope dupAck = awaitType(clientA.inbox, WsMessageType.DOCUMENT_OPERATION_ACK);
		assertThat(dupAck.payload().get("status")).isEqualTo("DUPLICATE_IGNORED");
		assertThat(collaborationManager.getAuthoritativeVisibleText(roomId, fileId)).contains(afterTwoPeers);

		// Late-joining Client C connects after concurrent edits and receives converged state + future edits
		ClientHarness clientC = connectClient(userC, roomId);
		CrdtDocumentSession replicaC = syncDocument(clientC, roomId, fileId);
		assertThat(replicaC.getVisibleText()).isEqualTo(afterTwoPeers);

		// Scenario 5: Three clients edit simultaneously and converge
		List<CrdtOperation> waveA = replicaA.insert(0, "/*A*/");
		List<CrdtOperation> waveB = replicaB.insert(replicaB.getVisibleLength(), ";");
		List<CrdtOperation> waveC = replicaC.delete(replicaC.getVisibleLength() - 1, 1); // delete 'C' concurrently

		sendOperations(clientA, roomId, fileId, waveA);
		sendOperations(clientB, roomId, fileId, waveB);
		sendOperations(clientC, roomId, fileId, waveC);

		drainAndApplyRemoteOperations(clientA, replicaA, waveA.size(), waveB.size() + waveC.size());
		drainAndApplyRemoteOperations(clientB, replicaB, waveB.size(), waveA.size() + waveC.size());
		drainAndApplyRemoteOperations(clientC, replicaC, waveC.size(), waveA.size() + waveB.size());

		String threePeerText = replicaA.getVisibleText();
		assertThat(replicaB.getVisibleText()).isEqualTo(threePeerText);
		assertThat(replicaC.getVisibleText()).isEqualTo(threePeerText);
		assertThat(collaborationManager.getAuthoritativeVisibleText(roomId, fileId)).contains(threePeerText);

		// File Isolation: Client C also opens fileTwo ("OTHER"), modifies it -> A/B editing fileOne stay isolated
		ClientHarness clientBFileTwo = connectClient(userB, roomId);
		CrdtDocumentSession replicaCFile2 = syncDocument(clientBFileTwo, roomId, otherFileId);
		assertThat(replicaCFile2.getVisibleText()).isEqualTo("OTHER");
		List<CrdtOperation> file2Ops = replicaCFile2.insert(5, "_MOD");
		sendOperations(clientBFileTwo, roomId, otherFileId, file2Ops);
		drainAndApplyRemoteOperations(clientBFileTwo, replicaCFile2, file2Ops.size(), 0);
		assertThat(replicaA.getVisibleText()).isEqualTo(threePeerText);
		assertThat(collaborationManager.getAuthoritativeVisibleText(roomId, otherFileId)).contains("OTHER_MOD");

		// Reconnection catch-up: Client B disconnects, A adds " //final", B reconnects & re-syncs
		clientB.session.disconnect();
		List<CrdtOperation> offlineEditsByA = replicaA.insert(replicaA.getVisibleLength(), " //final");
		sendOperations(clientA, roomId, fileId, offlineEditsByA);
		drainAndApplyRemoteOperations(clientA, replicaA, offlineEditsByA.size(), 0);
		drainAndApplyRemoteOperations(clientC, replicaC, 0, offlineEditsByA.size());

		ClientHarness reconnectedB = connectClient(userB, roomId);
		CrdtDocumentSession recoveredReplicaB = syncDocument(reconnectedB, roomId, fileId);
		assertThat(recoveredReplicaB.getVisibleText()).isEqualTo(replicaA.getVisibleText());
		assertThat(recoveredReplicaB.getVisibleText()).isEqualTo(replicaC.getVisibleText());

		// DOCUMENT_LEAVE stops further fileOne broadcasts to C without leaving room
		clientC.session.send("/app/ws", WsEnvelope.of(
				"leave-doc-c", WsMessageType.DOCUMENT_LEAVE, roomId, null, Instant.now(),
				Map.of("documentId", fileId)));
		Thread.sleep(150);
		clientC.inbox.clear();

		List<CrdtOperation> afterLeaveOps = replicaA.insert(replicaA.getVisibleLength(), "!");
		sendOperations(clientA, roomId, fileId, afterLeaveOps);
		drainAndApplyRemoteOperations(clientA, replicaA, afterLeaveOps.size(), 0);
		drainAndApplyRemoteOperations(reconnectedB, recoveredReplicaB, 0, afterLeaveOps.size());
		assertThat(recoveredReplicaB.getVisibleText()).isEqualTo(replicaA.getVisibleText());
		assertThat(clientC.inbox.poll(250, TimeUnit.MILLISECONDS)).isNull();

		clientA.session.disconnect();
		reconnectedB.session.disconnect();
		clientBFileTwo.session.disconnect();
		clientC.session.disconnect();
		clientOut.session.disconnect();
	}

	private ClientHarness connectClient(User user, String roomId) throws Exception {
		ClientHarness harness = connectUnauthorizedClient(user);
		harness.session.send("/app/ws", WsEnvelope.of(
				"join-" + user.getUsername(), WsMessageType.JOIN_ROOM, roomId, null, Instant.now(),
				Map.of("roomId", roomId)));
		awaitType(harness.inbox, WsMessageType.ROOM_JOINED);
		return harness;
	}

	private ClientHarness connectUnauthorizedClient(User user) throws Exception {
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
				WsMessageType.CONNECTED,
				null,
				null,
				Instant.now(),
				Map.of()));
		WsEnvelope ack = awaitType(inbox, WsMessageType.CONNECTION_ACK);
		String connId = String.valueOf(ack.payload().get("connectionId"));
		return new ClientHarness(session, inbox, connId);
	}

	private CrdtDocumentSession syncDocument(ClientHarness client, String roomId, String fileId) throws Exception {
		client.session.send("/app/ws", WsEnvelope.of(
				"sync-" + client.connectionId + "-" + fileId,
				WsMessageType.DOCUMENT_SYNC_REQUEST,
				roomId,
				null,
				Instant.now(),
				Map.of("documentId", fileId, "replicaId", client.connectionId, "versionVector", Map.of())));

		WsEnvelope syncResp = awaitType(client.inbox, WsMessageType.DOCUMENT_SYNC_RESPONSE);
		assertThat(syncResp.payload().get("accepted")).isEqualTo(true);
		String snapshotJson = String.valueOf(syncResp.payload().get("snapshotJson"));
		String boundReplicaId = String.valueOf(syncResp.payload().get("replicaId"));

		// Initialize client replica preserving server elements/tombstones while keeping unique client replicaId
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
		// Ensure client's next generated ID strictly exceeds imported snapshot counters
		if (maxCounter > clientSession.replicaManager().getLocalCounter()) {
			clientSession.replicaManager().markApplied("sync-floor-" + maxCounter,
					new com.syncengine.crdt.model.ElementId(maxCounter, "server-floor"));
		}
		return clientSession;
	}

	private void sendOperations(ClientHarness client, String roomId, String fileId, List<CrdtOperation> ops) {
		for (CrdtOperation op : ops) {
			client.session.send("/app/ws", WsEnvelope.of(
					"opmsg-" + java.util.UUID.randomUUID(),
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

	private void drainAndApplyRemoteOperations(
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
				assertThat(status).isEqualTo("ACCEPTED_AND_ROUTED");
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
