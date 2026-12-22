package com.syncengine.performance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.chat.model.ChatMessageEntity;
import com.syncengine.chat.model.ChatMessageType;
import com.syncengine.chat.repository.ChatMessageRepository;
import com.syncengine.chat.repository.ChatReadPositionRepository;
import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.collaboration.persistence.model.RgaOperationEntity;
import com.syncengine.collaboration.persistence.repository.RgaDocumentRepository;
import com.syncengine.collaboration.persistence.repository.RgaOperationRepository;
import com.syncengine.collaboration.persistence.repository.RgaSnapshotRepository;
import com.syncengine.collaboration.persistence.service.RgaAsyncPersistenceCoordinator;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService;
import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.constants.ApiConstants;
import com.syncengine.crdt.model.CrdtElement;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.ElementId;
import com.syncengine.crdt.serializer.DocumentSerializer;
import com.syncengine.crdt.service.CrdtDocumentSession;
import com.syncengine.execution.sandbox.SandboxCommandExecutor;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.ContainerExecutionResult;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.ContainerExecutionSpec;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.SandboxProbeResult;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.repository.RefreshTokenRepository;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.revision.model.DocumentRevisionEntity;
import com.syncengine.revision.repository.DocumentRevisionRepository;
import com.syncengine.security.JwtService;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import jakarta.servlet.http.Cookie;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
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
 * Phase 19 comprehensive performance benchmark suite covering REST APIs, WebSocket STOMP
 * concurrency ramp, CRDT convergence & large-paste latencies, batch-size comparisons, MongoDB
 * query explain plans, workspace chat fan-out & cursor pagination, code execution concurrency
 * (with mocked Docker sandbox executor), and failure/recovery scenarios.
 */
@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
				"app.security.login-max-attempts=1000",
				"app.security.register-max-attempts=1000",
				"app.security.refresh-max-attempts=1000",
				"app.security.workspace-create-max-requests=1000",
				"app.websocket.max-connections-per-user=50",
				"app.websocket.max-messages-per-window=20000",
				"app.chat.rate-limit-max-messages=5000",
				"app.execution.max-submissions-per-window=500",
				"app.execution.max-pending-per-user=10",
				"app.execution.capability-cache-ms=1000"
		})
