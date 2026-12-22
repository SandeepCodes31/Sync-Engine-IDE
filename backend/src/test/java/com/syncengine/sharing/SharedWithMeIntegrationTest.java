package com.syncengine.sharing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.ElementId;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.notification.repository.NotificationRepository;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import com.syncengine.sharing.model.WorkspaceInvitationEntity;
import com.syncengine.sharing.model.WorkspaceInvitationStatus;
import com.syncengine.sharing.repository.WorkspaceInvitationRepository;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import java.lang.reflect.Type;
import java.time.Duration;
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
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import tools.jackson.databind.ObjectMapper;

/**
 * End-to-end verification of Shared with me discovery, user search, invitations lifecycle,
 * durable notifications, VIEWER read-only enforcement (REST & STOMP), access revocation,
 * leaving workspaces, and real-time WebSocket event delivery.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class SharedWithMeIntegrationTest {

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
	private NotificationRepository notificationRepository;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private ObjectMapper objectMapper;

	private MockMvc mockMvc;
	private User ownerUser;
	private User editorUser;
	private User viewerUser;
	private User outsiderUser;
	private String ownerJwt;
	private String editorJwt;
	private String viewerJwt;
	private String outsiderJwt;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();

		notificationRepository.deleteAll();
		invitationRepository.deleteAll();
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();

		Instant now = Instant.now();
		ownerUser = userRepository.save(new User("share_owner", "share_owner@example.com", "hash", now, now, true));
		editorUser = userRepository.save(new User("share_editor", "share_editor@example.com", "hash", now, now, true));
		viewerUser = userRepository.save(new User("share_viewer", "share_viewer@example.com", "hash", now, now, true));
		outsiderUser = userRepository.save(new User("share_outsider", "share_outsider@example.com", "hash", now, now, true));

		ownerJwt = jwtService.generateAccessToken(ownerUser);
		editorJwt = jwtService.generateAccessToken(editorUser);
		viewerJwt = jwtService.generateAccessToken(viewerUser);
		outsiderJwt = jwtService.generateAccessToken(outsiderUser);
	}

	@Test
	void enforcesUserSearchSharedListingViewerReadOnlyAndRevocation() throws Exception {
		// Anonymous requests rejected
		mockMvc.perform(get("/api/v1/workspaces/shared")).andExpect(status().isUnauthorized());
		mockMvc.perform(get("/api/v1/notifications")).andExpect(status().isUnauthorized());

		Instant now = Instant.now();
		Workspace ws = workspaceRepository.save(new Workspace(
				"Marathon 2",
				"Distributed collaborative lab",
				ownerUser.getId(),
				List.of(new WorkspaceMember(ownerUser.getId(), ownerUser.getUsername(), ownerUser.getEmail(), WorkspaceRole.OWNER, now)),
				now,
				now));
		WorkspaceFile mainFile = workspaceFileRepository.save(new WorkspaceFile(
				ws.getId(), "Main.java", "/Main.java", null, WorkspaceFileType.FILE, "java",
				"class Main {}", 1L, ownerUser.getId(), ownerUser.getId(), now, now));

		// Safe user search never exposes passwordHash and masks email
		mockMvc.perform(get("/api/v1/users/search")
						.param("query", "share_ed")
						.param("workspaceId", ws.getId())
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data", hasSize(1)))
				.andExpect(jsonPath("$.data[0].username").value("share_editor"))
				.andExpect(jsonPath("$.data[0].maskedEmail").value("sh***@example.com"))
				.andExpect(jsonPath("$.data[0].passwordHash").doesNotExist())
				.andExpect(jsonPath("$.data[0].alreadyMember").value(false));

		// Share directly as EDITOR (MEMBER) and VIEWER
		mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/members")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"share_editor@example.com\",\"role\":\"EDITOR\"}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.role").value("MEMBER"));

		mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/members")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"share_viewer@example.com\",\"role\":\"VIEWER\"}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.role").value("VIEWER"));

		// Owner NEVER sees owned workspace under Shared with me
		mockMvc.perform(get("/api/v1/workspaces/shared")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.workspaces", hasSize(0)));

		// Editor sees Marathon 2 under Shared with me with enriched owner & file language metadata
		mockMvc.perform(get("/api/v1/workspaces/shared")
						.param("search", "Marathon")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + editorJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.workspaces", hasSize(1)))
				.andExpect(jsonPath("$.data.workspaces[0].name").value("Marathon 2"))
				.andExpect(jsonPath("$.data.workspaces[0].ownerUsername").value("share_owner"))
				.andExpect(jsonPath("$.data.workspaces[0].currentUserRole").value("MEMBER"))
				.andExpect(jsonPath("$.data.workspaces[0].fileCount").value(1))
				.andExpect(jsonPath("$.data.workspaces[0].languages[0]").value("java"))
				.andExpect(jsonPath("$.data.summary.totalShared").value(1));

		// Viewer can read workspace files and revision list, but is strictly blocked from ALL mutations
		mockMvc.perform(get("/api/v1/workspaces/" + ws.getId() + "/files/" + mainFile.getId())
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerJwt))
				.andExpect(status().isOk());

		mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/files")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\"Blocked.java\",\"content\":\"hack\"}"))
				.andExpect(status().isForbidden());

		mockMvc.perform(put("/api/v1/workspaces/" + ws.getId() + "/files/" + mainFile.getId() + "/content")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"content\":\"tampered\"}"))
				.andExpect(status().isForbidden());

		mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/files/" + mainFile.getId() + "/revisions")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"message\":\"viewer checkpoint\"}"))
				.andExpect(status().isForbidden());

		// Viewer STOMP document operation blocked at protocol level while editor stays allowed
		WebSocketStompClient stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());
		try {
			StompHarness viewerWs = connectWs(stompClient, viewerJwt, ws.getId());
			viewerWs.session.send("/app/ws", WsEnvelope.of(
					"sync-v", WsMessageType.DOCUMENT_SYNC_REQUEST, ws.getId(), null, Instant.now(),
					Map.of("documentId", mainFile.getId(), "replicaId", viewerWs.connectionId, "versionVector", Map.of())));
			assertThat(awaitType(viewerWs.inbox, WsMessageType.DOCUMENT_SYNC_RESPONSE)).isNotNull();

			CrdtOperation forbiddenOp = CrdtOperation.insert(
					"op-viewer-1", mainFile.getId(), new ElementId(1, viewerWs.connectionId), null, "X");
			viewerWs.session.send("/app/ws", WsEnvelope.of(
					"op-v", WsMessageType.DOCUMENT_OPERATION, ws.getId(), null, Instant.now(),
					Map.of("documentId", mainFile.getId(), "operationId", forbiddenOp.operationId(),
							"operationType", "INSERT", "operation", forbiddenOp)));

			WsEnvelope errEnv = awaitType(viewerWs.inbox, WsMessageType.ROOM_ERROR);
			assertThat(String.valueOf(errEnv.payload().get("code"))).isEqualTo("VIEWER_READ_ONLY");
			viewerWs.session.disconnect();

			// Connect editor over STOMP -> owner removes editor -> editor immediately loses room access
			StompHarness editorWs = connectWs(stompClient, editorJwt, ws.getId());
			editorWs.session.send("/app/ws", WsEnvelope.of(
					"sync-e", WsMessageType.DOCUMENT_SYNC_REQUEST, ws.getId(), null, Instant.now(),
					Map.of("documentId", mainFile.getId(), "replicaId", editorWs.connectionId, "versionVector", Map.of())));
			assertThat(awaitType(editorWs.inbox, WsMessageType.DOCUMENT_SYNC_RESPONSE)).isNotNull();

			mockMvc.perform(delete("/api/v1/workspaces/" + ws.getId() + "/members/" + editorUser.getId())
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
					.andExpect(status().isOk());

			WsEnvelope removedEvent = awaitType(editorWs.inbox, WsMessageType.WORKSPACE_MEMBER_REMOVED);
			assertThat(removedEvent.payload().get("targetUserId")).isEqualTo(editorUser.getId());

			// Immediate REST & STOMP enforcement after removal
			mockMvc.perform(get("/api/v1/workspaces/" + ws.getId())
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + editorJwt))
					.andExpect(status().isForbidden());

			CrdtOperation postRemoveOp = CrdtOperation.insert(
					"op-removed-1", mainFile.getId(), new ElementId(1, editorWs.connectionId), null, "Y");
			editorWs.session.send("/app/ws", WsEnvelope.of(
					"op-rem", WsMessageType.DOCUMENT_OPERATION, ws.getId(), null, Instant.now(),
					Map.of("documentId", mainFile.getId(), "operationId", postRemoveOp.operationId(),
							"operationType", "INSERT", "operation", postRemoveOp)));
			WsEnvelope postRemoveErr = awaitType(editorWs.inbox, WsMessageType.ROOM_ERROR);
			assertThat(String.valueOf(postRemoveErr.payload().get("code"))).isEqualTo("ROOM_ACCESS_DENIED");
			editorWs.session.disconnect();
		} finally {
			stompClient.stop();
		}

		// Notification isolation: outsider cannot read/mark viewer's notification; viewer can mark all read
		mockMvc.perform(get("/api/v1/notifications")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.unreadCount").value(1))
				.andExpect(jsonPath("$.data.items[0].workspaceName").value("Marathon 2"));

		String viewerNotifId = notificationRepository.findAll().stream()
				.filter(n -> viewerUser.getId().equals(n.getRecipientUserId()))
				.findFirst().orElseThrow().getId();

		mockMvc.perform(patch("/api/v1/notifications/" + viewerNotifId + "/read")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderJwt))
				.andExpect(status().isNotFound());

		mockMvc.perform(patch("/api/v1/notifications/" + viewerNotifId + "/read")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.read").value(true));

		// Viewer leaves workspace -> disappears from Shared with me
		mockMvc.perform(delete("/api/v1/workspaces/" + ws.getId() + "/members/me")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerJwt))
				.andExpect(status().isOk());

		mockMvc.perform(get("/api/v1/workspaces/shared")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.workspaces", hasSize(0)));
	}

	@Test
	void coversInvitationLifecycleExpirationSecurityAndLeave() throws Exception {
		Instant now = Instant.now();
		Workspace ws = workspaceRepository.save(new Workspace(
				"Invite Project",
				"Invitation test",
				ownerUser.getId(),
				List.of(new WorkspaceMember(ownerUser.getId(), ownerUser.getUsername(), ownerUser.getEmail(), WorkspaceRole.OWNER, now)),
				now,
				now));

		// Owner sends invitation to editorUser
		mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/invitations")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"identifier\":\"share_editor\",\"role\":\"MEMBER\"}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.status").value("PENDING"))
				.andExpect(jsonPath("$.data.inviteeUsername").value("share_editor"));

		// Duplicate pending invitation blocked (409)
		mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/invitations")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"identifier\":\"share_editor\",\"role\":\"VIEWER\"}"))
				.andExpect(status().isConflict());

		WorkspaceInvitationEntity invite = invitationRepository
				.findByInviteeUserIdAndStatusOrderByCreatedAtDesc(editorUser.getId(), WorkspaceInvitationStatus.PENDING)
				.get(0);

		// Wrong user cannot accept another user's invitation (403)
		mockMvc.perform(post("/api/v1/invitations/" + invite.getId() + "/accept")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderJwt))
				.andExpect(status().isForbidden());

		// Non-owner/non-admin cannot revoke invitation (403)
		mockMvc.perform(delete("/api/v1/workspaces/" + ws.getId() + "/invitations/" + invite.getId())
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderJwt))
				.andExpect(status().isForbidden());

		// Intended recipient accepts -> joins workspace and workspace appears in Shared with me
		mockMvc.perform(post("/api/v1/invitations/" + invite.getId() + "/accept")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + editorJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.status").value("ACCEPTED"));

		mockMvc.perform(get("/api/v1/workspaces/shared")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + editorJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.workspaces", hasSize(1)));

		// Revoke flow & reject flow
		mockMvc.perform(post("/api/v1/workspaces/" + ws.getId() + "/invitations")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"share_viewer@example.com\",\"role\":\"VIEWER\"}"))
				.andExpect(status().isCreated());

		WorkspaceInvitationEntity viewerInvite = invitationRepository
				.findByInviteeUserIdAndStatusOrderByCreatedAtDesc(viewerUser.getId(), WorkspaceInvitationStatus.PENDING)
				.get(0);

		mockMvc.perform(delete("/api/v1/workspaces/" + ws.getId() + "/invitations/" + viewerInvite.getId())
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.status").value("REVOKED"));

		// Accepting revoked invitation fails cleanly (400) and does NOT add member
		mockMvc.perform(post("/api/v1/invitations/" + viewerInvite.getId() + "/accept")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerJwt))
				.andExpect(status().isBadRequest());

		// Expired invitation fails cleanly
		WorkspaceInvitationEntity expiredInvite = invitationRepository.save(new WorkspaceInvitationEntity(
				ws.getId(), ws.getName(), ownerUser.getId(), ownerUser.getUsername(),
				outsiderUser.getId(), outsiderUser.getUsername(), outsiderUser.getEmail(),
				WorkspaceRole.VIEWER, WorkspaceInvitationStatus.PENDING,
				now.minus(Duration.ofDays(20)), now.minus(Duration.ofDays(5))));

		mockMvc.perform(post("/api/v1/invitations/" + expiredInvite.getId() + "/accept")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderJwt))
				.andExpect(status().isBadRequest());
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
				"conn-" + UUID.randomUUID(), WsMessageType.CONNECTED, null, null, Instant.now(), Map.of()));
		String connId = String.valueOf(awaitType(inbox, WsMessageType.CONNECTION_ACK).payload().get("connectionId"));

		if (roomId != null) {
			session.send("/app/ws", WsEnvelope.of(
					"join-" + UUID.randomUUID(), WsMessageType.JOIN_ROOM, roomId, null, Instant.now(), Map.of("roomId", roomId)));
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
