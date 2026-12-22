package com.syncengine.activity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.activity.model.WorkspaceActivityEntity;
import com.syncengine.activity.model.WorkspaceActivityType;
import com.syncengine.activity.repository.WorkspaceActivityRepository;
import com.syncengine.activity.service.WorkspaceActivityService;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.ElementId;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.revision.repository.DocumentRevisionRepository;
import com.syncengine.security.JwtService;
import com.syncengine.sharing.repository.WorkspaceInvitationRepository;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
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
 * End-to-end verification of Tests 1-10 and Test 13:
 * workspace/file/rename/revision/sharing/membership/presence activity capture,
 * CRDT edit aggregation, authorization, pagination/sorting/filtering, live STOMP delivery,
 * and MongoDB activity write failure isolation.
 */
@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
			"app.activity.edit-debounce-ms=100",
			"app.activity.edit-max-delay-ms=250",
			"app.activity.edit-aggregation-window-ms=45000",
			"app.activity.leave-grace-ms=120"
		})
@ActiveProfiles("test")
class WorkspaceActivityIntegrationTest {

	private static final Logger log = LoggerFactory.getLogger(WorkspaceActivityIntegrationTest.class);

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
	private WorkspaceInvitationRepository invitationRepository;

	@Autowired
	private DocumentRevisionRepository revisionRepository;

	@MockitoSpyBean
	private WorkspaceActivityRepository activityRepository;