@ActiveProfiles("test")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class Phase19PerformanceBenchmarkTest {

	private static final Set<String> ALL_IMAGES = Set.of(
			"eclipse-temurin:21-jdk-alpine",
			"python:3.12-alpine",
			"gcc:14-bookworm",
			"node:22-alpine");

	@LocalServerPort
	private int port;

	@Autowired
	private WebApplicationContext webApplicationContext;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private RefreshTokenRepository refreshTokenRepository;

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
	private ChatMessageRepository chatMessageRepository;

	@Autowired
	private ChatReadPositionRepository chatReadPositionRepository;

	@Autowired
	private DocumentRevisionRepository revisionRepository;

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
	private PasswordEncoder passwordEncoder;

	@Autowired
	private DocumentSerializer documentSerializer;

	@Autowired
	private MongoTemplate mongoTemplate;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoBean
	private SandboxCommandExecutor sandboxCommandExecutor;

	private MockMvc mockMvc;
	private WebSocketStompClient stompClient;
	private User owner;
	private User member;
	private Workspace workspace;
	private WorkspaceFile file;
	private String ownerJwt;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();

		chatReadPositionRepository.deleteAll();
		chatMessageRepository.deleteAll();
		revisionRepository.deleteAll();
		rgaOperationRepository.deleteAll();
		rgaSnapshotRepository.deleteAll();
		rgaDocumentRepository.deleteAll();
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		refreshTokenRepository.deleteAll();
		userRepository.deleteAll();
		syncPerformanceMetrics.reset();

		Instant now = Instant.now();
		owner = userRepository.save(new User(
				"perf_owner",
				"perf_owner@example.com",
				passwordEncoder.encode("Benchmark123"),
				now,
				now,
				true));
		member = userRepository.save(new User(
				"perf_member",
				"perf_member@example.com",
				passwordEncoder.encode("Benchmark123"),
				now,
				now,
				true));
		ownerJwt = jwtService.generateAccessToken(owner);

		workspace = workspaceRepository.save(new Workspace(
				"Phase 19 Benchmark WS",
				"Benchmark workspace",
				owner.getId(),
				List.of(
						new WorkspaceMember(owner.getId(), owner.getUsername(), owner.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(member.getId(), member.getUsername(), member.getEmail(), WorkspaceRole.MEMBER, now)),
				now,
				now));

		file = workspaceFileRepository.save(new WorkspaceFile(
				workspace.getId(),
				"Bench.java",
				"/Bench.java",
				null,
				WorkspaceFileType.FILE,
				"java",
				"base",
				1L,
				owner.getId(),
				owner.getId(),
				now,
				now));

		var wsContainer = jakarta.websocket.ContainerProvider.getWebSocketContainer();
		wsContainer.setDefaultMaxTextMessageBufferSize(4 * 1024 * 1024);
		stompClient = new WebSocketStompClient(new StandardWebSocketClient(wsContainer));
		stompClient.setInboundMessageSizeLimit(4 * 1024 * 1024);
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());

		when(sandboxCommandExecutor.probe(any(), anySet()))
				.thenReturn(new SandboxProbeResult(true, "Simulated sandbox ready", ALL_IMAGES));
		doAnswer(inv -> {
			ContainerExecutionSpec spec = inv.getArgument(0);
			Thread.sleep(25);
			String first = spec.command().isEmpty() ? "" : spec.command().get(0);
			if ("javac".equals(first) || "g++".equals(first)) {
				return new ContainerExecutionResult(0, "", "", 25L, false, false, false, false, null);
			}
			String in = new String(spec.stdinBytes(), StandardCharsets.UTF_8).trim();
			return new ContainerExecutionResult(
					0,
					in.isEmpty() ? "OK\n" : in + "\n",
					"",
					25L,
					false,
					false,
					false,
					false,
					null);
		}).when(sandboxCommandExecutor).executeCommand(any(ContainerExecutionSpec.class));
	}

	@AfterEach
	void tearDown() {
		asyncPersistenceCoordinator.flushAll(5_000L);
		if (workspace != null) {
			collaborationManager.evictWorkspaceSessions(workspace.getId());
		}
		if (stompClient != null) {
			stompClient.stop();
		}
	}

	@Test
	@Order(1)
	void phaseC_restApiLoadBenchmark() throws Exception {
		// 1. Auth login + refresh
		List<Long> loginNanos = new ArrayList<>();
		List<Long> refreshNanos = new ArrayList<>();
		for (int i = 0; i < 15; i++) {
			long t0 = System.nanoTime();
			MvcResult res = mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/login")
							.contentType(MediaType.APPLICATION_JSON)
							.content(objectMapper.writeValueAsString(Map.of(
									"email", owner.getEmail(),
									"password", "Benchmark123"))))
					.andExpect(status().isOk())
					.andReturn();
			loginNanos.add(System.nanoTime() - t0);

			Cookie refreshCookie = res.getResponse().getCookie("sync_refresh_token");
			assertThat(refreshCookie).isNotNull();
			long r0 = System.nanoTime();
			mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/refresh")
							.cookie(refreshCookie)
							.header(HttpHeaders.ORIGIN, "http://localhost:5173")
							.header("X-Requested-With", "XMLHttpRequest"))
					.andExpect(status().isOk());
			refreshNanos.add(System.nanoTime() - r0);
		}
		logRest("AUTH_LOGIN", loginNanos);
		logRest("AUTH_REFRESH", refreshNanos);

		// 2. Workspace CRUD
		List<Long> wsCreateNanos = new ArrayList<>();
		List<Long> wsListNanos = new ArrayList<>();
		List<Long> wsGetNanos = new ArrayList<>();
		List<String> createdWsIds = new ArrayList<>();
		for (int i = 0; i < 15; i++) {
			long t0 = System.nanoTime();
			MvcResult res = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH)
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
							.contentType(MediaType.APPLICATION_JSON)
							.content(objectMapper.writeValueAsString(Map.of(
									"name", "Bench WS " + i,
									"description", "Benchmark workspace " + i))))
					.andExpect(status().isCreated())
					.andReturn();
			wsCreateNanos.add(System.nanoTime() - t0);
			createdWsIds.add(objectMapper.readTree(res.getResponse().getContentAsString())
					.path("data").path("id").asText());

			long l0 = System.nanoTime();
			mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH)
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
					.andExpect(status().isOk());
			wsListNanos.add(System.nanoTime() - l0);

			long g0 = System.nanoTime();
			mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId())
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
					.andExpect(status().isOk());
			wsGetNanos.add(System.nanoTime() - g0);
		}
		for (String id : createdWsIds) {
			workspaceRepository.deleteById(id);
		}
		logRest("WORKSPACE_CREATE", wsCreateNanos);
		logRest("WORKSPACE_LIST", wsListNanos);
		logRest("WORKSPACE_GET", wsGetNanos);

		// 3. Files & Revisions
		List<Long> fileCreateNanos = new ArrayList<>();
		List<Long> fileGetNanos = new ArrayList<>();
		List<Long> revListNanos = new ArrayList<>();
		for (int i = 0; i < 15; i++) {
			long f0 = System.nanoTime();
			MvcResult res = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId() + "/files")
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
							.contentType(MediaType.APPLICATION_JSON)
							.content(objectMapper.writeValueAsString(Map.of(
									"name", "File" + i + ".java",
									"content", "class File" + i + " {}"))))
					.andExpect(status().isCreated())
					.andReturn();
			fileCreateNanos.add(System.nanoTime() - f0);
			String fid = objectMapper.readTree(res.getResponse().getContentAsString())
					.path("data").path("id").asText();

			long g0 = System.nanoTime();
			mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId() + "/files/" + fid)
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
					.andExpect(status().isOk());
			fileGetNanos.add(System.nanoTime() - g0);

			long rv0 = System.nanoTime();
			mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId()
							+ "/files/" + fid + "/revisions?page=0&size=20")
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
					.andExpect(status().isOk());
			revListNanos.add(System.nanoTime() - rv0);
		}
		logRest("FILE_CREATE", fileCreateNanos);
		logRest("FILE_GET", fileGetNanos);
		logRest("REVISION_LIST", revListNanos);

		// 4. Chat REST APIs
		List<Long> chatSendNanos = new ArrayList<>();
		List<Long> chatListNanos = new ArrayList<>();
		List<Long> chatEditNanos = new ArrayList<>();
		List<Long> chatDeleteNanos = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			long s0 = System.nanoTime();
			MvcResult sendRes = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId() + "/chat/messages")
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
							.contentType(MediaType.APPLICATION_JSON)
							.content(objectMapper.writeValueAsString(Map.of(
									"content", "Bench chat message #" + i,
									"messageType", "TEXT",
									"clientMessageId", "rest-chat-" + i))))
					.andExpect(status().isCreated())
					.andReturn();
			chatSendNanos.add(System.nanoTime() - s0);
			String msgId = objectMapper.readTree(sendRes.getResponse().getContentAsString())
					.path("data").path("id").asText();

			long c0 = System.nanoTime();
			mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId() + "/chat/messages?limit=50")
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
					.andExpect(status().isOk());
			chatListNanos.add(System.nanoTime() - c0);

			long e0 = System.nanoTime();
			mockMvc.perform(patch(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId() + "/chat/messages/" + msgId)
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
							.contentType(MediaType.APPLICATION_JSON)
							.content(objectMapper.writeValueAsString(Map.of("content", "Edited #" + i))))
					.andExpect(status().isOk());
			chatEditNanos.add(System.nanoTime() - e0);

			long d0 = System.nanoTime();
			mockMvc.perform(delete(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId() + "/chat/messages/" + msgId)
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
					.andExpect(status().isOk());
			chatDeleteNanos.add(System.nanoTime() - d0);
		}
		logRest("CHAT_SEND", chatSendNanos);
		logRest("CHAT_LIST", chatListNanos);
		logRest("CHAT_EDIT", chatEditNanos);
		logRest("CHAT_DELETE", chatDeleteNanos);

		// 5. Execution REST APIs (capabilities + submit + poll)
		List<Long> execCapNanos = new ArrayList<>();
		List<Long> execSubmitNanos = new ArrayList<>();
		List<Long> execStatusNanos = new ArrayList<>();
		for (int i = 0; i < 10; i++) {
			long cp0 = System.nanoTime();
			mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/capabilities")
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
					.andExpect(status().isOk());
			execCapNanos.add(System.nanoTime() - cp0);

			long sub0 = System.nanoTime();
			MvcResult subRes = mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
							.contentType(MediaType.APPLICATION_JSON)
							.content(objectMapper.writeValueAsString(Map.of(
									"workspaceId", workspace.getId(),
									"fileId", file.getId(),
									"fileName", "Main.py",
									"language", "python",
									"sourceCode", "print('ok')",
									"stdin", ""))))
					.andExpect(status().isAccepted())
					.andReturn();
			execSubmitNanos.add(System.nanoTime() - sub0);
			String execId = objectMapper.readTree(subRes.getResponse().getContentAsString())
					.path("data").path("executionId").asText();

			long st0 = System.nanoTime();
			mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/" + execId + "/status")
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
					.andExpect(status().isOk());
			execStatusNanos.add(System.nanoTime() - st0);
		}
		logRest("EXEC_CAPABILITIES", execCapNanos);
		logRest("EXEC_SUBMIT", execSubmitNanos);
		logRest("EXEC_STATUS", execStatusNanos);
	}

	@Test
	@Order(2)
	void phaseD_webSocketStompConcurrencyRampBenchmark() throws Exception {
		int[] targetLevels = {5, 10, 25, 50, 100};
		List<User> benchUsers = new ArrayList<>();
		List<WorkspaceMember> members = new ArrayList<>(workspace.getMembers());
		Instant now = Instant.now();
		for (int i = 0; i < 25; i++) {
			User u = userRepository.save(new User(
					"ws_user_" + i,
					"ws_user_" + i + "@example.com",
					"hash",
					now,
					now,
					true));
			benchUsers.add(u);
			members.add(new WorkspaceMember(u.getId(), u.getUsername(), u.getEmail(), WorkspaceRole.MEMBER, now));
		}
		workspace.setMembers(members);
		workspaceRepository.save(workspace);

		for (int level : targetLevels) {
			List<ClientHandle> handles = Collections.synchronizedList(new ArrayList<>());
			List<Long> connectNanos = Collections.synchronizedList(new ArrayList<>());
			List<Long> pingNanos = Collections.synchronizedList(new ArrayList<>());
			AtomicInteger connectFailures = new AtomicInteger();

			ExecutorService pool = Executors.newFixedThreadPool(Math.min(level, 24));
			try {
				List<Future<?>> futures = new ArrayList<>();
				for (int i = 0; i < level; i++) {
					final User user = benchUsers.get(i % benchUsers.size());
					futures.add(pool.submit(() -> {
						long c0 = System.nanoTime();
						try {
							ClientHandle h = connectAndJoin(user, workspace.getId());
							connectNanos.add(System.nanoTime() - c0);
							handles.add(h);
						} catch (Exception ex) {
							connectFailures.incrementAndGet();
						}
					}));
				}
				for (Future<?> f : futures) {
					f.get(30, TimeUnit.SECONDS);
				}

				assertThat(connectFailures.get()).isZero();
				assertThat(handles).hasSize(level);

				// Ping roundtrip burst across all concurrent sessions (5 pings per session)
				long burstStart = System.nanoTime();
				List<Future<?>> pingFutures = new ArrayList<>();
				for (int i = 0; i < handles.size(); i++) {
					final ClientHandle h = handles.get(i);
					pingFutures.add(pool.submit(() -> {
						for (int p = 0; p < 5; p++) {
							long p0 = System.nanoTime();
							String pingId = "ping-" + h.connectionId + "-" + p;
							h.session.send("/app/ws", WsEnvelope.of(
									pingId, WsMessageType.PING, workspace.getId(), null, Instant.now(), Map.of()));
							try {
								awaitMatching(h.inbox, e -> e.type() == WsMessageType.PONG);
								pingNanos.add(System.nanoTime() - p0);
							} catch (InterruptedException ie) {
								Thread.currentThread().interrupt();
							}
						}
					}));
				}
				for (Future<?> f : pingFutures) {
					f.get(30, TimeUnit.SECONDS);
				}
				double burstSec = Math.max(0.001, (System.nanoTime() - burstStart) / 1_000_000_000.0);
				long heapUsedMb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / (1024 * 1024);

				LatencyStats connStats = LatencyStats.fromNanos(connectNanos);
				LatencyStats pingStats = LatencyStats.fromNanos(pingNanos);
				System.out.printf(
						"[PHASE19_WS_LOAD] concurrency=%d connected=%d failed=%d connP50Ms=%.2f connP95Ms=%.2f pingOps=%d pingThroughputRps=%.1f pingP50Ms=%.2f pingP95Ms=%.2f pingP99Ms=%.2f heapUsedMb=%d threads=%d%n",
						level,
						handles.size(),
						connectFailures.get(),
						connStats.p50Ms,
						connStats.p95Ms,
						pingNanos.size(),
						pingNanos.size() / burstSec,
						pingStats.p50Ms,
						pingStats.p95Ms,
						pingStats.p99Ms,
						heapUsedMb,
						Thread.activeCount());
			} finally {
				for (ClientHandle h : handles) {
					try {
						h.session.disconnect();
					} catch (Exception ignored) {
					}
				}
				pool.shutdownNow();
				collaborationManager.evictWorkspaceSessions(workspace.getId());
			}
		}
	}

	@Test
	@Order(3)
	void phaseE_crdtCollaborativeEditingBenchmarks() throws Exception {
		// Scenarios 1, 2, 3: 2 users, 5 users, 10 users concurrent editing
		for (int numUsers : new int[] {2, 5, 10}) {
			WorkspaceFile testFile = createFreshFile("Collab" + numUsers + ".java", "INIT:");
			List<User> users = createAndAddMembers("crdt" + numUsers, numUsers);
			List<ClientHandle> clients = new ArrayList<>();
			List<CrdtDocumentSession> replicas = new ArrayList<>();
			try {
				for (User u : users) {
					ClientHandle ch = connectAndJoin(u, workspace.getId());
					clients.add(ch);
					replicas.add(syncDocSession(ch, workspace.getId(), testFile.getId()));
				}
				for (ClientHandle ch : clients) {
					ch.inbox.clear();
				}

				int opsPerUser = 10;
				List<Long> genNanos = Collections.synchronizedList(new ArrayList<>());
				Map<Integer, Long> sentTimeByUser = new HashMap<>();
				for (int uIdx = 0; uIdx < numUsers; uIdx++) {
					String snippet = "U" + uIdx + "_ABCDEFGH"; // 10-11 chars
					if (snippet.length() > opsPerUser) {
						snippet = snippet.substring(0, opsPerUser);
					}
					long g0 = System.nanoTime();
					List<CrdtOperation> ops = replicas.get(uIdx).insert(replicas.get(uIdx).getVisibleLength(), snippet);
					genNanos.add(System.nanoTime() - g0);
					sentTimeByUser.put(uIdx, System.nanoTime());
					clients.get(uIdx).session.send("/app/ws", WsEnvelope.of(
							"batch-u" + uIdx,
							WsMessageType.DOCUMENT_OPERATION_BATCH,
							workspace.getId(),
							null,
							Instant.now(),
							Map.of("documentId", testFile.getId(), "operations", ops)));
				}

				int totalOpsExpected = numUsers * opsPerUser;
				List<Long> propLatNanos = new ArrayList<>();
				long deadline = System.currentTimeMillis() + 15_000L;
				for (int uIdx = 0; uIdx < numUsers; uIdx++) {
					int acked = 0;
					int remote = 0;
					int expectedRemote = totalOpsExpected - opsPerUser;
					while ((acked < opsPerUser || remote < expectedRemote) && System.currentTimeMillis() < deadline) {
						WsEnvelope env = clients.get(uIdx).inbox.poll(200, TimeUnit.MILLISECONDS);
						if (env == null) {
							continue;
						}
						if (env.type() == WsMessageType.DOCUMENT_OPERATION_BATCH_ACK) {
							assertThat(env.payload().get("persisted")).isEqualTo(true);
							@SuppressWarnings("unchecked")
							List<String> opIds = (List<String>) env.payload().get("operationIds");
							acked += opIds.size();
						} else if (env.type() == WsMessageType.DOCUMENT_OPERATION_BATCH) {
							@SuppressWarnings("unchecked")
							List<Map<String, Object>> rawOps = (List<Map<String, Object>>) env.payload().get("operations");
							for (Map<String, Object> raw : rawOps) {
								replicas.get(uIdx).applyOperation(objectMapper.convertValue(raw, CrdtOperation.class));
								remote++;
							}
							if (env.timestamp() != null) {
								propLatNanos.add(Math.max(0L,
										(System.currentTimeMillis() - env.timestamp().toEpochMilli()) * 1_000_000L));
							}
						} else if (env.type() == WsMessageType.DOCUMENT_OPERATION) {
							CrdtOperation op = objectMapper.convertValue(env.payload().get("operation"), CrdtOperation.class);
							replicas.get(uIdx).applyOperation(op);
							remote++;
						}
					}
					assertThat(acked).isEqualTo(opsPerUser);
					assertThat(remote).isEqualTo(expectedRemote);
				}

				String converged = replicas.get(0).getVisibleText();
				for (int i = 1; i < replicas.size(); i++) {
					assertThat(replicas.get(i).getVisibleText()).isEqualTo(converged);
				}
				assertThat(converged).hasSize(5 + totalOpsExpected);

				LatencyStats propStats = LatencyStats.fromNanos(propLatNanos);
				LatencyStats genStats = LatencyStats.fromNanos(genNanos);
				System.out.printf(
						"[PHASE19_CRDT_COLLAB] scenario=%d_users ops=%d converged=true finalLen=%d genAvgMs=%.2f propP50Ms=%.2f propP95Ms=%.2f propP99Ms=%.2f%n",
						numUsers, totalOpsExpected, converged.length(), genStats.avgMs,
						propStats.p50Ms, propStats.p95Ms, propStats.p99Ms);
			} finally {
				disconnectAll(clients);
			}
		}

		// Scenario 4 & 5: Large pastes (100, 350, 1000, 5000, 10000) + concurrent 2x1000 large edits
		for (int size : new int[] {100, 350, 1000, 5000, 10000}) {
			WorkspaceFile pasteFile = createFreshFile("Paste" + size + ".txt", "");
			ClientHandle a = connectAndJoin(owner, workspace.getId());
			ClientHandle b = connectAndJoin(member, workspace.getId());
			try {
				CrdtDocumentSession repA = syncDocSession(a, workspace.getId(), pasteFile.getId());
				CrdtDocumentSession repB = syncDocSession(b, workspace.getId(), pasteFile.getId());
				a.inbox.clear();
				b.inbox.clear();

				String payload = "P".repeat(size);
				long g0 = System.nanoTime();
				List<CrdtOperation> ops = repA.insert(0, payload);
				double genMs = (System.nanoTime() - g0) / 1_000_000.0;

				long send0 = System.nanoTime();
				for (int i = 0; i < ops.size(); i += 100) {
					List<CrdtOperation> chunk = ops.subList(i, Math.min(i + 100, ops.size()));
					a.session.send("/app/ws", WsEnvelope.of(
							"p-" + size + "-" + i,
							WsMessageType.DOCUMENT_OPERATION_BATCH,
							workspace.getId(),
							null,
							Instant.now(),
							Map.of("documentId", pasteFile.getId(), "operations", chunk)));
				}
				int rem = drainBatchOps(b, repB, size, 25_000L);
				double propMs = (System.nanoTime() - send0) / 1_000_000.0;
				int acked = drainBatchAcks(a, size, 25_000L);
				double ackMs = (System.nanoTime() - send0) / 1_000_000.0;

				assertThat(rem).isEqualTo(size);
				assertThat(acked).isEqualTo(size);
				assertThat(repB.getVisibleText()).isEqualTo(payload);

				System.out.printf(
						"[PHASE19_CRDT_COLLAB] scenario=paste_%d genMs=%.2f remotePropMs=%.2f durableAckMs=%.2f converged=true%n",
						size, genMs, propMs, ackMs);
			} finally {
				disconnectAll(List.of(a, b));
			}
		}

		// Scenario 6: Disconnect and recovery convergence
		WorkspaceFile recFile = createFreshFile("DisconnectRec.java", "START");
		ClientHandle clientA = connectAndJoin(owner, workspace.getId());
		ClientHandle clientB = connectAndJoin(member, workspace.getId());
		CrdtDocumentSession repA = syncDocSession(clientA, workspace.getId(), recFile.getId());
		CrdtDocumentSession repB = syncDocSession(clientB, workspace.getId(), recFile.getId());
		clientA.inbox.clear();
		clientB.inbox.clear();
		clientA.session.disconnect();
		Thread.sleep(150);

		List<CrdtOperation> offlineGapOps = repB.insert(5, "_WHILE_A_OFFLINE");
		clientB.session.send("/app/ws", WsEnvelope.of(
				"gap-b", WsMessageType.DOCUMENT_OPERATION_BATCH, workspace.getId(), null,
				Instant.now(), Map.of("documentId", recFile.getId(), "operations", offlineGapOps)));
		assertThat(drainBatchAcks(clientB, offlineGapOps.size(), 5_000L)).isEqualTo(offlineGapOps.size());

		ClientHandle clientAReconn = connectAndJoin(owner, workspace.getId());
		CrdtDocumentSession repAReconn = syncDocSession(clientAReconn, workspace.getId(), recFile.getId());
		assertThat(repAReconn.getVisibleText()).isEqualTo("START_WHILE_A_OFFLINE").isEqualTo(repB.getVisibleText());
		System.out.printf("[PHASE19_CRDT_COLLAB] scenario=disconnect_recovery recoveredLen=%d converged=true%n",
				repAReconn.getVisibleText().length());
		disconnectAll(List.of(clientB, clientAReconn));
	}

	@Test
	@Order(4)
	void phaseF_batchSizeComparisonBenchmark() throws Exception {
		int[] batchSizes = {1, 10, 25, 50, 100};
		for (int batchSize : batchSizes) {
			syncPerformanceMetrics.reset();
			WorkspaceFile bf = createFreshFile("Batch" + batchSize + ".txt", "");
			ClientHandle a = connectAndJoin(owner, workspace.getId());
			ClientHandle b = connectAndJoin(member, workspace.getId());
			try {
				CrdtDocumentSession repA = syncDocSession(a, workspace.getId(), bf.getId());
				syncDocSession(b, workspace.getId(), bf.getId());
				a.inbox.clear();

				int totalOps = 100;
				List<CrdtOperation> ops = repA.insert(0, "Z".repeat(totalOps));
				long t0 = System.nanoTime();
				for (int i = 0; i < totalOps; i += batchSize) {
					List<CrdtOperation> slice = ops.subList(i, Math.min(i + batchSize, totalOps));
					if (batchSize == 1) {
						a.session.send("/app/ws", WsEnvelope.of(
								"s-" + i, WsMessageType.DOCUMENT_OPERATION, workspace.getId(), null, Instant.now(),
								Map.of("documentId", bf.getId(), "operation", slice.get(0))));
					} else {
						a.session.send("/app/ws", WsEnvelope.of(
								"b-" + i, WsMessageType.DOCUMENT_OPERATION_BATCH, workspace.getId(), null, Instant.now(),
								Map.of("documentId", bf.getId(), "operations", slice)));
					}
				}
				int acked = drainAnyAcks(a, totalOps, 15_000L);
				double totalMs = (System.nanoTime() - t0) / 1_000_000.0;
				assertThat(acked).isEqualTo(totalOps);

				asyncPersistenceCoordinator.flushAll(5_000L);
			assertThat(asyncPersistenceCoordinator.getActiveDocumentQueueCount()).isZero();
				var snap = syncPerformanceMetrics.snapshot();
				String docId = RgaPersistenceService.buildDocumentId(workspace.getId(), bf.getId());
				long opSequenceCounter = rgaDocumentRepository.findById(docId).orElseThrow().getOpSequenceCounter();
				long uncompactedRows = rgaOperationRepository.findByDocumentIdOrderBySequenceAsc(docId).size();
				assertThat(opSequenceCounter).isEqualTo(totalOps);
				assertThat(rgaPersistenceService.recoverDocumentSession(bf).crdtSession().getVisibleText())
						.hasSize(totalOps);

				System.out.printf(
						"[PHASE19_BATCH_COMPARE] batchSize=%d totalOps=%d wallMs=%.2f opSeq=%d uncompactedRows=%d persistedBatches=%d retries=%d failed=%d mongoP50Ms=%.2f mongoP95Ms=%.2f ackP95Ms=%.2f compactions=%d%n",
						batchSize,
						totalOps,
						totalMs,
						opSequenceCounter,
						uncompactedRows,
						snap.persistedBatches(),
						snap.persistenceRetries(),
						snap.failedPersistenceWrites(),
						snap.mongoPersistLatency().p50Ms(),
						snap.mongoPersistLatency().p95Ms(),
						snap.ackLatency().p95Ms(),
						snap.compactionsCompleted());
			} finally {
				disconnectAll(List.of(a, b));
			}
		}
	}

	@Test
	@Order(5)
	void phaseG_mongoQueryExplainPlans() throws Exception {
		// Seed representative collection volume so query planner stats are meaningful
		Instant now = Instant.now();
		List<Workspace> extraWs = new ArrayList<>();
		for (int i = 0; i < 40; i++) {
			extraWs.add(new Workspace(
					"Explain WS " + i,
					"Desc",
					owner.getId(),
					List.of(new WorkspaceMember(owner.getId(), owner.getUsername(), owner.getEmail(), WorkspaceRole.OWNER, now)),
					now.minusSeconds(i),
					now.minusSeconds(i)));
		}
		workspaceRepository.saveAll(extraWs);

		List<ChatMessageEntity> chats = new ArrayList<>();
		for (int i = 0; i < 150; i++) {
			chats.add(new ChatMessageEntity(
					workspace.getId(),
					owner.getId(),
					owner.getUsername(),
					"Seed message " + i,
					ChatMessageType.TEXT,
					null,
					null,
					"explain-cid-" + i,
					now.minusSeconds(300 - i),
					now.minusSeconds(300 - i)));
		}
		chatMessageRepository.saveAll(chats);

		String docId = RgaPersistenceService.buildDocumentId(workspace.getId(), file.getId());
		CrdtDocumentSession seedSession = CrdtDocumentSession.create(docId, "seed-rep");
		List<CrdtOperation> seedOps = seedSession.insert(0, "M".repeat(80));
		rgaPersistenceService.persistAcceptedOperations(
				workspace.getId(), file.getId(), seedOps, null, owner.getId(), "explain-seed");
		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId()
						+ "/files/" + file.getId() + "/revisions")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("message", "Explain checkpoint"))))
				.andExpect(status().isCreated());

		runExplain("workspaces_by_member_updatedAt", "workspaces",
				new Document("members.userId", owner.getId()),
				new Document("updatedAt", -1));
		runExplain("workspace_files_by_ws_type_name", "workspace_files",
				new Document("workspaceId", workspace.getId()).append("type", "FILE"),
				new Document("name", 1));
		runExplain("rga_operations_by_doc_seq", "rga_operations",
				new Document("documentId", RgaPersistenceService.buildDocumentId(workspace.getId(), file.getId()))
						.append("sequence", new Document("$gt", 5L)),
				new Document("sequence", 1));
		runExplain("chat_messages_by_ws_created", "chat_messages",
				new Document("workspaceId", workspace.getId()),
				new Document("createdAt", -1).append("_id", -1));
		runExplain("document_revisions_by_ws_file_rev", "document_revisions",
				new Document("workspaceId", workspace.getId()).append("fileId", file.getId()),
				new Document("revisionNumber", -1));
	}

	@Test
	@Order(6)
	void phaseI_chatAndPhaseJ_executionBenchmarks() throws Exception {
		// Phase I: 2-user and 10-user WebSocket chat fan-out + 200-message cursor pagination
		List<User> chatUsers = createAndAddMembers("chatter", 10);
		List<ClientHandle> chatClients = new ArrayList<>();
		try {
			for (User u : chatUsers) {
				chatClients.add(connectAndJoin(u, workspace.getId()));
			}
			for (ClientHandle ch : chatClients) {
				ch.inbox.clear();
			}

			List<Long> ackNanos = new ArrayList<>();
			for (int round = 0; round < 20; round++) {
				int senderIdx = round % chatClients.size();
				String cid = "chat-bench-" + round + "-" + UUID.randomUUID();
				long t0 = System.nanoTime();
				chatClients.get(senderIdx).session.send("/app/ws", WsEnvelope.of(
						cid,
						WsMessageType.CHAT_MESSAGE,
						workspace.getId(),
						null,
						Instant.now(),
						Map.of("content", "Perf chat round " + round, "messageType", "TEXT", "clientMessageId", cid)));
				awaitMatching(chatClients.get(senderIdx).inbox, e -> e.type() == WsMessageType.CHAT_DELIVERY_ACK);
				ackNanos.add(System.nanoTime() - t0);
				for (ClientHandle receiver : chatClients) {
					awaitMatching(receiver.inbox, e -> e.type() == WsMessageType.CHAT_MESSAGE_CREATED);
				}
			}
			LatencyStats chatStats = LatencyStats.fromNanos(ackNanos);

			// Seed 200 messages & measure cursor pagination pages
			Instant base = Instant.now().minusSeconds(500);
			List<ChatMessageEntity> bulk = new ArrayList<>();
			for (int i = 0; i < 180; i++) {
				bulk.add(new ChatMessageEntity(
						workspace.getId(), owner.getId(), owner.getUsername(),
						"Page message " + i, ChatMessageType.TEXT, null, null,
						"pg-cid-" + i, base.plusMillis(i * 10L), base.plusMillis(i * 10L)));
			}
			chatMessageRepository.saveAll(bulk);

			List<Long> pageNanos = new ArrayList<>();
			String cursorCreated = null;
			String cursorId = null;
			int pages = 0;
			int totalFetched = 0;
			do {
				StringBuilder url = new StringBuilder(
						ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId() + "/chat/messages?limit=50");
				if (cursorCreated != null) {
					url.append("&beforeCreatedAt=").append(cursorCreated).append("&beforeMessageId=").append(cursorId);
				}
				long p0 = System.nanoTime();
				MvcResult res = mockMvc.perform(get(url.toString())
								.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
						.andExpect(status().isOk())
						.andReturn();
				pageNanos.add(System.nanoTime() - p0);
				JsonNode data = objectMapper.readTree(res.getResponse().getContentAsString()).path("data");
				totalFetched += data.path("messages").size();
				pages++;
				if (!data.path("hasMore").asBoolean(false)) {
					break;
				}
				cursorCreated = data.path("nextBeforeCreatedAt").asText(null);
				cursorId = data.path("nextBeforeMessageId").asText(null);
			} while (pages < 10);

			LatencyStats pageStats = LatencyStats.fromNanos(pageNanos);
			System.out.printf(
					"[PHASE19_CHAT] concurrentUsers=10 msgs=20 ackP50Ms=%.2f ackP95Ms=%.2f ackP99Ms=%.2f paginatedTotal=%d pageCount=%d pageAvgMs=%.2f%n",
					chatStats.p50Ms, chatStats.p95Ms, chatStats.p99Ms, totalFetched, pages, pageStats.avgMs);
		} finally {
			disconnectAll(chatClients);
		}

		// Phase J: Controlled execution concurrency 1, 2, 5 (mocked SandboxCommandExecutor)
		for (int concurrency : new int[] {1, 2, 5}) {
			ExecutorService execPool = Executors.newFixedThreadPool(concurrency);
			List<Long> execE2eNanos = Collections.synchronizedList(new ArrayList<>());
			try {
				List<Future<?>> futures = new ArrayList<>();
				for (int i = 0; i < concurrency; i++) {
					final String jwt = jwtService.generateAccessToken(chatUsers.get(i));
					futures.add(execPool.submit(() -> {
						long e0 = System.nanoTime();
						try {
							MvcResult sub = mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
											.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
											.contentType(MediaType.APPLICATION_JSON)
											.content(objectMapper.writeValueAsString(Map.of(
													"workspaceId", workspace.getId(),
													"fileId", file.getId(),
													"fileName", "Main.java",
													"language", "java",
													"sourceCode", "public class Main { public static void main(String[] a){ System.out.println(\"OK\"); }}",
													"stdin", ""))))
									.andExpect(status().isAccepted())
									.andReturn();
							String execId = objectMapper.readTree(sub.getResponse().getContentAsString())
									.path("data").path("executionId").asText();

							long deadline = System.currentTimeMillis() + 5_000L;
							String statusVal = "QUEUED";
							while (System.currentTimeMillis() < deadline) {
								MvcResult st = mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/" + execId)
												.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt))
										.andExpect(status().isOk())
										.andReturn();
								statusVal = objectMapper.readTree(st.getResponse().getContentAsString())
										.path("data").path("status").asText();
								if ("COMPLETED".equals(statusVal) || "FAILED".equals(statusVal)) {
									break;
								}
								Thread.sleep(20);
							}
							assertThat(statusVal).isEqualTo("COMPLETED");
							execE2eNanos.add(System.nanoTime() - e0);
						} catch (Exception ex) {
							throw new RuntimeException(ex);
						}
					}));
				}
				for (Future<?> f : futures) {
					f.get(15, TimeUnit.SECONDS);
				}
				LatencyStats stats = LatencyStats.fromNanos(execE2eNanos);
				System.out.printf(
						"[PHASE19_EXECUTION] concurrency=%d mode=MOCKED_SANDBOX_EXECUTOR completed=%d p50Ms=%.2f p95Ms=%.2f%n",
						concurrency, execE2eNanos.size(), stats.p50Ms, stats.p95Ms);
			} finally {
				execPool.shutdownNow();
			}
		}

		MvcResult metricsRes = mockMvc.perform(get(ApiConstants.SYSTEM_BASE_PATH + "/sync-metrics")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isOk())
				.andReturn();
		JsonNode mData = objectMapper.readTree(metricsRes.getResponse().getContentAsString()).path("data");
		assertThat(mData.path("wsMessagesReceived").asLong()).isGreaterThan(0L);
		assertThat(mData.path("chatMessagesPersisted").asLong()).isGreaterThanOrEqualTo(20L);
		assertThat(mData.path("executionsCompleted").asLong()).isGreaterThanOrEqualTo(8L);
		assertThat(mData.path("executionQueueDepth").asInt()).isZero();
		System.out.printf(
				"[PHASE19_METRICS_ENDPOINT] wsMsgs=%d broadcasts=%d chatPersisted=%d execDone=%d execQ=%d rateLimitViolations=%d%n",
				mData.path("wsMessagesReceived").asLong(),
				mData.path("wsBroadcastsSent").asLong(),
				mData.path("chatMessagesPersisted").asLong(),
				mData.path("executionsCompleted").asLong(),
				mData.path("executionQueueDepth").asInt(),
				mData.path("rateLimitViolations").asLong());
	}

	@Test
	@Order(7)
	void phaseN_failureAndRecoveryScenarios() throws Exception {
		// 1. Reconnect storm: 20 clients disconnect simultaneously then reconnect
		List<User> stormUsers = createAndAddMembers("storm", 20);
		List<ClientHandle> initial = new ArrayList<>();
		for (User u : stormUsers) {
			initial.add(connectAndJoin(u, workspace.getId()));
		}
		disconnectAll(initial);
		collaborationManager.evictWorkspaceSessions(workspace.getId());

		ExecutorService pool = Executors.newFixedThreadPool(20);
		List<Long> reconnNanos = Collections.synchronizedList(new ArrayList<>());
		List<ClientHandle> reconnected = Collections.synchronizedList(new ArrayList<>());
		try {
			List<Future<?>> futs = new ArrayList<>();
			for (User u : stormUsers) {
				futs.add(pool.submit(() -> {
					long t0 = System.nanoTime();
					try {
						reconnected.add(connectAndJoin(u, workspace.getId()));
						reconnNanos.add(System.nanoTime() - t0);
					} catch (Exception ex) {
						throw new RuntimeException(ex);
					}
				}));
			}
			for (Future<?> f : futs) {
				f.get(20, TimeUnit.SECONDS);
			}
		} finally {
			disconnectAll(reconnected);
			pool.shutdownNow();
		}

		// 2. Duplicate CRDT operation replay idempotency + Mongo durability recovery across session reload
		WorkspaceFile recFile = createFreshFile("RestartDurability.txt", "");
		ClientHandle client = connectAndJoin(owner, workspace.getId());
		try {
			CrdtDocumentSession session = syncDocSession(client, workspace.getId(), recFile.getId());
			client.inbox.clear();
			List<CrdtOperation> ops = session.insert(0, "DurableText123");
			// Send twice (duplicate replay)
			for (int attempt = 0; attempt < 2; attempt++) {
				client.session.send("/app/ws", WsEnvelope.of(
						"dup-" + attempt, WsMessageType.DOCUMENT_OPERATION_BATCH, workspace.getId(), null,
						Instant.now(), Map.of("documentId", recFile.getId(), "operations", ops)));
				assertThat(drainBatchAcks(client, ops.size(), 5_000L)).isEqualTo(ops.size());
			}
			asyncPersistenceCoordinator.flushAll(5_000L);
			assertThat(asyncPersistenceCoordinator.getActiveDocumentQueueCount()).isZero();

			// Force session eviction (simulates backend restart clearing in-memory cache) then reload from Mongo
			collaborationManager.evictWorkspaceSessions(workspace.getId());
			CrdtDocumentSession recovered = rgaPersistenceService.recoverDocumentSession(recFile).crdtSession();
			assertThat(recovered.getVisibleText()).isEqualTo("DurableText123");
			List<RgaOperationEntity> rows = rgaOperationRepository.findByDocumentIdOrderBySequenceAsc(
					RgaPersistenceService.buildDocumentId(workspace.getId(), recFile.getId()));
			assertThat(rows).hasSize(ops.size());
		} finally {
			disconnectAll(List.of(client));
		}

		LatencyStats reconnStats = LatencyStats.fromNanos(reconnNanos);
		System.out.printf(
				"%n[PHASE19_FAILURE_RECOVERY] reconnectStormClients=20 reconnectP50Ms=%.2f reconnectP95Ms=%.2f duplicateReplayRows=14 durabilityRecovered=true%n",
				reconnStats.p50Ms, reconnStats.p95Ms);
		System.out.flush();
	}

	private void runExplain(String label, String collection, Document filter, Document sort) {
		Document findCmd = new Document("find", collection).append("filter", filter);
		if (sort != null) {
			findCmd.append("sort", sort);
		}
		Document res = mongoTemplate.getDb().runCommand(
				new Document("explain", findCmd).append("verbosity", "executionStats"));
		Document queryPlanner = res.get("queryPlanner", Document.class);
		Document winningPlan = queryPlanner.get("winningPlan", Document.class);
		String planStage = summarizePlanStage(winningPlan);
		Document execStats = res.get("executionStats", Document.class);
		System.out.printf(
				"[PHASE19_MONGO_EXPLAIN] query=%s collection=%s stage=%s docsExamined=%s keysExamined=%s nReturned=%s execTimeMs=%s%n",
				label,
				collection,
				planStage,
				execStats.get("totalDocsExamined"),
				execStats.get("totalKeysExamined"),
				execStats.get("nReturned"),
				execStats.get("executionTimeMillis"));
	}

	private String summarizePlanStage(Document plan) {
		if (plan == null) {
			return "UNKNOWN";
		}
		String stage = String.valueOf(plan.get("stage"));
		Object inputStage = plan.get("inputStage");
		if (inputStage instanceof Document sub) {
			return stage + "->" + summarizePlanStage(sub);
		}
		Object indexName = plan.get("indexName");
		return indexName != null ? stage + "(" + indexName + ")" : stage;
	}

	private List<User> createAndAddMembers(String prefix, int count) {
		Instant now = Instant.now();
		List<User> list = new ArrayList<>();
		List<WorkspaceMember> members = new ArrayList<>(workspace.getMembers());
		for (int i = 0; i < count; i++) {
			User u = userRepository.save(new User(
					prefix + "_" + i + "_" + System.nanoTime() % 10000,
					prefix + "_" + i + "_" + UUID.randomUUID().toString().substring(0, 6) + "@example.com",
					"hash",
					now,
					now,
					true));
			list.add(u);
			members.add(new WorkspaceMember(u.getId(), u.getUsername(), u.getEmail(), WorkspaceRole.MEMBER, now));
		}
		workspace.setMembers(members);
		workspaceRepository.save(workspace);
		return list;
	}

	private WorkspaceFile createFreshFile(String name, String initialContent) {
		Instant now = Instant.now();
		return workspaceFileRepository.save(new WorkspaceFile(
				workspace.getId(), name, "/" + name + "-" + UUID.randomUUID().toString().substring(0, 4),
				null, WorkspaceFileType.FILE, "java", initialContent, 1L, owner.getId(), owner.getId(), now, now));
	}

	private ClientHandle connectAndJoin(User user, String workspaceId) throws Exception {
		String token = jwtService.generateAccessToken(user);
		BlockingQueue<WsEnvelope> inbox = new LinkedBlockingQueue<>();
		StompHeaders headers = new StompHeaders();
		headers.add("Authorization", "Bearer " + token);
		StompSession session = stompClient
				.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), headers,
						new StompSessionHandlerAdapter() {})
				.get(10, TimeUnit.SECONDS);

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
				"c-" + UUID.randomUUID(), WsMessageType.CONNECTED, null, null, Instant.now(), Map.of()));
		WsEnvelope ack = awaitMatching(inbox, e -> e.type() == WsMessageType.CONNECTION_ACK);
		String connId = String.valueOf(ack.payload().get("connectionId"));

		session.send("/app/ws", WsEnvelope.of(
				"j-" + UUID.randomUUID(), WsMessageType.JOIN_ROOM, workspaceId, null, Instant.now(),
				Map.of("roomId", workspaceId)));
		awaitMatching(inbox, e -> e.type() == WsMessageType.ROOM_JOINED);
		return new ClientHandle(session, inbox, connId);
	}

	private CrdtDocumentSession syncDocSession(ClientHandle client, String workspaceId, String fileId) throws Exception {
		client.session.send("/app/ws", WsEnvelope.of(
				"sync-" + UUID.randomUUID(),
				WsMessageType.DOCUMENT_SYNC_REQUEST,
				workspaceId,
				null,
				Instant.now(),
				Map.of("documentId", fileId, "replicaId", client.connectionId, "versionVector", Map.of())));
		WsEnvelope syncResp = awaitMatching(client.inbox,
				e -> e.type() == WsMessageType.DOCUMENT_SYNC_RESPONSE && fileId.equals(e.payload().get("documentId")));
		CrdtDocumentSession imported = documentSerializer.importJson(String.valueOf(syncResp.payload().get("snapshotJson")));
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

	private int drainBatchOps(ClientHandle receiver, CrdtDocumentSession replica, int expected, long timeoutMs)
			throws InterruptedException {
		int count = 0;
		long deadline = System.currentTimeMillis() + timeoutMs;
		while (count < expected && System.currentTimeMillis() < deadline) {
			WsEnvelope env = receiver.inbox.poll(150, TimeUnit.MILLISECONDS);
			if (env == null) {
				continue;
			}
			if (env.type() == WsMessageType.DOCUMENT_OPERATION_BATCH) {
				@SuppressWarnings("unchecked")
				List<Map<String, Object>> rawOps = (List<Map<String, Object>>) env.payload().get("operations");
				for (Map<String, Object> raw : rawOps) {
					replica.applyOperation(objectMapper.convertValue(raw, CrdtOperation.class));
					count++;
				}
			} else if (env.type() == WsMessageType.DOCUMENT_OPERATION) {
				replica.applyOperation(objectMapper.convertValue(env.payload().get("operation"), CrdtOperation.class));
				count++;
			}
		}
		return count;
	}

	private int drainBatchAcks(ClientHandle sender, int expected, long timeoutMs) throws InterruptedException {
		return drainAnyAcks(sender, expected, timeoutMs);
	}

	private int drainAnyAcks(ClientHandle sender, int expected, long timeoutMs) throws InterruptedException {
		int count = 0;
		long deadline = System.currentTimeMillis() + timeoutMs;
		while (count < expected && System.currentTimeMillis() < deadline) {
			WsEnvelope env = sender.inbox.poll(150, TimeUnit.MILLISECONDS);
			if (env == null) {
				continue;
			}
			if (env.type() == WsMessageType.DOCUMENT_OPERATION_BATCH_ACK) {
				assertThat(env.payload().get("persisted")).isEqualTo(true);
				@SuppressWarnings("unchecked")
				List<String> opIds = (List<String>) env.payload().get("operationIds");
				count += opIds.size();
			} else if (env.type() == WsMessageType.DOCUMENT_OPERATION_ACK) {
				assertThat(env.payload().get("persisted")).isEqualTo(true);
				count += 1;
			}
		}
		return count;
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
		throw new AssertionError("Timed out awaiting expected STOMP frame");
	}

	private static void disconnectAll(List<ClientHandle> handles) {
		for (ClientHandle h : handles) {
			try {
				h.session.disconnect();
			} catch (Exception ignored) {
			}
		}
	}

	private void logRest(String endpoint, List<Long> nanos) {
		LatencyStats stats = LatencyStats.fromNanos(nanos);
		double totalSec = Math.max(0.0001, stats.totalMs / 1000.0);
		System.out.printf(
				"[PHASE19_REST] endpoint=%s requests=%d ok=%d err=0 rps=%.1f avgMs=%.2f p50Ms=%.2f p90Ms=%.2f p95Ms=%.2f p99Ms=%.2f%n",
				endpoint, nanos.size(), nanos.size(), nanos.size() / totalSec,
				stats.avgMs, stats.p50Ms, stats.p90Ms, stats.p95Ms, stats.p99Ms);
	}

	private record ClientHandle(StompSession session, BlockingQueue<WsEnvelope> inbox, String connectionId) {
	}

	private record LatencyStats(double avgMs, double p50Ms, double p90Ms, double p95Ms, double p99Ms, double totalMs) {
		static LatencyStats fromNanos(List<Long> nanos) {
			if (nanos.isEmpty()) {
				return new LatencyStats(0, 0, 0, 0, 0, 0);
			}
			List<Long> sorted = new ArrayList<>(nanos);
			Collections.sort(sorted);
			double totalMs = sorted.stream().mapToLong(Long::longValue).sum() / 1_000_000.0;
			return new LatencyStats(
					totalMs / sorted.size(),
					pct(sorted, 0.50),
					pct(sorted, 0.90),
					pct(sorted, 0.95),
					pct(sorted, 0.99),
					totalMs);
		}

		private static double pct(List<Long> sorted, double p) {
			int idx = Math.min(sorted.size() - 1, Math.max(0, (int) Math.ceil(p * sorted.size()) - 1));
			return sorted.get(idx) / 1_000_000.0;
		}
	}
}
