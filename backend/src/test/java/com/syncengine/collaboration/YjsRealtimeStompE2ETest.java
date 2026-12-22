package com.syncengine.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.dto.request.CrdtAwarenessUpdateRequest;
import com.syncengine.dto.request.CrdtJoinDocumentRequest;
import com.syncengine.dto.request.CrdtUpdateMessageRequest;
import com.syncengine.dto.response.CrdtProtocolMessageResponse;
import com.syncengine.dto.response.CrdtProtocolMessageType;
import com.syncengine.model.CrdtDocumentMetadata;
import com.syncengine.model.CrdtUpdateRecord;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.repository.CrdtDocumentMetadataRepository;
import com.syncengine.repository.CrdtSnapshotRepository;
import com.syncengine.repository.CrdtUpdateRecordRepository;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import com.syncengine.service.CrdtPersistenceService;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class YjsRealtimeStompE2ETest {

	@LocalServerPort
	private int port;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	@Autowired
	private WorkspaceFileRepository workspaceFileRepository;

	@Autowired
	private CrdtDocumentMetadataRepository metadataRepository;

	@Autowired
	private CrdtUpdateRecordRepository updateRepository;

	@Autowired
	private CrdtSnapshotRepository snapshotRepository;

	@Autowired
	private CrdtPersistenceService crdtPersistenceService;

	@Autowired
	private SyncPerformanceMetrics syncPerformanceMetrics;

	@Autowired
	private JwtService jwtService;

	private User userA;
	private User userB;
	private User viewerUser;
	private User outsiderUser;
	private Workspace workspace;
	private WorkspaceFile fileOne;
	private WorkspaceFile fileTwo;
	private WebSocketStompClient stompClient;

	@BeforeEach
	void setUp() {
		updateRepository.deleteAll();
		snapshotRepository.deleteAll();
		metadataRepository.deleteAll();
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();
		syncPerformanceMetrics.reset();

		Instant now = Instant.now();
		userA = userRepository.save(new User("yjsA", "yjsa@example.com", "hash", now, now, true));
		userB = userRepository.save(new User("yjsB", "yjsb@example.com", "hash", now, now, true));
		viewerUser = userRepository.save(new User("yjsViewer", "yjsv@example.com", "hash", now, now, true));
		outsiderUser = userRepository.save(new User("outsider", "outsider@example.com", "hash", now, now, true));

		workspace = workspaceRepository.save(new Workspace(
				"Yjs Realtime Space",
				"Real STOMP E2E test workspace",
				userA.getId(),
				List.of(
						new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(userB.getId(), userB.getUsername(), userB.getEmail(), WorkspaceRole.MEMBER, now),
						new WorkspaceMember(viewerUser.getId(), viewerUser.getUsername(), viewerUser.getEmail(), WorkspaceRole.VIEWER, now)),
				now,
				now));

		fileOne = workspaceFileRepository.save(new WorkspaceFile(
				workspace.getId(), "test1.java", "/test1.java", null, WorkspaceFileType.FILE,
				"java", "class Test1 {}", 1L, userA.getId(), userA.getId(), now, now));
		fileTwo = workspaceFileRepository.save(new WorkspaceFile(
				workspace.getId(), "test2.java", "/test2.java", null, WorkspaceFileType.FILE,
				"java", "class Test2 {}", 1L, userA.getId(), userA.getId(), now, now));

		var wsContainer = jakarta.websocket.ContainerProvider.getWebSocketContainer();
		wsContainer.setDefaultMaxTextMessageBufferSize(3 * 1024 * 1024);
		stompClient = new WebSocketStompClient(new StandardWebSocketClient(wsContainer));
		stompClient.setInboundMessageSizeLimit(3 * 1024 * 1024);
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());
	}

	@AfterEach
	void tearDown() {
		if (stompClient != null) {
			stompClient.stop();
		}
	}

	@Test
	void deliversRealtimeUpdatesBidirectionallyAndPersistsInMongoAcrossTwoAuthenticatedClients() throws Exception {
		StompHandle clientA = connectAndSubscribe(userA, "sess-a", workspace.getId(), fileOne.getId());
		StompHandle clientB = connectAndSubscribe(userB, "sess-b", workspace.getId(), fileOne.getId());
		StompHandle clientOtherFile = connectAndSubscribe(userB, "sess-b-file2", workspace.getId(), fileTwo.getId());

		try {
			String svB64 = Base64.getEncoder().encodeToString(new byte[] {0});
			clientA.session.send(
					"/app/workspaces/" + workspace.getId() + "/crdt/" + fileOne.getId() + "/join",
					new CrdtJoinDocumentRequest("sess-a", svB64));
			CrdtProtocolMessageResponse syncA = awaitMessage(
					clientA.inbox,
					msg -> msg.messageType() == CrdtProtocolMessageType.DOCUMENT_SYNC_RESPONSE
							&& "sess-a".equals(msg.targetClientSessionId()));
			assertThat(syncA.requiresSeedFromContent()).isEqualTo("class Test1 {}");

			clientB.session.send(
					"/app/workspaces/" + workspace.getId() + "/crdt/" + fileOne.getId() + "/join",
					new CrdtJoinDocumentRequest("sess-b", svB64));
			CrdtProtocolMessageResponse syncB = awaitMessage(
					clientB.inbox,
					msg -> msg.messageType() == CrdtProtocolMessageType.DOCUMENT_SYNC_RESPONSE
							&& "sess-b".equals(msg.targetClientSessionId()));
			assertThat(syncB.requiresSeedFromContent()).isNull();

			// Person B types update -> must persist in Mongo AND reach Person A promptly
			byte[] payloadB = "REALTIME_TEST_12345".getBytes(StandardCharsets.UTF_8);
			String payloadBB64 = Base64.getEncoder().encodeToString(payloadB);
			long tStartNanos = System.nanoTime();
			clientB.session.send(
					"/app/workspaces/" + workspace.getId() + "/crdt/" + fileOne.getId() + "/update",
					new CrdtUpdateMessageRequest("upd-b-1", payloadBB64, "sess-b"));

			CrdtProtocolMessageResponse ackB = awaitMessage(
					clientB.inbox,
					msg -> msg.messageType() == CrdtProtocolMessageType.DOCUMENT_SYNC_COMPLETE
							&& "upd-b-1".equals(msg.updateId())
							&& "sess-b".equals(msg.targetClientSessionId()));
			CrdtProtocolMessageResponse relayedToA = awaitMessage(
					clientA.inbox,
					msg -> msg.messageType() == CrdtProtocolMessageType.DOCUMENT_UPDATE
							&& "upd-b-1".equals(msg.updateId())
							&& "sess-b".equals(msg.clientSessionId()));
			double e2eMs = (System.nanoTime() - tStartNanos) / 1_000_000.0;

			assertThat(ackB.persisted()).isTrue();
			assertThat(ackB.sequence()).isEqualTo(1L);
			assertThat(relayedToA.updatePayloadBase64()).isEqualTo(payloadBB64);
			assertThat(relayedToA.sequence()).isEqualTo(1L);
			assertThat(e2eMs).isLessThan(1500.0);

			// Person A types update -> reaches Person B
			byte[] payloadA = "FROM_A_999".getBytes(StandardCharsets.UTF_8);
			String payloadAB64 = Base64.getEncoder().encodeToString(payloadA);
			clientA.session.send(
					"/app/workspaces/" + workspace.getId() + "/crdt/" + fileOne.getId() + "/update",
					new CrdtUpdateMessageRequest("upd-a-1", payloadAB64, "sess-a"));

			CrdtProtocolMessageResponse ackA = awaitMessage(
					clientA.inbox,
					msg -> msg.messageType() == CrdtProtocolMessageType.DOCUMENT_SYNC_COMPLETE
							&& "upd-a-1".equals(msg.updateId()));
			CrdtProtocolMessageResponse relayedToB = awaitMessage(
					clientB.inbox,
					msg -> msg.messageType() == CrdtProtocolMessageType.DOCUMENT_UPDATE
							&& "upd-a-1".equals(msg.updateId()));

			assertThat(ackA.sequence()).isEqualTo(2L);
			assertThat(relayedToB.updatePayloadBase64()).isEqualTo(payloadAB64);

			// File isolation: fileTwo topic received ZERO fileOne updates
			assertThat(clientOtherFile.inbox.poll(250, TimeUnit.MILLISECONDS)).isNull();

			// Verify durable MongoDB persistence
			List<CrdtUpdateRecord> persisted = updateRepository
					.findByDocumentIdAndSequenceGreaterThanOrderBySequenceAsc(
							CrdtPersistenceService.buildDocumentId(workspace.getId(), fileOne.getId()),
							0L);
			assertThat(persisted).hasSize(2);
			assertThat(persisted.get(0).getUpdateId()).isEqualTo("upd-b-1");
			assertThat(persisted.get(1).getUpdateId()).isEqualTo("upd-a-1");

			// Duplicate delivery returns idempotent ACK and emits no duplicate relay
			clientA.inbox.clear();
			clientB.inbox.clear();
			clientB.session.send(
					"/app/workspaces/" + workspace.getId() + "/crdt/" + fileOne.getId() + "/update",
					new CrdtUpdateMessageRequest("upd-b-1", payloadBB64, "sess-b"));
			CrdtProtocolMessageResponse dupAck = awaitMessage(
					clientB.inbox,
					msg -> msg.messageType() == CrdtProtocolMessageType.DOCUMENT_SYNC_COMPLETE
							&& "upd-b-1".equals(msg.updateId()));
			assertThat(dupAck.sequence()).isEqualTo(1L);
			assertThat(clientA.inbox.stream()
					.filter(m -> m.messageType() == CrdtProtocolMessageType.DOCUMENT_UPDATE))
					.isEmpty();
		} finally {
			clientA.disconnect();
			clientB.disconnect();
			clientOtherFile.disconnect();
		}
	}

	@Test
	void burstOfThirtyUpdatesRelaysAndPersistsAllSequentiallyViaAsyncCoordinator() throws Exception {
		StompHandle clientA = connectAndSubscribe(userA, "sess-burst-a", workspace.getId(), fileOne.getId());
		StompHandle clientB = connectAndSubscribe(userB, "sess-burst-b", workspace.getId(), fileOne.getId());
		try {
			final int count = 30;
			for (int i = 1; i <= count; i++) {
				byte[] payload = ("BURST_" + i).getBytes(StandardCharsets.UTF_8);
				clientA.session.send(
						"/app/workspaces/" + workspace.getId() + "/crdt/" + fileOne.getId() + "/update",
						new CrdtUpdateMessageRequest(
								"upd-burst-" + i,
								Base64.getEncoder().encodeToString(payload),
								"sess-burst-a"));
			}

			int acked = 0;
			long ackDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (acked < count && System.nanoTime() < ackDeadline) {
				CrdtProtocolMessageResponse msg = clientA.inbox.poll(200, TimeUnit.MILLISECONDS);
				if (msg != null
						&& msg.messageType() == CrdtProtocolMessageType.DOCUMENT_SYNC_COMPLETE
						&& msg.updateId() != null
						&& msg.updateId().startsWith("upd-burst-")) {
					acked++;
				}
			}
			assertThat(acked).isEqualTo(count);

			int relayed = 0;
			long relayDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (relayed < count && System.nanoTime() < relayDeadline) {
				CrdtProtocolMessageResponse msg = clientB.inbox.poll(200, TimeUnit.MILLISECONDS);
				if (msg != null
						&& msg.messageType() == CrdtProtocolMessageType.DOCUMENT_UPDATE
						&& msg.updateId() != null
						&& msg.updateId().startsWith("upd-burst-")) {
					relayed++;
				}
			}
			assertThat(relayed).isEqualTo(count);

			List<CrdtUpdateRecord> persisted = updateRepository
					.findByDocumentIdAndSequenceGreaterThanOrderBySequenceAsc(
							CrdtPersistenceService.buildDocumentId(workspace.getId(), fileOne.getId()),
							0L);
			assertThat(persisted).hasSize(count);
			assertThat(persisted.get(0).getSequence()).isEqualTo(1L);
			assertThat(persisted.get(count - 1).getSequence()).isEqualTo(count);
		} finally {
			clientA.disconnect();
			clientB.disconnect();
		}
	}

	@Test
	void relaysAwarenessUpdatesWithServerAuthenticatedIdentityAndEnforcesAccess() throws Exception {
		StompHandle clientA = connectAndSubscribe(userA, "sess-aw-a", workspace.getId(), fileOne.getId());
		StompHandle clientB = connectAndSubscribe(userB, "sess-aw-b", workspace.getId(), fileOne.getId());
		StompHandle clientFileTwo = connectAndSubscribe(userB, "sess-aw-f2", workspace.getId(), fileTwo.getId());
		try {
			byte[] awarenessBytes = new byte[] {1, 2, 3, 4, 5};
			String awarenessB64 = Base64.getEncoder().encodeToString(awarenessBytes);
			clientA.session.send(
					"/app/workspaces/" + workspace.getId() + "/crdt/" + fileOne.getId() + "/awareness",
					new CrdtAwarenessUpdateRequest(awarenessB64, "sess-aw-a", null, false));

			CrdtProtocolMessageResponse broadcastToB = awaitMessage(
					clientB.inbox,
					msg -> msg.messageType() == CrdtProtocolMessageType.AWARENESS_UPDATE
							&& "sess-aw-a".equals(msg.clientSessionId()));
			assertThat(broadcastToB.senderId()).isEqualTo(userA.getId());
			assertThat(broadcastToB.senderUsername()).isEqualTo(userA.getUsername());
			assertThat(broadcastToB.message()).startsWith("#").hasSize(7);
			assertThat(broadcastToB.updatePayloadBase64()).isEqualTo(awarenessB64);

			// File isolation: fileTwo never sees fileOne awareness frames
			assertThat(clientFileTwo.inbox.poll(250, TimeUnit.MILLISECONDS)).isNull();
		} finally {
			clientA.disconnect();
			clientB.disconnect();
			clientFileTwo.disconnect();
		}
	}

	@Test
	void viewerRejectionAndValidationFailureReturnActionableErrorInsteadOfHangingSender() throws Exception {
		StompHandle clientA = connectAndSubscribe(userA, "sess-a", workspace.getId(), fileOne.getId());
		StompHandle clientViewer = connectAndSubscribe(viewerUser, "sess-viewer", workspace.getId(), fileOne.getId());
		try {
			byte[] validBytes = "VIEWER_TRY".getBytes(StandardCharsets.UTF_8);
			String validB64 = Base64.getEncoder().encodeToString(validBytes);
			clientViewer.session.send(
					"/app/workspaces/" + workspace.getId() + "/crdt/" + fileOne.getId() + "/update",
					new CrdtUpdateMessageRequest("upd-v-1", validB64, "sess-viewer"));

			CrdtProtocolMessageResponse forbiddenErr = awaitMessage(
					clientViewer.inbox,
					msg -> msg.messageType() == CrdtProtocolMessageType.ERROR
							&& "upd-v-1".equals(msg.updateId()));
			assertThat(forbiddenErr.errorCode()).isEqualTo("FORBIDDEN");
			assertThat(forbiddenErr.targetClientSessionId()).isEqualTo("sess-viewer");

			// Malformed Base64 triggers @MessageExceptionHandler -> must emit ERROR with updateId so UI does not stall
			clientA.session.send(
					"/app/workspaces/" + workspace.getId() + "/crdt/" + fileOne.getId() + "/update",
					new CrdtUpdateMessageRequest("upd-bad-1", "!!!not-base64!!!", "sess-a"));
			CrdtProtocolMessageResponse badPayloadErr = awaitMessage(
					clientA.inbox,
					msg -> msg.messageType() == CrdtProtocolMessageType.ERROR
							&& "upd-bad-1".equals(msg.updateId())
							&& "sess-a".equals(msg.targetClientSessionId()));
			assertThat(badPayloadErr.errorCode()).isEqualTo("INVALID_MESSAGE");
		} finally {
			clientA.disconnect();
			clientViewer.disconnect();
		}
	}

	@Test
	void reclaimsSeedOwnershipWhenInitialClaimantDisconnectedBeforePersistingAnyUpdate() {
		String docId = CrdtPersistenceService.buildDocumentId(workspace.getId(), fileOne.getId());
		Instant stale = Instant.now().minusSeconds(10);
		metadataRepository.save(new CrdtDocumentMetadata(
				docId, workspace.getId(), fileOne.getId(), true, stale, stale));

		assertThat(crdtPersistenceService.claimInitialSeedOwnership(workspace.getId(), fileOne.getId()))
				.isTrue();
	}

	@Test
	void rejectsUnauthenticatedOrOutsiderStompConnections() throws Exception {
		String wsUrl = "ws://localhost:" + port + "/ws";
		StompHeaders connectHeaders = new StompHeaders();
		connectHeaders.add("Authorization", "Bearer " + jwtService.generateAccessToken(outsiderUser));
		StompSession outsiderSession = stompClient
				.connectAsync(wsUrl, new WebSocketHttpHeaders(), connectHeaders, new StompSessionHandlerAdapter() {})
				.get(5, TimeUnit.SECONDS);
		try {
			StompHandle outsiderSubscribed = connectAndSubscribeQuietly(outsiderSession, workspace.getId(), fileOne.getId());
			assertThat(outsiderSubscribed.inbox.poll(300, TimeUnit.MILLISECONDS)).isNull();
			assertThatThrownBy(() -> {
				StompHeaders unauthHeaders = new StompHeaders();
				stompClient.connectAsync(
						wsUrl, new WebSocketHttpHeaders(), unauthHeaders, new StompSessionHandlerAdapter() {})
						.get(3, TimeUnit.SECONDS);
			}).isInstanceOf(Exception.class);
		} finally {
			try {
				outsiderSession.disconnect();
			} catch (Exception ignored) {
				// Expected when server closed session upon rejecting unauthorized SUBSCRIBE
			}
		}
	}

	private StompHandle connectAndSubscribe(
			User user,
			String clientSessionId,
			String workspaceId,
			String fileId) throws Exception {
		String wsUrl = "ws://localhost:" + port + "/ws";
		StompHeaders connectHeaders = new StompHeaders();
		connectHeaders.add("Authorization", "Bearer " + jwtService.generateAccessToken(user));
		StompSession session = stompClient
				.connectAsync(wsUrl, new WebSocketHttpHeaders(), connectHeaders, new StompSessionHandlerAdapter() {})
				.get(5, TimeUnit.SECONDS);
		BlockingQueue<CrdtProtocolMessageResponse> inbox = new LinkedBlockingQueue<>();
		session.subscribe("/topic/workspaces/" + workspaceId + "/docs/" + fileId, new StompFrameHandler() {
			@Override
			public Type getPayloadType(StompHeaders headers) {
				return CrdtProtocolMessageResponse.class;
			}

			@Override
			public void handleFrame(StompHeaders headers, Object payload) {
				if (payload instanceof CrdtProtocolMessageResponse msg) {
					inbox.add(msg);
				}
			}
		});
		// Ensure broker registers subscription on session stripe
		Thread.sleep(60);
		return new StompHandle(session, inbox, clientSessionId);
	}

	private StompHandle connectAndSubscribeQuietly(
			StompSession session,
			String workspaceId,
			String fileId) {
		BlockingQueue<CrdtProtocolMessageResponse> inbox = new LinkedBlockingQueue<>();
		session.subscribe("/topic/workspaces/" + workspaceId + "/docs/" + fileId, new StompFrameHandler() {
			@Override
			public Type getPayloadType(StompHeaders headers) {
				return CrdtProtocolMessageResponse.class;
			}

			@Override
			public void handleFrame(StompHeaders headers, Object payload) {
				if (payload instanceof CrdtProtocolMessageResponse msg) {
					inbox.add(msg);
				}
			}
		});
		return new StompHandle(session, inbox, "outsider");
	}

	private static CrdtProtocolMessageResponse awaitMessage(
			BlockingQueue<CrdtProtocolMessageResponse> inbox,
			Predicate<CrdtProtocolMessageResponse> matcher) throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (System.nanoTime() < deadline) {
			CrdtProtocolMessageResponse msg = inbox.poll(200, TimeUnit.MILLISECONDS);
			if (msg != null && matcher.test(msg)) {
				return msg;
			}
		}
		throw new AssertionError("Timed out waiting for matching STOMP CRDT message");
	}

	private record StompHandle(
			StompSession session,
			BlockingQueue<CrdtProtocolMessageResponse> inbox,
			String clientSessionId) {
		void disconnect() {
			try {
				session.disconnect();
			} catch (Exception ignored) {
				// Ignore teardown
			}
		}
	}
}