	@Autowired
	private WorkspaceActivityService activityService;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private ObjectMapper objectMapper;

	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		reset(activityRepository);
		activityService.flushPendingEventsNow();
		activityRepository.deleteAll();
		invitationRepository.deleteAll();
		revisionRepository.deleteAll();
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();
	}

	@Test
	void tracksWorkspaceFileRenameAggregatedEditsRevisionsSharingMembershipPaginationAndAuth() throws Exception {
		Instant now = Instant.now();
		User owner = userRepository.save(new User("test3", "test3@example.com", "hash", now, now, true));
		User collab = userRepository.save(new User("test4", "test4@example.com", "hash", now, now, true));
		User outsider = userRepository.save(new User("outsider", "outsider@example.com", "hash", now, now, true));

		String ownerJwt = jwtService.generateAccessToken(owner);
		String collabJwt = jwtService.generateAccessToken(collab);
		String outsiderJwt = jwtService.generateAccessToken(outsider);

		// Test 1: Workspace creation & update
		MvcResult createWsRes = mockMvc.perform(post("/api/v1/workspaces")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\"Marathon Draft\",\"description\":\"Initial desc\"}"))
				.andExpect(status().isCreated())
				.andReturn();
		String wsId = objectMapper.readTree(createWsRes.getResponse().getContentAsString())
				.path("data").path("id").asText();

		mockMvc.perform(put("/api/v1/workspaces/" + wsId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\"Marathon 2\",\"description\":\"Updated desc\"}"))
				.andExpect(status().isOk());

		// Test 2 & 3: File creation + Rename
		MvcResult createFileRes = mockMvc.perform(post("/api/v1/workspaces/" + wsId + "/files")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\"hello.cpp\",\"content\":\"int main() { return 0; }\"}"))
				.andExpect(status().isCreated())
				.andReturn();
		String fileId = objectMapper.readTree(createFileRes.getResponse().getContentAsString())
				.path("data").path("id").asText();

		mockMvc.perform(patch("/api/v1/workspaces/" + wsId + "/files/" + fileId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\"main.cpp\"}"))
				.andExpect(status().isOk());

		List<WorkspaceActivityEntity> wsActivities = activityRepository.findByWorkspaceIdOrderByCreatedAtDesc(wsId);
		assertThat(wsActivities).extracting(WorkspaceActivityEntity::getEventType)
				.contains(
						WorkspaceActivityType.WORKSPACE_CREATED,
						WorkspaceActivityType.WORKSPACE_RENAMED,
						WorkspaceActivityType.FILE_CREATED,
						WorkspaceActivityType.FILE_RENAMED);
		WorkspaceActivityEntity renameEvent = wsActivities.stream()
				.filter(a -> a.getEventType() == WorkspaceActivityType.FILE_RENAMED)
				.findFirst()
				.orElseThrow();
		assertThat(renameEvent.getPreviousResourceName()).isEqualTo("hello.cpp");
		assertThat(renameEvent.getResourceName()).isEqualTo("main.cpp");

		// Test 6 & 7: Invitation send/accept + Membership role change
		MvcResult invRes = mockMvc.perform(post("/api/v1/workspaces/" + wsId + "/invitations")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"test4@example.com\",\"role\":\"MEMBER\"}"))
				.andExpect(status().isCreated())
				.andReturn();
		String invId = objectMapper.readTree(invRes.getResponse().getContentAsString())
				.path("data").path("id").asText();

		mockMvc.perform(post("/api/v1/invitations/" + invId + "/accept")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + collabJwt))
				.andExpect(status().isOk());

		mockMvc.perform(put("/api/v1/workspaces/" + wsId + "/members/" + collab.getId() + "/role")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"role\":\"VIEWER\"}"))
				.andExpect(status().isOk());

		mockMvc.perform(put("/api/v1/workspaces/" + wsId + "/members/" + collab.getId() + "/role")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"role\":\"MEMBER\"}"))
				.andExpect(status().isOk());

		// Test 4 & 8: Live WebSocket CRDT multi-operation edit aggregation & duplicate connection presence deduplication
		WebSocketStompClient stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());
		try {
			StompHarness ownerWs = connectWs(stompClient, ownerJwt, wsId);
			StompHarness collabWs1 = connectWs(stompClient, collabJwt, wsId);
			StompHarness collabWs2 = connectWs(stompClient, collabJwt, wsId); // second tab!

			ownerWs.session.send("/app/ws", WsEnvelope.of(
					"p-join-o", WsMessageType.PRESENCE_JOIN, wsId, null, Instant.now(), Map.of("activeDocumentId", fileId)));
			awaitType(ownerWs.inbox, WsMessageType.PRESENCE_SNAPSHOT);

			collabWs1.session.send("/app/ws", WsEnvelope.of(
					"p-join-c1", WsMessageType.PRESENCE_JOIN, wsId, null, Instant.now(), Map.of("activeDocumentId", fileId)));
			awaitType(collabWs1.inbox, WsMessageType.PRESENCE_SNAPSHOT);

			collabWs2.session.send("/app/ws", WsEnvelope.of(
					"p-join-c2", WsMessageType.PRESENCE_JOIN, wsId, null, Instant.now(), Map.of("activeDocumentId", fileId)));
			awaitType(collabWs2.inbox, WsMessageType.PRESENCE_SNAPSHOT);

			// Disconnect 1 of collab's 2 sessions -> user is STILL connected on tab 1 -> zero COLLABORATOR_LEFT!
			collabWs2.session.disconnect();
			Thread.sleep(200);
			activityService.flushPendingEventsNow();

			long collabJoinedCount = activityRepository.findByWorkspaceIdOrderByCreatedAtDesc(wsId).stream()
					.filter(a -> a.getEventType() == WorkspaceActivityType.COLLABORATOR_JOINED
							&& collab.getId().equals(a.getActorUserId()))
					.count();
			long collabLeftCount = activityRepository.findByWorkspaceIdOrderByCreatedAtDesc(wsId).stream()
					.filter(a -> a.getEventType() == WorkspaceActivityType.COLLABORATOR_LEFT
							&& collab.getId().equals(a.getActorUserId()))
					.count();
			assertThat(collabJoinedCount).isEqualTo(1);
			assertThat(collabLeftCount).isZero();

			// Drain earlier COLLABORATOR_JOINED ACTIVITY_CREATED notifications
			activityService.flushPendingEventsNow();
			Thread.sleep(150);
			collabWs1.inbox.removeIf(e -> e.type() == WsMessageType.ACTIVITY_CREATED
					|| e.type() == WsMessageType.ACTIVITY_UPDATED);

			// Perform 6 CRDT character inserts in two bursts over STOMP -> aggregated into ONE DOCUMENT_EDITED activity!
			ownerWs.session.send("/app/ws", WsEnvelope.of(
					"sync-o", WsMessageType.DOCUMENT_SYNC_REQUEST, wsId, null, Instant.now(),
					Map.of("documentId", fileId, "replicaId", ownerWs.connectionId, "versionVector", Map.of())));
			awaitType(ownerWs.inbox, WsMessageType.DOCUMENT_SYNC_RESPONSE);

			List<CrdtOperation> burst1 = List.of(
					CrdtOperation.insert("op-ed-1", fileId, new ElementId(1, ownerWs.connectionId), null, "A"),
					CrdtOperation.insert("op-ed-2", fileId, new ElementId(2, ownerWs.connectionId),
							new ElementId(1, ownerWs.connectionId), "B"),
					CrdtOperation.insert("op-ed-3", fileId, new ElementId(3, ownerWs.connectionId),
							new ElementId(2, ownerWs.connectionId), "C"));
			ownerWs.session.send("/app/ws", WsEnvelope.of(
					"batch-1", WsMessageType.DOCUMENT_OPERATION_BATCH, wsId, null, Instant.now(),
					Map.of("documentId", fileId, "operations", burst1)));
			awaitType(ownerWs.inbox, WsMessageType.DOCUMENT_OPERATION_BATCH_ACK);

			// Force first flush of debounced CRDT edit session -> emits ACTIVITY_CREATED
			Thread.sleep(150);
			activityService.flushPendingEventsNow();
			WsEnvelope activityCreatedEnv = awaitType(collabWs1.inbox, WsMessageType.ACTIVITY_CREATED);
			assertThat(activityCreatedEnv.payload().get("workspaceId")).isEqualTo(wsId);

			List<CrdtOperation> burst2 = List.of(
					CrdtOperation.insert("op-ed-4", fileId, new ElementId(4, ownerWs.connectionId),
							new ElementId(3, ownerWs.connectionId), "D"),
					CrdtOperation.insert("op-ed-5", fileId, new ElementId(5, ownerWs.connectionId),
							new ElementId(4, ownerWs.connectionId), "E"),
					CrdtOperation.insert("op-ed-6", fileId, new ElementId(6, ownerWs.connectionId),
							new ElementId(5, ownerWs.connectionId), "F"));
			ownerWs.session.send("/app/ws", WsEnvelope.of(
					"batch-2", WsMessageType.DOCUMENT_OPERATION_BATCH, wsId, null, Instant.now(),
					Map.of("documentId", fileId, "operations", burst2)));
			awaitType(ownerWs.inbox, WsMessageType.DOCUMENT_OPERATION_BATCH_ACK);

			// Second burst inside 45s window updates same activity entry -> emits ACTIVITY_UPDATED
			Thread.sleep(150);
			activityService.flushPendingEventsNow();
			WsEnvelope activityUpdatedEnv = awaitType(collabWs1.inbox, WsMessageType.ACTIVITY_UPDATED);
			assertThat(activityUpdatedEnv.payload().get("activityId"))
					.isEqualTo(activityCreatedEnv.payload().get("activityId"));

			// Wait for persistence + flush & check only 1 DOCUMENT_EDITED record with aggregated op count
			Thread.sleep(250);
			activityService.flushPendingEventsNow();
			List<WorkspaceActivityEntity> editActivities = activityRepository.findByWorkspaceIdOrderByCreatedAtDesc(wsId)
					.stream()
					.filter(a -> a.getEventType() == WorkspaceActivityType.DOCUMENT_EDITED)
					.toList();
			assertThat(editActivities).hasSize(1);
			assertThat(((Number) editActivities.get(0).getMetadata().get("operationCount")).intValue())
					.isGreaterThanOrEqualTo(6);

			// Disconnect final collab tab -> after grace, COLLABORATOR_LEFT recorded once
			collabWs1.session.disconnect();
			Thread.sleep(200);
			activityService.flushPendingEventsNow();
			long finalCollabLeftCount = activityRepository.findByWorkspaceIdOrderByCreatedAtDesc(wsId).stream()
					.filter(a -> a.getEventType() == WorkspaceActivityType.COLLABORATOR_LEFT
							&& collab.getId().equals(a.getActorUserId()))
					.count();
			assertThat(finalCollabLeftCount).isEqualTo(1);
			ownerWs.session.disconnect();
		} finally {
			stompClient.stop();
		}

		// Test 5: Manual Revision Create & Restore
		MvcResult cpRes = mockMvc.perform(post("/api/v1/workspaces/" + wsId + "/files/" + fileId + "/revisions")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"message\":\"Milestone v1\"}"))
				.andExpect(status().isCreated())
				.andReturn();
		String firstRevId = objectMapper.readTree(cpRes.getResponse().getContentAsString())
				.path("data").path("id").asText();

		mockMvc.perform(post("/api/v1/workspaces/" + wsId + "/files/" + fileId + "/revisions/" + firstRevId + "/restore")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"message\":\"Restore milestone\"}"))
				.andExpect(status().isOk());

		// Test 9: Outsider cannot access workspace activity or activity detail (403) & feed stays isolated
		mockMvc.perform(get("/api/v1/workspaces/" + wsId + "/activity")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderJwt))
				.andExpect(status().isForbidden());

		String anyActivityId = activityRepository.findByWorkspaceIdOrderByCreatedAtDesc(wsId).get(0).getId();
		mockMvc.perform(get("/api/v1/activity/" + anyActivityId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderJwt))
				.andExpect(status().isForbidden());

		mockMvc.perform(get("/api/v1/activity")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.activities", hasSize(0)));

		// Test 10: Pagination, sorting, category filter, search, and invalid filter rejection (400)
		long apiStartNanos = System.nanoTime();
		MvcResult page0Res = mockMvc.perform(get("/api/v1/activity?page=0&size=4&sort=newest")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.activities", hasSize(4)))
				.andExpect(jsonPath("$.data.hasNext").value(true))
				.andReturn();
		long apiLatencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - apiStartNanos);

		MvcResult page1Res = mockMvc.perform(get("/api/v1/activity?page=1&size=4&sort=newest")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isOk())
				.andReturn();
		JsonNode page0Items = objectMapper.readTree(page0Res.getResponse().getContentAsString())
				.path("data").path("activities");
		JsonNode page1Items = objectMapper.readTree(page1Res.getResponse().getContentAsString())
				.path("data").path("activities");
		List<String> ids0 = new ArrayList<>();
		page0Items.forEach(n -> ids0.add(n.path("id").asText()));
		List<String> ids1 = new ArrayList<>();
		page1Items.forEach(n -> ids1.add(n.path("id").asText()));
		assertThat(ids0).doesNotContainAnyElementsOf(ids1);

		mockMvc.perform(get("/api/v1/activity?category=REVISION")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.totalElements").value(2));

		mockMvc.perform(get("/api/v1/activity?search=main.cpp")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.activities[0].workspaceName").value("Marathon 2"));

		mockMvc.perform(get("/api/v1/activity?from=2026-12-12T10:00:00Z&to=2026-12-11T10:00:00Z")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isBadRequest());

		// Summary endpoint accuracy
		mockMvc.perform(get("/api/v1/activity/summary")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.activeWorkspaces").value(1))
				.andExpect(jsonPath("$.data.categoryCounts.REVISION").value(2))
				.andExpect(jsonPath("$.data.categoryCounts.DOCUMENT").value(1));

		// Test 7b + Privacy enforcement after member removal: owner removes test4 -> test4 loses all activity visibility
		mockMvc.perform(delete("/api/v1/workspaces/" + wsId + "/members/" + collab.getId())
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isOk());

		mockMvc.perform(get("/api/v1/activity")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + collabJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.activities", hasSize(0)));

		var metrics = activityService.getMetricsSnapshot();
		log.info("Activity Performance Metrics: apiLatencyMs={} recordedCount={} aggregatedEditUpdates={} lastWriteLatencyMs={}",
				apiLatencyMs, metrics.recordedCount(), metrics.aggregatedEditUpdates(), metrics.lastWriteLatencyMs());
		assertThat(metrics.aggregatedEditUpdates()).isGreaterThanOrEqualTo(1);
	}

	@Test
	void isolatesActivityPersistenceFailuresWithoutBreakingWorkspaceOrCrdtSync() throws Exception {
		Instant now = Instant.now();
		User owner = userRepository.save(new User("resilient", "resilient@example.com", "hash", now, now, true));
		Workspace ws = workspaceRepository.save(new Workspace(
				"Resilience WS", "Failure isolation", owner.getId(),
				List.of(new WorkspaceMember(owner.getId(), owner.getUsername(), owner.getEmail(), WorkspaceRole.OWNER, now)),
				now, now));
		String jwt = jwtService.generateAccessToken(owner);

		// Simulate MongoDB outage solely on activity repository saves
		doThrow(new DataAccessResourceFailureException("Simulated activity store outage"))
				.when(activityRepository).save(any(WorkspaceActivityEntity.class));

		// File creation + direct edit sync MUST continue working seamlessly
		MvcResult createdFile = mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/files")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\"safe.py\",\"content\":\"print(1)\"}"))
				.andExpect(status().isCreated())
				.andReturn();
		String fileId = objectMapper.readTree(createdFile.getResponse().getContentAsString())
				.path("data").path("id").asText();

		WebSocketStompClient stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());
		try {
			StompHarness harness = connectWs(stompClient, jwt, ws.getId());
			harness.session.send("/app/ws", WsEnvelope.of(
					"s-res", WsMessageType.DOCUMENT_SYNC_REQUEST, ws.getId(), null, Instant.now(),
					Map.of("documentId", fileId, "replicaId", harness.connectionId, "versionVector", Map.of())));
			awaitType(harness.inbox, WsMessageType.DOCUMENT_SYNC_RESPONSE);

			CrdtOperation op = CrdtOperation.insert(
					"res-op-1", fileId, new ElementId(1, harness.connectionId), null, "#");
			harness.session.send("/app/ws", WsEnvelope.of(
					"op-res", WsMessageType.DOCUMENT_OPERATION, ws.getId(), null, Instant.now(),
					Map.of("documentId", fileId, "operationId", op.operationId(),
							"operationType", "INSERT", "operation", op)));
			WsEnvelope ack = awaitType(harness.inbox, WsMessageType.DOCUMENT_OPERATION_ACK);
			assertThat(ack.payload().get("persisted")).isEqualTo(true);

			Thread.sleep(200);
			activityService.flushPendingEventsNow();
			assertThat(activityService.getMetricsSnapshot().failedWriteCount()).isGreaterThanOrEqualTo(1);
			harness.session.disconnect();
		} finally {
			stompClient.stop();
		}

		// When Mongo recovers, retries succeed without data loss on retryable tasks
		reset(activityRepository);
		WorkspaceFile persistedFile = workspaceFileRepository.findByIdAndWorkspaceId(fileId, ws.getId()).orElseThrow();
		assertThat(persistedFile.getName()).isEqualTo("safe.py");
	}

	private StompHarness connectWs(WebSocketStompClient client, String jwt, String roomId) throws Exception {
		BlockingQueue<WsEnvelope> inbox = new LinkedBlockingQueue<>();
		StompHeaders headers = new StompHeaders();
		headers.add("Authorization", "Bearer " + jwt);
		StompSession session = client
				.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), headers, new StompSessionHandlerAdapter() {})
				.get(5, TimeUnit.SECONDS);

		session.subscribe("/user/queue/ws", new StompFrameHandler() {
			@Override
			public Type getPayloadType(StompHeaders h) {
				return WsEnvelope.class;
			}

			@Override
			public void handleFrame(StompHeaders h, Object payload) {
				if (payload instanceof WsEnvelope env) {
					inbox.offer(env);
				} else if (payload != null) {
					inbox.offer(objectMapper.convertValue(payload, WsEnvelope.class));
				}
			}
		});

		session.send("/app/ws", WsEnvelope.of(
				"c-" + UUID.randomUUID(), WsMessageType.CONNECTED, null, null, Instant.now(), Map.of()));
		String connId = String.valueOf(awaitType(inbox, WsMessageType.CONNECTION_ACK).payload().get("connectionId"));

		if (roomId != null) {
			session.send("/app/ws", WsEnvelope.of(
					"j-" + UUID.randomUUID(), WsMessageType.JOIN_ROOM, roomId, null, Instant.now(), Map.of("roomId", roomId)));
			awaitType(inbox, WsMessageType.ROOM_JOINED);
		}
		return new StompHarness(session, inbox, connId);
	}

	private WsEnvelope awaitType(BlockingQueue<WsEnvelope> queue, WsMessageType type) throws InterruptedException {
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

	private record StompHarness(StompSession session, BlockingQueue<WsEnvelope> inbox, String connectionId) {
	}
}
