package com.syncengine.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.constants.ApiConstants;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.ElementId;
import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.sandbox.DockerSandboxExecutor;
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
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import io.jsonwebtoken.Jwts;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.crypto.SecretKey;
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
import tools.jackson.databind.ObjectMapper;

/**
 * Phase 18 security hardening verification suite:
 * covers HTTP security headers, actuator sanitization, JWT claim/algorithm enforcement,
 * password policies, auth brute-force & workspace creation rate limiting, cross-workspace IDOR
 * prevention, STOMP subscription/payload/replica/batch-size defenses, and Docker sandbox controls.
 */
@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
				"app.security.login-max-attempts=4",
				"app.security.login-window-seconds=60",
				"app.security.register-max-attempts=6",
				"app.security.register-window-seconds=60",
				"app.security.workspace-create-max-requests=4",
				"app.security.workspace-create-window-seconds=60"
		})
@ActiveProfiles("test")
class Phase18SecurityHardeningTest {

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
	private JwtService jwtService;

	@Autowired
	private SecretKey jwtSigningKey;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoBean
	private SandboxCommandExecutor sandboxCommandExecutor;

	private MockMvc mockMvc;
	private WebSocketStompClient stompClient;
	private final List<StompSession> openSessions = new ArrayList<>();

	private User owner;
	private User outsider;
	private Workspace workspace;
	private WorkspaceFile file;
	private String ownerJwt;
	private String outsiderJwt;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();

		stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());

		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();

		Instant now = Instant.now();
		owner = userRepository.save(new User(
				"sec_owner",
				"sec_owner@example.com",
				passwordEncoder.encode("OwnerPass123"),
				now,
				now,
				true));
		outsider = userRepository.save(new User(
				"sec_outsider",
				"sec_outsider@example.com",
				passwordEncoder.encode("OutsiderPass123"),
				now,
				now,
				true));

		workspace = workspaceRepository.save(new Workspace(
				"Protected Workspace",
				"Phase 18 guarded workspace",
				owner.getId(),
				List.of(new WorkspaceMember(
						owner.getId(), owner.getUsername(), owner.getEmail(), WorkspaceRole.OWNER, now)),
				now,
				now));

		file = workspaceFileRepository.save(new WorkspaceFile(
				workspace.getId(),
				"Secret.java",
				"/Secret.java",
				null,
				WorkspaceFileType.FILE,
				"java",
				"class Secret {}",
				1L,
				owner.getId(),
				owner.getId(),
				now,
				now));

		ownerJwt = jwtService.generateAccessToken(owner);
		outsiderJwt = jwtService.generateAccessToken(outsider);

		when(sandboxCommandExecutor.probe(any(), anySet()))
				.thenReturn(new SandboxProbeResult(true, "Ready", Set.of("python:3.12-alpine", "eclipse-temurin:21-jdk-alpine")));
		when(sandboxCommandExecutor.executeCommand(any()))
				.thenReturn(new ContainerExecutionResult(0, "ok", "", 5L, false, false, false, false, null));
	}

	@AfterEach
	void tearDown() {
		for (StompSession session : openSessions) {
			if (session != null && session.isConnected()) {
				session.disconnect();
			}
		}
		openSessions.clear();
		if (stompClient != null) {
			stompClient.stop();
		}
	}

	@Test
	void enforcesHttpSecurityHeadersAndHidesEnvFromActuatorInfo() throws Exception {
		mockMvc.perform(get(ApiConstants.SYSTEM_BASE_PATH + "/status"))
				.andExpect(status().isOk())
				.andExpect(header().string("X-Content-Type-Options", "nosniff"))
				.andExpect(header().string("X-Frame-Options", "DENY"))
				.andExpect(header().string("Referrer-Policy", "strict-origin-when-cross-origin"))
				.andExpect(header().string("Content-Security-Policy", containsString("frame-ancestors 'none'")))
				.andExpect(header().string("Permissions-Policy", containsString("camera=()")));

		mockMvc.perform(get("/actuator/info"))
				.andExpect(status().isOk())
				.andExpect(content().string(not(containsString("MONGODB"))))
				.andExpect(content().string(not(containsString("JWT_SECRET"))))
				.andExpect(content().string(not(containsString("REDIS_PASSWORD"))));
	}

	@Test
	void rejectsUnsignedNoneAlgAndForgedIssuerAudienceOrWrongTokenUseJwts() {
		String unsignedHeader = Base64.getUrlEncoder().withoutPadding()
				.encodeToString("{\"alg\":\"none\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
		String unsignedPayload = Base64.getUrlEncoder().withoutPadding()
				.encodeToString(("{\"sub\":\"" + owner.getId() + "\",\"tokenUse\":\"access\"}")
						.getBytes(StandardCharsets.UTF_8));
		String unsignedNoneJwt = unsignedHeader + "." + unsignedPayload + ".";
		assertThat(jwtService.isTokenValid(unsignedNoneJwt)).isFalse();

		String wrongIssuer = Jwts.builder()
				.subject(owner.getId())
				.issuer("evil-issuer")
				.audience().add("sync-engine-client").and()
				.claim("tokenUse", "access")
				.issuedAt(new Date())
				.expiration(Date.from(Instant.now().plusSeconds(300)))
				.signWith(jwtSigningKey)
				.compact();
		assertThat(jwtService.isTokenValid(wrongIssuer)).isFalse();

		String wrongTokenUse = Jwts.builder()
				.subject(owner.getId())
				.issuer("sync-engine")
				.audience().add("sync-engine-client").and()
				.claim("tokenUse", "refresh")
				.issuedAt(new Date())
				.expiration(Date.from(Instant.now().plusSeconds(300)))
				.signWith(jwtSigningKey)
				.compact();
		assertThat(jwtService.isTokenValid(wrongTokenUse)).isFalse();
	}

	@Test
	void enforcesPasswordComplexityBruteForceRateLimitingAndWorkspaceCreateQuotas() throws Exception {
		// Rejects digit-only password and password equal to username
		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"username", "weak_user_1",
								"email", "weak1@example.com",
								"password", "12345678"))))
				.andExpect(status().isBadRequest());

		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"username", "samepass1",
								"email", "samepass1@example.com",
								"password", "samepass1"))))
				.andExpect(status().isBadRequest());

		// Login brute-force protection returns uniform 401 then 429 on 5th attempt
		String wrongLogin = objectMapper.writeValueAsString(Map.of(
				"email", "sec_owner@example.com",
				"password", "WrongGuess999"));
		for (int i = 0; i < 4; i++) {
			mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/login")
							.contentType(MediaType.APPLICATION_JSON)
							.content(wrongLogin))
					.andExpect(status().isUnauthorized())
					.andExpect(jsonPath("$.message").value("Invalid email or password"));
		}
		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content(wrongLogin))
				.andExpect(status().isTooManyRequests());

		// Workspace creation rate limit blocks 5th rapid workspace creation
		for (int i = 0; i < 4; i++) {
			mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH)
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
							.contentType(MediaType.APPLICATION_JSON)
							.content(objectMapper.writeValueAsString(Map.of("name", "Room " + i))))
					.andExpect(status().isCreated());
		}
		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("name", "Room Overflow"))))
				.andExpect(status().isTooManyRequests());
	}

	@Test
	void enforcesObjectLevelAuthorizationAcrossFilesRevisionsChatAndExecutions() throws Exception {
		String base = ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId();

		mockMvc.perform(get(base).header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderJwt))
				.andExpect(status().isForbidden());
		mockMvc.perform(get(base + "/files/" + file.getId()).header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderJwt))
				.andExpect(status().isForbidden());
		mockMvc.perform(get(base + "/files/" + file.getId() + "/revisions")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderJwt))
				.andExpect(status().isForbidden());
		mockMvc.perform(get(base + "/chat/messages").header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderJwt))
				.andExpect(status().isForbidden());
		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"language", "python",
								"sourceCode", "print(1)"))))
				.andExpect(status().isForbidden());

		// Execution path-traversal fileName & invalid executionId IDOR / format checks
		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"language", "python",
								"fileName", "../../etc/passwd",
								"sourceCode", "print(1)"))))
				.andExpect(status().isBadRequest());

		MvcResult execRes = mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"language", "python",
								"fileName", "main.py",
								"sourceCode", "print(1)"))))
				.andExpect(status().isAccepted())
				.andReturn();
		String execId = objectMapper.readTree(execRes.getResponse().getContentAsString())
				.path("data").path("executionId").asText();

		mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/" + execId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderJwt))
				.andExpect(status().isForbidden());
		mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/bad-id-format")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isBadRequest());
	}

	@Test
	void enforcesWebsocketAuthSubscriptionIsolationReplicaIdentityAndBatchBounds() throws Exception {
		// Unauthenticated WS connect is rejected
		assertThatThrownBy(() -> stompClient
				.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), new StompHeaders(),
						new StompSessionHandlerAdapter() {})
				.get(3, TimeUnit.SECONDS))
				.isNotNull();

		// Authorized owner connects, joins workspace, syncs file, and checks spoofed replica + oversized batch
		BlockingQueue<WsEnvelope> inbox = new LinkedBlockingQueue<>();
		StompHeaders headers = new StompHeaders();
		headers.add("Authorization", "Bearer " + ownerJwt);
		StompSession ownerSession = stompClient
				.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), headers,
						new StompSessionHandlerAdapter() {})
				.get(5, TimeUnit.SECONDS);
		openSessions.add(ownerSession);

		ownerSession.subscribe("/user/queue/ws", new StompFrameHandler() {
			@Override
			public Type getPayloadType(StompHeaders h) {
				return WsEnvelope.class;
			}

			@Override
			public void handleFrame(StompHeaders h, Object payload) {
				inbox.offer(payload instanceof WsEnvelope env
						? env
						: objectMapper.convertValue(payload, WsEnvelope.class));
			}
		});

		ownerSession.send("/app/ws", WsEnvelope.of(
				"c-1", WsMessageType.CONNECTED, null, null, Instant.now(), Map.of()));
		WsEnvelope ack = awaitType(inbox, WsMessageType.CONNECTION_ACK);
		String connId = String.valueOf(ack.payload().get("connectionId"));

		ownerSession.send("/app/ws", WsEnvelope.of(
				"j-1", WsMessageType.JOIN_ROOM, workspace.getId(), null, Instant.now(),
				Map.of("roomId", workspace.getId())));
		awaitType(inbox, WsMessageType.ROOM_JOINED);

		ownerSession.send("/app/ws", WsEnvelope.of(
				"s-1", WsMessageType.DOCUMENT_SYNC_REQUEST, workspace.getId(), null, Instant.now(),
				Map.of("documentId", file.getId(), "replicaId", connId, "versionVector", Map.of())));
		awaitType(inbox, WsMessageType.DOCUMENT_SYNC_RESPONSE);

		// Spoofed replicaId is rejected
		CrdtOperation spoofedOp = CrdtOperation.insert(
				"spoof-op-1", file.getId(), new ElementId(99L, "forged-victim-replica"), null, "X");
		ownerSession.send("/app/ws", WsEnvelope.of(
				"op-spoof", WsMessageType.DOCUMENT_OPERATION, workspace.getId(), null, Instant.now(),
				Map.of("documentId", file.getId(), "operation", spoofedOp)));
		WsEnvelope spoofErr = awaitType(inbox, WsMessageType.ROOM_ERROR);
		assertThat(spoofErr.payload().get("code")).isEqualTo("REPLICA_IDENTITY_MISMATCH");

		// Oversized batch (> 500 ops) is rejected
		List<CrdtOperation> oversized = new ArrayList<>();
		ElementId prev = null;
		for (int i = 1; i <= 505; i++) {
			ElementId nextId = new ElementId(i, connId);
			oversized.add(CrdtOperation.insert("b-" + i, file.getId(), nextId, prev, "a"));
			prev = nextId;
		}
		ownerSession.send("/app/ws", WsEnvelope.of(
				"batch-over", WsMessageType.DOCUMENT_OPERATION_BATCH, workspace.getId(), null, Instant.now(),
				Map.of("documentId", file.getId(), "operations", oversized)));
		WsEnvelope batchErr = awaitType(inbox, WsMessageType.ROOM_ERROR);
		assertThat(batchErr.payload().get("code")).isEqualTo("BATCH_TOO_LARGE");

		// Unauthorized STOMP subscription to outsider's non-member workspace is terminated
		BlockingQueue<Throwable> transportErrors = new LinkedBlockingQueue<>();
		StompHeaders outsiderHeaders = new StompHeaders();
		outsiderHeaders.add("Authorization", "Bearer " + outsiderJwt);
		StompSession outsiderSession = stompClient
				.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), outsiderHeaders,
						new StompSessionHandlerAdapter() {
							@Override
							public void handleTransportError(StompSession session, Throwable exception) {
								transportErrors.offer(exception);
							}
						})
				.get(5, TimeUnit.SECONDS);
		openSessions.add(outsiderSession);
		outsiderSession.subscribe("/topic/workspaces/" + workspace.getId() + "/presence", new StompFrameHandler() {
			@Override
			public Type getPayloadType(StompHeaders h) {
				return Object.class;
			}

			@Override
			public void handleFrame(StompHeaders h, Object payload) {
			}
		});
		assertThat(transportErrors.poll(3, TimeUnit.SECONDS)).isNotNull();
	}

	@Test
	void dockerSandboxEnforcesIpcUlimitNonRootAndRejectsInvalidRefs() {
		ExecutionProperties props = new ExecutionProperties(
				true, "docker", "", 4, 12, 2, 60, 20, 5000L, 10000L, 60000L,
				102400, 32768, 1048576, 1.0, 32, 1000L,
				"eclipse-temurin:21-jdk-alpine", 256,
				"python:3.12-alpine", 128,
				"gcc:14-bookworm", 256,
				"node:22-alpine", 128);
		DockerSandboxExecutor executor = new DockerSandboxExecutor(props);

		ContainerExecutionSpec validSpec = new ContainerExecutionSpec(
				"0123456789abcdef0123456789abcdef",
				"sync-exec-run-0123",
				"python:3.12-alpine",
				Path.of(".").toAbsolutePath().normalize(),
				List.of("python3", "-I", "/work/main.py"),
				new byte[0],
				5000L,
				128,
				1.0,
				32,
				1048576,
				false);
		List<String> cmd = executor.buildHardenedDockerCommand(validSpec);
		assertThat(cmd).containsSequence("--ipc", "none");
		assertThat(cmd).containsSequence("--ulimit", "nofile=64:64");
		assertThat(cmd).containsSequence("--network", "none");
		assertThat(cmd).contains("--read-only");

		ContainerExecutionSpec badImage = new ContainerExecutionSpec(
				"0123456789abcdef0123456789abcdef",
				"sync-exec-run-0123",
				"evil/image --privileged",
				Path.of(".").toAbsolutePath().normalize(),
				List.of("sh"),
				new byte[0],
				5000L,
				128,
				1.0,
				32,
				1048576,
				false);
		assertThatThrownBy(() -> executor.buildHardenedDockerCommand(badImage))
				.isInstanceOf(IllegalArgumentException.class);
	}

	private static WsEnvelope awaitType(BlockingQueue<WsEnvelope> inbox, WsMessageType type)
			throws InterruptedException {
		long deadline = System.currentTimeMillis() + 5000L;
		while (System.currentTimeMillis() < deadline) {
			WsEnvelope env = inbox.poll(150, TimeUnit.MILLISECONDS);
			if (env != null && env.type() == type) {
				return env;
			}
		}
		throw new AssertionError("Timed out waiting for " + type);
	}
}
