package com.syncengine.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.chat.dto.CreateChatMessageRequest;
import com.syncengine.chat.repository.ChatMessageRepository;
import com.syncengine.chat.service.ChatService;
import com.syncengine.dto.request.AddWorkspaceMemberRequest;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.notification.dto.NotificationResponse;
import com.syncengine.notification.model.NotificationType;
import com.syncengine.notification.repository.NotificationRepository;
import com.syncengine.notification.service.NotificationService;
import com.syncengine.redis.event.DistributedEventEnvelope;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.router.DistributedEventRouter;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import com.syncengine.service.WorkspaceService;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.service.WebSocketMessageSender;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest
@ActiveProfiles("test")
class GlobalSearchAndRealtimeNotificationTest {

	@Autowired
	private WebApplicationContext context;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	@Autowired
	private WorkspaceFileRepository workspaceFileRepository;

	@Autowired
	private ChatMessageRepository chatMessageRepository;

	@Autowired
	private NotificationRepository notificationRepository;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private ChatService chatService;

	@Autowired
	private WorkspaceService workspaceService;

	@Autowired
	private NotificationService notificationService;

	@Autowired
	private DistributedEventRouter distributedEventRouter;

	@MockitoSpyBean
	private WebSocketMessageSender messageSender;

	private MockMvc mockMvc;
	private User alice;
	private User bob;
	private User charlie;
	private User outsider;
	private Workspace sharedWorkspace;
	private Workspace secretWorkspace;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
		notificationRepository.deleteAll();
		chatMessageRepository.deleteAll();
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();

		Instant now = Instant.now();
		alice = userRepository.save(new User(
				"alice_search", "alice_search@example.com", "hash", now, now, true));
		bob = userRepository.save(new User(
				"bob_search", "bob_search@example.com", "hash", now, now, true));
		charlie = userRepository.save(new User(
				"charlie_alpha", "charlie_alpha@example.com", "hash", now, now, true));
		outsider = userRepository.save(new User(
				"eve_outsider", "eve_outsider@example.com", "hash", now, now, true));

		sharedWorkspace = workspaceRepository.save(new Workspace(
				"Alpha Sync Engine",
				"Distributed collaborative workspace",
				alice.getId(),
				List.of(
						new WorkspaceMember(alice.getId(), alice.getUsername(), alice.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(charlie.getId(), charlie.getUsername(), charlie.getEmail(), WorkspaceRole.ADMIN, now)),
				now,
				now));

		secretWorkspace = workspaceRepository.save(new Workspace(
				"Alpha Secret Vault",
				"Private outsider workspace",
				outsider.getId(),
				List.of(
						new WorkspaceMember(outsider.getId(), outsider.getUsername(), outsider.getEmail(), WorkspaceRole.OWNER, now)),
				now,
				now));

		WorkspaceFile folder = workspaceFileRepository.save(new WorkspaceFile(
				sharedWorkspace.getId(), "alpha-src", "/alpha-src", null, WorkspaceFileType.FOLDER,
				null, null, 0L, alice.getId(), alice.getId(), now, now));
		workspaceFileRepository.save(new WorkspaceFile(
				sharedWorkspace.getId(), "AlphaMain.ts", "/alpha-src/AlphaMain.ts", folder.getId(), WorkspaceFileType.FILE,
				"typescript", "export const alpha = true", 1L, alice.getId(), alice.getId(), now, now));

		workspaceFileRepository.save(new WorkspaceFile(
				secretWorkspace.getId(), "AlphaSecret.ts", "/AlphaSecret.ts", null, WorkspaceFileType.FILE,
				"typescript", "secret", 1L, outsider.getId(), outsider.getId(), now, now));
	}

