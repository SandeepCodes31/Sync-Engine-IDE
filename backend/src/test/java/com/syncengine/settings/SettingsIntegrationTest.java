package com.syncengine.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.activity.model.WorkspaceActivityType;
import com.syncengine.activity.repository.WorkspaceActivityRepository;
import com.syncengine.activity.service.WorkspaceActivityService;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.notification.repository.NotificationRepository;
import com.syncengine.presence.manager.PresenceManager;
import com.syncengine.repository.RefreshTokenRepository;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import com.syncengine.settings.model.UserPreferencesEntity;
import com.syncengine.settings.repository.UserPreferencesRepository;
import com.syncengine.sharing.repository.WorkspaceInvitationRepository;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.session.ConnectionRegistry;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import jakarta.servlet.http.Cookie;
import java.lang.reflect.Type;
import java.time.Instant;
import java.util.List;
import java.util.Map;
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
import org.springframework.security.crypto.password.PasswordEncoder;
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
 * End-to-end integration tests for Settings APIs, password/session security,
 * MongoDB preference persistence, privacy/notification/workspace-default enforcement,
 * and live WebSocket settings updates.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class SettingsIntegrationTest {

	@LocalServerPort
	private int port;

	@Autowired
	private WebApplicationContext webApplicationContext;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private UserPreferencesRepository preferencesRepository;

	@Autowired
	private RefreshTokenRepository refreshTokenRepository;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	@Autowired
	private WorkspaceFileRepository workspaceFileRepository;

	@Autowired
	private WorkspaceInvitationRepository invitationRepository;

	@Autowired
	private NotificationRepository notificationRepository;

	@Autowired
	private WorkspaceActivityRepository activityRepository;

	@Autowired
	private WorkspaceActivityService activityService;

	@Autowired
	private PresenceManager presenceManager;

	@Autowired
	private RoomManager roomManager;

	@Autowired
	private ConnectionRegistry connectionRegistry;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private ObjectMapper objectMapper;

	private MockMvc mockMvc;
	private User alice;
	private User bob;
	private String aliceToken;
	private String bobToken;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();

		preferencesRepository.deleteAll();
		refreshTokenRepository.deleteAll();
		invitationRepository.deleteAll();
		notificationRepository.deleteAll();
		activityRepository.deleteAll();
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();

		Instant now = Instant.now();
		alice = userRepository.save(new User(
				"settings_alice",
				"alice_settings@example.com",
				passwordEncoder.encode("SecretPass123!"),
				now,
				now,
				true));
		bob = userRepository.save(new User(
				"settings_bob",
				"bob_settings@example.com",
				passwordEncoder.encode("SecretPass123!"),
				now,
				now,
				true));

		aliceToken = jwtService.generateAccessToken(alice);
		bobToken = jwtService.generateAccessToken(bob);
	}

	@Test
	void unauthenticatedRequestsAreRejected() throws Exception {
		mockMvc.perform(get("/api/v1/settings"))
				.andExpect(status().isUnauthorized());

		mockMvc.perform(patch("/api/v1/settings/editor")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{}"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void fetchesDefaultSettingsAndUpdatesProfilePersistingInMongoAndAuthMe() throws Exception {
		mockMvc.perform(get("/api/v1/settings")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.profile.username").value("settings_alice"))
				.andExpect(jsonPath("$.data.profile.displayName").value("settings_alice"))
				.andExpect(jsonPath("$.data.profile.avatarId").value("initials"))
				.andExpect(jsonPath("$.data.editor.fontSize").value(13))
				.andExpect(jsonPath("$.data.editor.tabSize").value(2))
				.andExpect(jsonPath("$.data.appearance.theme").value("dark"));

		// Invalid avatar preset rejected
		mockMvc.perform(patch("/api/v1/settings/profile")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"displayName":"Alice","bio":"Hi","avatarId":"invalid_preset"}
								"""))
				.andExpect(status().isBadRequest());

		mockMvc.perform(patch("/api/v1/settings/profile")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"displayName":"Alice Systems","bio":"CRDT maintainer","avatarId":"sky"}
								"""))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.profile.displayName").value("Alice Systems"))
				.andExpect(jsonPath("$.data.profile.bio").value("CRDT maintainer"))
				.andExpect(jsonPath("$.data.profile.avatarId").value("sky"));

		// Verify persistence via /auth/me without mutating username/email
		mockMvc.perform(get("/api/v1/auth/me")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.username").value("settings_alice"))
				.andExpect(jsonPath("$.data.email").value("alice_settings@example.com"))
				.andExpect(jsonPath("$.data.displayName").value("Alice Systems"))
				.andExpect(jsonPath("$.data.bio").value("CRDT maintainer"))
				.andExpect(jsonPath("$.data.avatarId").value("sky"));
	}

	@Test
	void editorAppearanceAndWorkspaceDefaultsAreValidatedPersistedAndAppliedToNewWorkspaces() throws Exception {
		// Invalid tabSize rejected
		mockMvc.perform(patch("/api/v1/settings/editor")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{
								  "fontSize":15,"tabSize":3,"wordWrap":"on","minimapEnabled":false,
								  "lineNumbers":"relative","autoSaveEnabled":true,"autoSaveDelayMs":2000,
								  "formatOnSave":true,"bracketPairColorization":false,"cursorStyle":"block"
								}
								"""))
				.andExpect(status().isBadRequest());

		// Valid editor preferences
		mockMvc.perform(patch("/api/v1/settings/editor")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{
								  "fontSize":16,"tabSize":4,"wordWrap":"on","minimapEnabled":false,
								  "lineNumbers":"relative","autoSaveEnabled":false,"autoSaveDelayMs":3000,
								  "formatOnSave":true,"bracketPairColorization":false,"cursorStyle":"block"
								}
								"""))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.fontSize").value(16))
				.andExpect(jsonPath("$.data.tabSize").value(4))
				.andExpect(jsonPath("$.data.autoSaveEnabled").value(false));

		// Bob's preferences remain isolated at defaults
		mockMvc.perform(get("/api/v1/settings")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.editor.fontSize").value(13));

		// Appearance Light mode persisted
		mockMvc.perform(patch("/api/v1/settings/appearance")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"theme":"light","editorTheme":"vs","uiDensity":"compact","reducedMotion":true}
								"""))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.theme").value("light"))
				.andExpect(jsonPath("$.data.reducedMotion").value(true));

		// Workspace defaults reject OWNER invite role
		mockMvc.perform(patch("/api/v1/settings/workspace")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{
								  "defaultRoleForInvites":"OWNER",
								  "defaultLanguage":"python",
								  "defaultStarterFileEnabled":true,
								  "confirmBeforeDelete":true,
								  "autoOpenLastWorkspace":true
								}
								"""))
				.andExpect(status().isBadRequest());

		// Valid workspace defaults with auto starter Python file
		mockMvc.perform(patch("/api/v1/settings/workspace")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{
								  "defaultRoleForInvites":"VIEWER",
								  "defaultLanguage":"python",
								  "defaultStarterFileEnabled":true,
								  "confirmBeforeDelete":true,
								  "autoOpenLastWorkspace":true
								}
								"""))
				.andExpect(status().isOk());

		MvcResult createdWs = mockMvc.perform(post("/api/v1/workspaces")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"name":"Python Defaults Lab","description":"Starter test"}
								"""))
				.andExpect(status().isCreated())
				.andReturn();

		JsonNode wsJson = objectMapper.readTree(createdWs.getResponse().getContentAsString());
		String wsId = wsJson.get("data").get("id").asText();
		List<WorkspaceFile> createdFiles =
				workspaceFileRepository.findByWorkspaceIdOrderByTypeAscNameAsc(wsId);
		assertThat(createdFiles).hasSize(1);
		assertThat(createdFiles.get(0).getName()).isEqualTo("main.py");
		assertThat(createdFiles.get(0).getLanguage()).isEqualTo("python");
	}

	@Test
	void privacyAndNotificationPreferencesAreEnforcedAcrossInvitationsDirectoryPresenceAndAlerts()
			throws Exception {
		// Bob disables incoming workspace invitations, email visibility, presence visibility, and invitation alerts
		mockMvc.perform(patch("/api/v1/settings/privacy")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{
								  "showOnlinePresence":false,
								  "showCurrentDocumentInPresence":false,
								  "showEmailInMemberDirectory":false,
								  "allowWorkspaceInvitations":false,
								  "showActivityInRecentFeed":false
								}
								"""))
				.andExpect(status().isOk());

		mockMvc.perform(patch("/api/v1/settings/notifications")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{
								  "inAppNotificationsEnabled":true,
								  "workspaceInvitations":false,
								  "roleAndMembershipChanges":true,
								  "chatMentionsAndMessages":true,
								  "activityFeedEvents":true,
								  "browserDesktopNotifications":false,
								  "soundEffectsEnabled":false
								}
								"""))
				.andExpect(status().isOk());

		Instant now = Instant.now();
		Workspace ws = workspaceRepository.save(new Workspace(
				"Privacy Enforcement Lab",
				"Verify backend controls",
				alice.getId(),
				List.of(
						new WorkspaceMember(alice.getId(), alice.getUsername(), alice.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(bob.getId(), bob.getUsername(), bob.getEmail(), WorkspaceRole.MEMBER, now)),
				now,
				now));

		// Member directory masks Bob's email as Private when viewed by Alice
		mockMvc.perform(get("/api/v1/workspaces/" + ws.getId())
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.members[?(@.userId=='" + bob.getId() + "')].email")
						.value(hasItem("Private")));

		// User search masks Bob's email as Hidden
		mockMvc.perform(get("/api/v1/users/search")
						.queryParam("query", "settings_bob")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[0].maskedEmail").value("Hidden"));

		// Presence hides Bob while still returning Alice
		WebSocketConnectionMetadata aliceConn = connectionRegistry.register(
				"conn-alice", alice.getId(), alice.getEmail(), alice.getUsername(), now);
		WebSocketConnectionMetadata bobConn = connectionRegistry.register(
				"conn-bob", bob.getId(), bob.getEmail(), bob.getUsername(), now);
		roomManager.joinRoom("conn-alice", alice.getId(), ws.getId());
		roomManager.joinRoom("conn-bob", bob.getId(), ws.getId());
		presenceManager.joinRoomPresence(aliceConn, ws.getId(), null);
		var bobJoin = presenceManager.joinRoomPresence(bobConn, ws.getId(), null);
		assertThat(bobJoin.selfView()).isNull();
		assertThat(presenceManager.getRoomCollaborators(ws.getId()))
				.extracting("userId")
				.containsExactly(alice.getId());
		presenceManager.leaveRoomPresence("conn-alice");
		presenceManager.leaveRoomPresence("conn-bob");
		roomManager.leaveRoom("conn-alice", ws.getId());
		roomManager.leaveRoom("conn-bob", ws.getId());
		connectionRegistry.remove("conn-alice");
		connectionRegistry.remove("conn-bob");

		// Activity feed skips optional COLLABORATOR_JOINED for Bob
		activityService.recordCollaboratorJoined(ws.getId(), bob.getId(), bob.getUsername(), null);
		activityService.flushPendingEventsNow();
		assertThat(activityRepository.findAll().stream()
				.filter(a -> a.getEventType() == WorkspaceActivityType.COLLABORATOR_JOINED
						&& bob.getId().equals(a.getActorUserId()))
				.toList()).isEmpty();

		// Workspace invitation to Bob is blocked by Bob's privacy preference (no invite, no notification)
		Workspace freshWs = workspaceRepository.save(new Workspace(
				"Invite Privacy Lab",
				"",
				alice.getId(),
				List.of(new WorkspaceMember(alice.getId(), alice.getUsername(), alice.getEmail(), WorkspaceRole.OWNER, now)),
				now,
				now));

		mockMvc.perform(post("/api/v1/workspaces/" + freshWs.getId() + "/invitations")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"identifier":"settings_bob","role":"MEMBER"}
								"""))
				.andExpect(status().isForbidden());
		assertThat(notificationRepository.countByRecipientUserIdAndReadFalse(bob.getId())).isZero();
	}

	@Test
	void passwordChangeAndSessionManagementEnforceSecurityAndInvalidateOldTokens() throws Exception {
		// Log in two separate devices
		MvcResult login1 = mockMvc.perform(post("/api/v1/auth/login")
						.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/130.0.0.0")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"email":"alice_settings@example.com","password":"SecretPass123!"}
								"""))
				.andExpect(status().isOk())
				.andReturn();
		Cookie cookie1 = login1.getResponse().getCookie("sync_refresh_token");
		String token1 = objectMapper.readTree(login1.getResponse().getContentAsString())
				.get("data").get("accessToken").asText();

		MvcResult login2 = mockMvc.perform(post("/api/v1/auth/login")
						.header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) Firefox/131.0")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"email":"alice_settings@example.com","password":"SecretPass123!"}
								"""))
				.andExpect(status().isOk())
				.andReturn();
		Cookie cookie2 = login2.getResponse().getCookie("sync_refresh_token");
		String token2 = objectMapper.readTree(login2.getResponse().getContentAsString())
				.get("data").get("accessToken").asText();

		// List active sessions from session 1
		MvcResult sessionsRes = mockMvc.perform(get("/api/v1/settings/sessions")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token1)
						.cookie(cookie1))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.totalActive").value(2))
				.andReturn();

		JsonNode sessionsJson = objectMapper.readTree(sessionsRes.getResponse().getContentAsString())
				.get("data").get("sessions");
		String otherSessionId = null;
		for (JsonNode s : sessionsJson) {
			if (!s.get("current").asBoolean()) {
				otherSessionId = s.get("sessionId").asText();
			}
		}
		assertThat(otherSessionId).isNotNull();

		// Wrong current password rejected
		mockMvc.perform(post("/api/v1/settings/change-password")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token1)
						.cookie(cookie1)
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{
								  "currentPassword":"WrongPassword9!",
								  "newPassword":"NewStrongPass99!",
								  "confirmNewPassword":"NewStrongPass99!"
								}
								"""))
				.andExpect(status().isUnauthorized());

		// Valid password change rotates active token and invalidates old tokens/sessions
		MvcResult pwChangeRes = mockMvc.perform(post("/api/v1/settings/change-password")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token1)
						.cookie(cookie1)
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{
								  "currentPassword":"SecretPass123!",
								  "newPassword":"NewStrongPass99!",
								  "confirmNewPassword":"NewStrongPass99!"
								}
								"""))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.session.accessToken").isNotEmpty())
				.andReturn();

		String freshTokenAfterChange = objectMapper.readTree(pwChangeRes.getResponse().getContentAsString())
				.get("data").get("session").get("accessToken").asText();

		// Old JWT from session 2 AND session 1 before rotation are now rejected
		mockMvc.perform(get("/api/v1/settings")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token2))
				.andExpect(status().isUnauthorized());

		// Other refresh cookie revoked
		mockMvc.perform(post("/api/v1/auth/refresh")
						.header("X-Requested-With", "XMLHttpRequest")
						.cookie(cookie2))
				.andExpect(status().isUnauthorized());

		// Fresh token after change still works seamlessly
		mockMvc.perform(get("/api/v1/settings")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + freshTokenAfterChange))
				.andExpect(status().isOk());

		// Old password cannot log in; new password logs in
		mockMvc.perform(post("/api/v1/auth/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"email":"alice_settings@example.com","password":"SecretPass123!"}
								"""))
				.andExpect(status().isUnauthorized());

		mockMvc.perform(post("/api/v1/auth/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"email":"alice_settings@example.com","password":"NewStrongPass99!"}
								"""))
				.andExpect(status().isOk());
	}

	@Test
	void emitsRealtimeSettingsUpdatedOverWebSocketToConnectedUser() throws Exception {
		WebSocketStompClient stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());

		StompHeaders connectHeaders = new StompHeaders();
		connectHeaders.add(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken);

		BlockingQueue<WsEnvelope> received = new LinkedBlockingQueue<>();
		StompSession session = stompClient
				.connectAsync(
						"ws://localhost:" + port + "/ws",
						new WebSocketHttpHeaders(),
						connectHeaders,
						new StompSessionHandlerAdapter() {})
				.get(5, TimeUnit.SECONDS);

		try {
			session.subscribe("/user/queue/ws", new StompFrameHandler() {
				@Override
				public Type getPayloadType(StompHeaders headers) {
					return WsEnvelope.class;
				}

				@Override
				public void handleFrame(StompHeaders headers, Object payload) {
					if (payload instanceof WsEnvelope env) {
						received.add(env);
					}
				}
			});

			// Drain initial connection frames cleanly before triggering settings update
			awaitMessageType(received, WsMessageType.CONNECTION_ACK);

			mockMvc.perform(patch("/api/v1/settings/editor")
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
							.contentType(MediaType.APPLICATION_JSON)
							.content("""
									{
									  "fontSize":14,"tabSize":2,"wordWrap":"on","minimapEnabled":true,
									  "lineNumbers":"on","autoSaveEnabled":true,"autoSaveDelayMs":1400,
									  "formatOnSave":false,"bracketPairColorization":true,"cursorStyle":"line"
									}
									"""))
					.andExpect(status().isOk());

			WsEnvelope settingsEvent = awaitMessageType(received, WsMessageType.USER_SETTINGS_UPDATED);
			assertThat(settingsEvent).isNotNull();
			assertThat(settingsEvent.type()).isEqualTo(WsMessageType.USER_SETTINGS_UPDATED);
			assertThat(settingsEvent.payload().get("category")).isEqualTo("editor");
			assertThat(preferencesRepository.findByUserId(alice.getId()))
					.isPresent()
					.get()
					.extracting(UserPreferencesEntity::getEditor)
					.extracting(e -> e.getFontSize())
					.isEqualTo(14);
		} finally {
			session.disconnect();
			stompClient.stop();
		}
	}

	private static WsEnvelope awaitMessageType(BlockingQueue<WsEnvelope> inbox, WsMessageType expected)
			throws InterruptedException {
		long deadline = System.currentTimeMillis() + 5_000L;
		while (System.currentTimeMillis() < deadline) {
			long remaining = Math.max(50L, deadline - System.currentTimeMillis());
			WsEnvelope env = inbox.poll(remaining, TimeUnit.MILLISECONDS);
			if (env != null && env.type() == expected) {
				return env;
			}
		}
		return null;
	}
}
