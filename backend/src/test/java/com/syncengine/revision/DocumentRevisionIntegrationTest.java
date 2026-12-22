package com.syncengine.revision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.collaboration.persistence.repository.RgaDocumentRepository;
import com.syncengine.collaboration.persistence.repository.RgaOperationRepository;
import com.syncengine.collaboration.persistence.repository.RgaSnapshotRepository;
import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.constants.ApiConstants;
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
import com.syncengine.revision.model.DocumentRevisionEntity;
import com.syncengine.revision.model.RevisionType;
import com.syncengine.revision.repository.DocumentRevisionRepository;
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
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Full Phase 15 integration suite backed by real MongoDB persistence, custom RGA CRDT
 * engine, STOMP WebSockets, security authorization, and Phase 14 offline sync replay.
 */
@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
				"app.revisions.auto-op-threshold=5",
				"app.revisions.inactivity-ms=60000",
				"app.revisions.max-interval-ms=60000"
		})
@ActiveProfiles("test")
class DocumentRevisionIntegrationTest {

	@LocalServerPort
	private int port;

	@Autowired
	private WebApplicationContext webApplicationContext;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	@Autowired
	private WorkspaceFileRepository workspaceFileRepository;

	@Autowired
	private DocumentRevisionRepository revisionRepository;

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

	private MockMvc mockMvc;
	private WebSocketStompClient stompClient;

	private User userA;
	private User userB;
	private User outsider;
	private Workspace workspaceA;
	private Workspace workspaceB;
	private String jwtA;
	private String jwtB;
	private String jwtOutsider;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();

		revisionRepository.deleteAll();
		rgaOperationRepository.deleteAll();
		rgaSnapshotRepository.deleteAll();
		rgaDocumentRepository.deleteAll();
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();

		Instant now = Instant.now();
		userA = userRepository.save(new User("rev_alice", "rev_alice@example.com", "hash", now, now, true));
		userB = userRepository.save(new User("rev_bob", "rev_bob@example.com", "hash", now, now, true));
		outsider = userRepository.save(new User("rev_out", "rev_out@example.com", "hash", now, now, true));

		jwtA = jwtService.generateAccessToken(userA);
		jwtB = jwtService.generateAccessToken(userB);
		jwtOutsider = jwtService.generateAccessToken(outsider);

		workspaceA = workspaceRepository.save(new Workspace(
				"Revision Alpha",
				"Phase 15 tests",
				userA.getId(),
				List.of(
						new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(userB.getId(), userB.getUsername(), userB.getEmail(), WorkspaceRole.MEMBER, now)),
				now,
				now));

		workspaceB = workspaceRepository.save(new Workspace(
				"Isolated Beta",
				"Cross workspace test",
				outsider.getId(),
				List.of(new WorkspaceMember(outsider.getId(), outsider.getUsername(), outsider.getEmail(), WorkspaceRole.OWNER, now)),
				now,
				now));

		stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());
	}

	@AfterEach
	void tearDown() {
		if (stompClient != null) {
			stompClient.stop();
		}
		if (workspaceA != null) {
			collaborationManager.evictWorkspaceSessions(workspaceA.getId());
		}
		if (workspaceB != null) {
			collaborationManager.evictWorkspaceSessions(workspaceB.getId());
		}
	}

	@Test
	void automaticCheckpointsManualCheckpointsDiffPaginationAndSecurityIsolation() throws Exception {
		// 1. Creating a file automatically produces Revision #1 (INITIAL)
		MvcResult createRes = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceA.getId() + "/files")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"name", "Main.ts",
								"content", "const init = true;"))))
				.andExpect(status().isCreated())
				.andReturn();
		String fileId = objectMapper.readTree(createRes.getResponse().getContentAsString())
				.path("data").path("id").asText();

		String baseUrl = ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceA.getId() + "/files/" + fileId + "/revisions";

		MvcResult initialList = mockMvc.perform(get(baseUrl)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.revisions", hasSize(1)))
				.andExpect(jsonPath("$.data.revisions[0].revisionNumber").value(1))
				.andExpect(jsonPath("$.data.revisions[0].type").value("INITIAL"))
				.andExpect(jsonPath("$.data.revisions[0].authorDisplayName").value("rev_alice"))
				.andReturn();
		String rev1Id = objectMapper.readTree(initialList.getResponse().getContentAsString())
				.path("data").path("revisions").get(0).path("id").asText();

		// 2. Named manual checkpoint (with sanitized XSS tags) & duplicate idempotency check
		MvcResult cpRes = mockMvc.perform(post(baseUrl)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"message", "<Before> implementing auth changes"))))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.type").value("MANUAL"))
				.andExpect(jsonPath("$.data.message").value("Before implementing auth changes"))
				.andReturn();
		String rev2Id = objectMapper.readTree(cpRes.getResponse().getContentAsString())
				.path("data").path("id").asText();

		// Duplicate manual checkpoint request with identical content & message does not create duplicate row
		mockMvc.perform(post(baseUrl)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"message", "Before implementing auth changes"))))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.id").value(rev2Id));

		// 3. Collaborative WebSocket edits (>=5 ops threshold) trigger automatic revision
		ClientHarness clientB = connectClient(userB, jwtB, workspaceA.getId());
		CrdtDocumentSession replicaB = syncDocument(clientB, workspaceA.getId(), fileId, clientB.connectionId);
		List<CrdtOperation> opsB = replicaB.insert(replicaB.getVisibleLength(), "\nhello");
		sendOperations(clientB, workspaceA.getId(), fileId, opsB);
		drainAcks(clientB, opsB.size());

		MvcResult afterAutoList = mockMvc.perform(get(baseUrl + "?page=0&size=2")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtB))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.revisions", hasSize(2)))
				.andExpect(jsonPath("$.data.hasNext").value(true))
				.andExpect(jsonPath("$.data.totalElements").value(3))
				.andExpect(jsonPath("$.data.revisions[0].revisionNumber").value(3))
				.andExpect(jsonPath("$.data.revisions[0].type").value("AUTO"))
				.andExpect(jsonPath("$.data.revisions[0].authorDisplayName").value("rev_bob"))
				.andReturn();
		String rev3Id = objectMapper.readTree(afterAutoList.getResponse().getContentAsString())
				.path("data").path("revisions").get(0).path("id").asText();

		// Pagination page 1 returns oldest remaining revision
		mockMvc.perform(get(baseUrl + "?page=1&size=2")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.revisions", hasSize(1)))
				.andExpect(jsonPath("$.data.hasNext").value(false))
				.andExpect(jsonPath("$.data.revisions[0].id").value(rev1Id));

		// 4. Preview & Diff compare
		mockMvc.perform(get(baseUrl + "/" + rev3Id)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.content").value("const init = true;\nhello"))
				.andExpect(jsonPath("$.data.integrityVerified").value(true));

		mockMvc.perform(get(baseUrl + "/compare?baseRevisionId=" + rev1Id + "&targetRevisionId=" + rev3Id)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.identical").value(false))
				.andExpect(jsonPath("$.data.addedLines").value(1));

		mockMvc.perform(get(baseUrl + "/compare?baseRevisionId=" + rev1Id + "&targetRevisionId=" + rev1Id)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.identical").value(true));

		// 5. Security: unauthorized user (401/403), invalid ID (400), cross-workspace isolation (403/404)
		mockMvc.perform(get(baseUrl)).andExpect(status().isUnauthorized());
		mockMvc.perform(get(baseUrl).header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtOutsider))
				.andExpect(status().isForbidden());
		mockMvc.perform(post(baseUrl + "/" + rev1Id + "/restore")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtOutsider))
				.andExpect(status().isForbidden());
		mockMvc.perform(get(baseUrl + "/not-an-object-id")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA))
				.andExpect(status().isBadRequest());
		mockMvc.perform(get(baseUrl + "/" + new ObjectId().toHexString())
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA))
				.andExpect(status().isNotFound());

		// Cross-workspace file + revision probing
		MvcResult otherFileRes = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceB.getId() + "/files")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtOutsider)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("name", "Secret.ts", "content", "secret"))))
				.andExpect(status().isCreated())
				.andReturn();
		String otherFileId = objectMapper.readTree(otherFileRes.getResponse().getContentAsString())
				.path("data").path("id").asText();

		mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceB.getId()
						+ "/files/" + otherFileId + "/revisions/" + rev1Id)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtOutsider))
				.andExpect(status().isNotFound());

		clientB.session.disconnect();
	}

	@Test
	void safeCrdtRestorationConvergesLiveCollaboratorsPreservesHistorySurvivesRestartAndIntegratesOfflineReplay()
			throws Exception {
		MvcResult createRes = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceA.getId() + "/files")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"name", "Collab.ts",
								"content", "v1"))))
				.andExpect(status().isCreated())
				.andReturn();
		String fileId = objectMapper.readTree(createRes.getResponse().getContentAsString())
				.path("data").path("id").asText();
		String revUrl = ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceA.getId() + "/files/" + fileId + "/revisions";

		ClientHarness clientA = connectClient(userA, jwtA, workspaceA.getId());
		ClientHarness clientB = connectClient(userB, jwtB, workspaceA.getId());
		CrdtDocumentSession replicaA = syncDocument(clientA, workspaceA.getId(), fileId, "u-" + userA.getId() + "-lap1");
		CrdtDocumentSession replicaB = syncDocument(clientB, workspaceA.getId(), fileId, "u-" + userB.getId() + "-desk");

		// Edit to "v1_step2" and create manual Revision #2
		List<CrdtOperation> ops2 = replicaA.insert(replicaA.getVisibleLength(), "_step2");
		sendOperations(clientA, workspaceA.getId(), fileId, ops2);
		drainAcksAndApplyRemote(clientA, replicaA, ops2.size(), 0);
		drainAcksAndApplyRemote(clientB, replicaB, 0, ops2.size());

		MvcResult cp2Res = mockMvc.perform(post(revUrl)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("message", "Stable step 2"))))
				.andExpect(status().isCreated())
				.andReturn();
		String rev2Id = objectMapper.readTree(cp2Res.getResponse().getContentAsString())
				.path("data").path("id").asText();

		// Now Bob introduces unwanted changes "_BAD" without triggering auto threshold (4 < 5)
		List<CrdtOperation> opsBug = replicaB.insert(replicaB.getVisibleLength(), "_BAD");
		sendOperations(clientB, workspaceA.getId(), fileId, opsBug);
		drainAcksAndApplyRemote(clientB, replicaB, opsBug.size(), 0);
		drainAcksAndApplyRemote(clientA, replicaA, 0, opsBug.size());
		assertThat(replicaA.getVisibleText()).isEqualTo("v1_step2_BAD");

		// Restore back to Revision #2 -> pre-restore snapshot preserved, RESTORATION revision created, live clients converge!
		MvcResult restoreRes = mockMvc.perform(post(revUrl + "/" + rev2Id + "/restore")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.content").value("v1_step2"))
				.andExpect(jsonPath("$.data.restoredRevision.type").value("RESTORATION"))
				.andExpect(jsonPath("$.data.preRestoreSafetyCheckpoint").isNotEmpty())
				.andReturn();
		JsonNode restoreJson = objectMapper.readTree(restoreRes.getResponse().getContentAsString()).path("data");
		int generatedRestoreOps = restoreJson.path("generatedOperationCount").asInt();
		assertThat(generatedRestoreOps).isGreaterThan(0);

		// Both connected peers receive restoration DOCUMENT_OPERATION frames over WebSocket cleanly
		drainAcksAndApplyRemote(clientA, replicaA, 0, generatedRestoreOps);
		drainAcksAndApplyRemote(clientB, replicaB, 0, generatedRestoreOps);
		assertThat(replicaA.getVisibleText()).isEqualTo("v1_step2");
		assertThat(replicaB.getVisibleText()).isEqualTo("v1_step2");

		// Continued collaborative editing AFTER restoration works cleanly!
		List<CrdtOperation> afterRestoreOps = replicaB.insert(replicaB.getVisibleLength(), "_next");
		sendOperations(clientB, workspaceA.getId(), fileId, afterRestoreOps);
		drainAcksAndApplyRemote(clientB, replicaB, afterRestoreOps.size(), 0);
		drainAcksAndApplyRemote(clientA, replicaA, 0, afterRestoreOps.size());
		assertThat(replicaA.getVisibleText()).isEqualTo("v1_step2_next");

		// Phase 14 offline edit replay -> offline ops acknowledged -> auto revision created cleanly
		clientA.session.disconnect();
		List<CrdtOperation> offlineOpsA = replicaA.insert(0, "OFF_"); // 4 ops + 5 total with "_next" = triggers auto!
		ClientHarness reconnectedA = connectClient(userA, jwtA, workspaceA.getId());
		CrdtDocumentSession syncedA = syncDocument(reconnectedA, workspaceA.getId(), fileId, "u-" + userA.getId() + "-lap1");
		sendOperations(reconnectedA, workspaceA.getId(), fileId, offlineOpsA);
		drainAcksAndApplyRemote(reconnectedA, syncedA, offlineOpsA.size(), 0);

		// Backend restart (evict in-memory sessions) -> both document content & full preserved history recover from MongoDB
		collaborationManager.evictWorkspaceSessions(workspaceA.getId());
		mockMvc.perform(get(revUrl + "?page=0&size=20")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.revisions", hasSize(org.hamcrest.Matchers.greaterThanOrEqualTo(4))));

		WorkspaceFile persistedFile = workspaceFileRepository.findById(fileId).orElseThrow();
		assertThat(persistedFile.getContent()).isNotBlank();

		List<DocumentRevisionEntity> allRevs = revisionRepository
				.findSummariesByWorkspaceIdAndFileId(workspaceA.getId(), fileId,
						org.springframework.data.domain.PageRequest.of(0, 20,
								org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.ASC, "revisionNumber")))
				.stream()
				.map(s -> revisionRepository.findById(s.getId()).orElseThrow())
				.toList();
		assertThat(allRevs.get(0).getRevisionNumber()).isEqualTo(1L);
		assertThat(allRevs).anyMatch(r -> r.getType() == RevisionType.RESTORATION && "v1_step2".equals(r.getContent()));
		assertThat(allRevs).anyMatch(r -> r.getType() == RevisionType.AUTO && "v1_step2_BAD".equals(r.getContent()));

		reconnectedA.session.disconnect();
		clientB.session.disconnect();
	}

	@Test
	void concurrentManualRevisionRequestsReceiveUniqueMonotonicRevisionNumbers() throws Exception {
		MvcResult createRes = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceA.getId() + "/files")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("name", "Concurrent.ts", "content", "init"))))
				.andExpect(status().isCreated())
				.andReturn();
		String fileId = objectMapper.readTree(createRes.getResponse().getContentAsString())
				.path("data").path("id").asText();
		String revUrl = ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceA.getId() + "/files/" + fileId + "/revisions";

		ExecutorService pool = Executors.newFixedThreadPool(4);
		List<Callable<Integer>> tasks = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			final int idx = i;
			tasks.add(() -> mockMvc.perform(post(revUrl)
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtA)
							.contentType(MediaType.APPLICATION_JSON)
							.content(objectMapper.writeValueAsString(Map.of("message", "Concurrent cp #" + idx))))
					.andReturn().getResponse().getStatus());
		}
		List<Future<Integer>> futures = pool.invokeAll(tasks);
		pool.shutdown();
		for (Future<Integer> f : futures) {
			assertThat(f.get()).isEqualTo(201);
		}
		assertThat(revisionRepository.countByDocumentId(workspaceA.getId() + ":" + fileId)).isEqualTo(7L);
	}

	private ClientHarness connectClient(User user, String jwt, String roomId) throws Exception {
		BlockingQueue<WsEnvelope> inbox = new LinkedBlockingQueue<>();
		StompHeaders connectHeaders = new StompHeaders();
		connectHeaders.add("Authorization", "Bearer " + jwt);

		StompSession session = stompClient
				.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), connectHeaders, new StompSessionHandlerAdapter() {})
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

	private CrdtDocumentSession syncDocument(ClientHarness client, String roomId, String fileId, String replicaId)
			throws Exception {
		client.session.send("/app/ws", WsEnvelope.of(
				"sync-" + UUID.randomUUID(),
				WsMessageType.DOCUMENT_SYNC_REQUEST,
				roomId,
				null,
				Instant.now(),
				Map.of("documentId", fileId, "replicaId", replicaId, "versionVector", Map.of())));

		WsEnvelope syncResp = awaitType(client.inbox, WsMessageType.DOCUMENT_SYNC_RESPONSE);
		String snapshotJson = String.valueOf(syncResp.payload().get("snapshotJson"));
		String boundReplicaId = String.valueOf(syncResp.payload().get("replicaId"));

		CrdtDocumentSession imported = documentSerializer.importJson(snapshotJson);
		long maxCounter = Math.max(
				imported.getReplicaState().localCounter(),
				imported.getDocumentState().stream().mapToLong(el -> el.id().getCounter()).max().orElse(0L));

		CrdtDocumentSession localSession = CrdtDocumentSession.create(fileId, boundReplicaId);
		List<CrdtOperation> ins = new ArrayList<>();
		List<CrdtOperation> dels = new ArrayList<>();
		for (CrdtElement el : imported.getDocumentState()) {
			ins.add(CrdtOperation.insert(el.id().toString(), fileId, el.id(), el.predecessorId(), el.value()));
			if (el.deleted()) {
				dels.add(CrdtOperation.delete("boot-del-" + el.id(), fileId, el.id(), el.id()));
			}
		}
		localSession.applyOperations(ins);
		localSession.applyOperations(dels);
		if (maxCounter > localSession.replicaManager().getLocalCounter()) {
			localSession.replicaManager().markApplied("sync-floor-" + maxCounter,
					new ElementId(maxCounter, "server-floor"));
		}
		return localSession;
	}

	private void sendOperations(ClientHarness client, String roomId, String fileId, List<CrdtOperation> ops) {
		for (CrdtOperation op : ops) {
			client.session.send("/app/ws", WsEnvelope.of(
					"op-" + UUID.randomUUID(),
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

	private void drainAcks(ClientHarness client, int expectedAcks) throws Exception {
		drainAcksAndApplyRemote(client, null, expectedAcks, 0);
	}

	private void drainAcksAndApplyRemote(
			ClientHarness client, CrdtDocumentSession replica, int expectedAcks, int expectedOps) throws Exception {
		int acks = 0;
		int ops = 0;
		long deadline = System.currentTimeMillis() + 6000;
		while ((acks < expectedAcks || ops < expectedOps) && System.currentTimeMillis() < deadline) {
			WsEnvelope env = client.inbox.poll(250, TimeUnit.MILLISECONDS);
			if (env == null) continue;
			if (env.type() == WsMessageType.DOCUMENT_OPERATION_ACK) {
				String status = String.valueOf(env.payload().get("status"));
				if ("PENDING_DEPENDENCY".equals(status)) continue;
				assertThat(status).isIn("ACCEPTED_AND_ROUTED", "DUPLICATE_IGNORED");
				assertThat(env.payload().get("persisted")).isEqualTo(true);
				acks++;
			} else if (env.type() == WsMessageType.DOCUMENT_OPERATION && replica != null) {
				CrdtOperation remoteOp = objectMapper.convertValue(env.payload().get("operation"), CrdtOperation.class);
				replica.applyOperation(remoteOp);
				ops++;
			}
		}
		assertThat(acks).isEqualTo(expectedAcks);
		assertThat(ops).isEqualTo(expectedOps);
	}

	private WsEnvelope awaitType(BlockingQueue<WsEnvelope> inbox, WsMessageType expected) throws Exception {
		long deadline = System.currentTimeMillis() + 5000;
		while (System.currentTimeMillis() < deadline) {
			WsEnvelope env = inbox.poll(250, TimeUnit.MILLISECONDS);
			if (env != null && env.type() == expected) {
				return env;
			}
		}
		throw new AssertionError("Timed out waiting for " + expected);
	}

	private record ClientHarness(StompSession session, BlockingQueue<WsEnvelope> inbox, String connectionId) {
	}
}