	@Test
	void globalSearchReturnsAuthorizedWorkspacesFilesFoldersCollaboratorsAndExcludesOutsiderResources()
			throws Exception {
		String aliceToken = jwtService.generateAccessToken(alice);

		mockMvc.perform(get("/api/v1/search")
						.param("q", "alpha")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.workspaces", hasSize(1)))
				.andExpect(jsonPath("$.data.workspaces[0].name").value("Alpha Sync Engine"))
				.andExpect(jsonPath("$.data.files", hasSize(1)))
				.andExpect(jsonPath("$.data.files[0].name").value("AlphaMain.ts"))
				.andExpect(jsonPath("$.data.files[0].workspaceName").value("Alpha Sync Engine"))
				.andExpect(jsonPath("$.data.folders", hasSize(1)))
				.andExpect(jsonPath("$.data.folders[0].name").value("alpha-src"))
				.andExpect(jsonPath("$.data.collaborators", hasSize(1)))
				.andExpect(jsonPath("$.data.collaborators[0].username").value("charlie_alpha"));

		// Outsider should NOT see Alice's workspace, file, or folder
		String outsiderToken = jwtService.generateAccessToken(outsider);
		mockMvc.perform(get("/api/v1/search")
						.param("q", "AlphaMain")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.totalResults").value(0));

		// Blank query returns empty safely
		mockMvc.perform(get("/api/v1/search")
						.param("q", "   ")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.totalResults").value(0));
	}

	@Test
	void persistsAndPushesNotificationsForChatMessagesMemberAddMarkReadAndDistributedRedisEvents() {
		// 1. Direct member addition notifies existing owner/admin (charlie) and shares with target (bob)
		workspaceService.addMember(
				sharedWorkspace.getId(),
				alice.getId(),
				new AddWorkspaceMemberRequest(bob.getEmail(), "MEMBER"));

		assertThat(notificationRepository.countByRecipientUserIdAndReadFalse(bob.getId())).isEqualTo(1L);
		assertThat(notificationRepository.countByRecipientUserIdAndReadFalse(charlie.getId())).isEqualTo(1L);
		assertThat(notificationRepository.countByRecipientUserIdAndReadFalse(alice.getId())).isEqualTo(0L);

		// 2. Chat message persists CHAT_MESSAGE_RECEIVED notification for bob and charlie, never sender (alice) or outsider
		chatService.createMessage(
				sharedWorkspace.getId(),
				alice.getId(),
				new CreateChatMessageRequest(
						"Hello collaborators! Check AlphaMain.ts",
						"TEXT",
						null,
						null,
						"cli-" + UUID.randomUUID()),
				null,
				true);

		assertThat(notificationRepository.countByRecipientUserIdAndReadFalse(bob.getId())).isEqualTo(2L);
		assertThat(notificationRepository.countByRecipientUserIdAndReadFalse(charlie.getId())).isEqualTo(2L);
		assertThat(notificationRepository.countByRecipientUserIdAndReadFalse(alice.getId())).isEqualTo(0L);
		assertThat(notificationRepository.countByRecipientUserIdAndReadFalse(outsider.getId())).isEqualTo(0L);

		verify(messageSender, atLeastOnce()).sendToUserConnections(
				eq(bob.getId()),
				argThat((WsEnvelope env) -> env.type() == WsMessageType.NOTIFICATION_CREATED));
		verify(messageSender, never()).sendToUserConnections(
				eq(outsider.getId()),
				argThat((WsEnvelope env) -> env.type() == WsMessageType.NOTIFICATION_CREATED));

		// 3. Marking single & all notifications read pushes real-time read sync events
		var bobPage = notificationService.listNotifications(bob.getId(), 0, 10, false);
		String firstId = bobPage.items().get(0).id();
		notificationService.markAsRead(firstId, bob.getId());
		verify(messageSender, atLeastOnce()).sendToUserConnections(
				eq(bob.getId()),
				argThat((WsEnvelope env) -> env.type() == WsMessageType.NOTIFICATION_READ));

		notificationService.markAllAsRead(bob.getId());
		verify(messageSender, atLeastOnce()).sendToUserConnections(
				eq(bob.getId()),
				argThat((WsEnvelope env) -> env.type() == WsMessageType.NOTIFICATION_ALL_READ));

		// 4. Simulated remote Redis instance routes NOTIFICATION_CREATED to local user connections cleanly
		NotificationResponse remoteNotif = new NotificationResponse(
				"notif-dist-99",
				NotificationType.CHAT_MESSAGE_RECEIVED,
				"New message in Alpha Sync Engine",
				"@alice_search: ping",
				sharedWorkspace.getId(),
				sharedWorkspace.getName(),
				null,
				alice.getId(),
				alice.getUsername(),
				WorkspaceRole.MEMBER,
				false,
				null,
				Instant.now());
		DistributedEventEnvelope distEvent = new DistributedEventEnvelope(
				UUID.randomUUID().toString(),
				DistributedEventType.NOTIFICATION_CREATED,
				DistributedEventEnvelope.CURRENT_PROTOCOL_VERSION,
				"remote-instance-2",
				sharedWorkspace.getId(),
				sharedWorkspace.getId(),
				null,
				alice.getId(),
				null,
				Instant.now(),
				Map.of(
						"workspaceId", sharedWorkspace.getId(),
						"notification", remoteNotif,
						"targetUserIds", List.of(bob.getId()),
						"wsType", WsMessageType.NOTIFICATION_CREATED.name()));

		boolean routed = distributedEventRouter.route(distEvent);
		assertThat(routed).isTrue();
		verify(messageSender, atLeastOnce()).sendToUserConnections(
				eq(bob.getId()),
				argThat((WsEnvelope env) ->
						env.type() == WsMessageType.NOTIFICATION_CREATED
								&& "dist-".concat(distEvent.eventId()).equals(env.messageId())));
	}
}
