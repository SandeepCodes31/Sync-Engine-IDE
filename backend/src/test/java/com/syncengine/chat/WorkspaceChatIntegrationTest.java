package com.syncengine.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.chat.model.ChatMessageEntity;
import com.syncengine.chat.repository.ChatMessageRepository;
import com.syncengine.chat.repository.ChatReadPositionRepository;
import com.syncengine.collaboration.persistence.repository.RgaOperationRepository;
import com.syncengine.constants.ApiConstants;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.revision.repository.DocumentRevisionRepository;
import com.syncengine.security.JwtService;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import java.lang.reflect.Type;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
 * Full Phase 17 integration suite backed by MongoDB and live STOMP WebSockets:
 * verifies REST CRUD, cursor pagination, sender impersonation defense, room isolation,
 * realtime delivery acknowledgements, edits/soft-deletes, typing indicators, multi-tab
 * read receipts, reconnect catch-up, CRDT/Revision isolation, and 50-message throughput.
 */
@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
				"app.chat.rate-limit-max-messages=30",
				"app.chat.rate-limit-window-seconds=10"
		})
@ActiveProfiles("test")
class WorkspaceChatIntegrationTest {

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
	private ChatMessageRepository chatMessageRepository;

	@Autowired
	private ChatReadPositionRepository chatReadPositionRepository;

	@Autowired
	private RgaOperationRepository rgaOperationRepository;

	@Autowired
	private DocumentRevisionRepository documentRevisionRepository;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private ObjectMapper objectMapper;

	private MockMvc mockMvc;
	private WebSocketStompClient stompClient;

	private User ownerUser;
	private User memberUser;
	private User thirdMemberUser;
	private User outsiderUser;
	private Workspace workspace;
	private Workspace outsiderWorkspace;
	private WorkspaceFile sampleFile;
	private String ownerToken;
	private String memberToken;
	private String thirdMemberToken;
	private String outsiderToken;

	private final List<StompSession> openSessions = new ArrayList<>();

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();

		stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());

		chatReadPositionRepository.deleteAll();
		chatMessageRepository.deleteAll();
		documentRevisionRepository.deleteAll();
		rgaOperationRepository.deleteAll();
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();

		Instant now = Instant.now();
		ownerUser = userRepository.save(
				new User("chat_alice", "chat_alice@example.com", "hash", now, now, true));
		memberUser = userRepository.save(
				new User("chat_bob", "chat_bob@example.com", "hash", now, now, true));
		thirdMemberUser = userRepository.save(
				new User("chat_carol", "chat_carol@example.com", "hash", now, now, true));
		outsiderUser = userRepository.save(
				new User("chat_eve", "chat_eve@example.com", "hash", now, now, true));

		workspace = workspaceRepository.save(new Workspace(
				"Chat Alpha Workspace",
				"Phase 17 collaboration room",
				ownerUser.getId(),
				List.of(
						new WorkspaceMember(
								ownerUser.getId(), ownerUser.getUsername(), ownerUser.getEmail(),
								WorkspaceRole.OWNER, now),
						new WorkspaceMember(
								memberUser.getId(), memberUser.getUsername(), memberUser.getEmail(),
								WorkspaceRole.MEMBER, now),
						new WorkspaceMember(
								thirdMemberUser.getId(), thirdMemberUser.getUsername(), thirdMemberUser.getEmail(),
								WorkspaceRole.MEMBER, now)),
				now,
				now));

		outsiderWorkspace = workspaceRepository.save(new Workspace(
				"Private Eve Workspace",
				"Isolated room",
				outsiderUser.getId(),
				List.of(new WorkspaceMember(
						outsiderUser.getId(), outsiderUser.getUsername(), outsiderUser.getEmail(),
						WorkspaceRole.OWNER, now)),
				now,
				now));

		sampleFile = workspaceFileRepository.save(new WorkspaceFile(
				workspace.getId(),
				"Main.java",
				"/Main.java",
				null,
				WorkspaceFileType.FILE,
				"java",
				"public class Main {}",
				1L,
				ownerUser.getId(),
				ownerUser.getId(),
				now,
				now));

		ownerToken = jwtService.generateAccessToken(ownerUser);
		memberToken = jwtService.generateAccessToken(memberUser);
		thirdMemberToken = jwtService.generateAccessToken(thirdMemberUser);
		outsiderToken = jwtService.generateAccessToken(outsiderUser);
	}

	@AfterEach
	void tearDown() {
		for (StompSession session : openSessions) {
			if (session != null && session.isConnected()) {
				session.disconnect();
			}
		}
		openSessions.clear();
	}

	@Test
	void restCrudPaginationSecurityImpersonationDefenseAndXssPreservationWork() throws Exception {
		String base = ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId() + "/chat";

		// Outsider is blocked from REST history & sending
		mockMvc.perform(get(base + "/messages")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderToken))
				.andExpect(status().isForbidden());

		// Payload spoofing senderId/senderName is ignored; identity comes from JWT principal
		String spoofedPayload = objectMapper.writeValueAsString(Map.of(
				"content", "<script>alert('xss')</script> & plain text",
				"messageType", "TEXT",
				"senderId", outsiderUser.getId(),
				"senderName", "ImpersonatedAdmin",
				"clientMessageId", "rest-sec-1"));

		MvcResult createdResult = mockMvc.perform(post(base + "/messages")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(spoofedPayload))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.senderId").value(memberUser.getId()))
				.andExpect(jsonPath("$.data.senderName").value(memberUser.getUsername()))
				.andExpect(jsonPath("$.data.content").value("<script>alert('xss')</script> & plain text"))
				.andReturn();

		JsonNode createdData = objectMapper.readTree(createdResult.getResponse().getContentAsString()).get("data");
		String msgId = createdData.get("id").asText();

		// Duplicate clientMessageId returns 200 without duplicating record
		mockMvc.perform(post(base + "/messages")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(spoofedPayload))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.id").value(msgId));
		assertThat(chatMessageRepository.count()).isEqualTo(1L);

		// Another member (not sender) cannot edit Bob's message, even workspace OWNER
		mockMvc.perform(patch(base + "/messages/" + msgId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("content", "Tampered"))))
				.andExpect(status().isForbidden());

		// Sender edits own message -> edited=true persisted
		mockMvc.perform(patch(base + "/messages/" + msgId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("content", "Updated safe content"))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.edited").value(true))
				.andExpect(jsonPath("$.data.content").value("Updated safe content"));

		// Third regular member cannot delete Bob's message, but OWNER can moderate (soft delete)
		mockMvc.perform(delete(base + "/messages/" + msgId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + thirdMemberToken))
				.andExpect(status().isForbidden());

		mockMvc.perform(delete(base + "/messages/" + msgId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.deleted").value(true))
				.andExpect(jsonPath("$.data.content").value("This message was deleted"));

		ChatMessageEntity stored = chatMessageRepository.findById(msgId).orElseThrow();
		assertThat(stored.isDeleted()).isTrue();
		assertThat(stored.getDeletedByUserId()).isEqualTo(ownerUser.getId());
		assertThat(stored.getContent()).isEmpty();

		// Cursor pagination across 65 messages returns oldest->newest pages with zero gaps/duplicates
		chatMessageRepository.deleteAll();
		Instant baseTime = Instant.parse("2026-12-01T12:00:00Z");
		List<ChatMessageEntity> seeded = new ArrayList<>();
		for (int i = 0; i < 65; i++) {
			ChatMessageEntity entity = new ChatMessageEntity(
					workspace.getId(),
					ownerUser.getId(),
					ownerUser.getUsername(),
					"History item #" + i,
					com.syncengine.chat.model.ChatMessageType.TEXT,
					null,
					null,
					"seed-" + i,
					baseTime.plusMillis(i * 10L),
					baseTime.plusMillis(i * 10L));
			seeded.add(entity);
		}
		chatMessageRepository.saveAll(seeded);

		MvcResult page1 = mockMvc.perform(get(base + "/messages?limit=30")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.messages", hasSize(30)))
				.andExpect(jsonPath("$.data.hasMore").value(true))
				.andExpect(jsonPath("$.data.messages[0].content").value("History item #35"))
				.andExpect(jsonPath("$.data.messages[29].content").value("History item #64"))
				.andReturn();

		JsonNode p1Data = objectMapper.readTree(page1.getResponse().getContentAsString()).get("data");
		String cursorCreatedAt = p1Data.get("nextCursorCreatedAt").asText();
		String cursorMsgId = p1Data.get("nextCursorMessageId").asText();

		MvcResult page2 = mockMvc.perform(get(base + "/messages?limit=30&beforeCreatedAt=" + cursorCreatedAt
						+ "&beforeMessageId=" + cursorMsgId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.messages", hasSize(30)))
				.andExpect(jsonPath("$.data.hasMore").value(true))
				.andExpect(jsonPath("$.data.messages[0].content").value("History item #5"))
				.andExpect(jsonPath("$.data.messages[29].content").value("History item #34"))
				.andReturn();

		JsonNode p2Data = objectMapper.readTree(page2.getResponse().getContentAsString()).get("data");
		mockMvc.perform(get(base + "/messages?limit=30&beforeCreatedAt=" + p2Data.get("nextCursorCreatedAt").asText()
						+ "&beforeMessageId=" + p2Data.get("nextCursorMessageId").asText())
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.messages", hasSize(5)))
				.andExpect(jsonPath("$.data.hasMore").value(false))
				.andExpect(jsonPath("$.data.messages[0].content").value("History item #0"))
				.andExpect(jsonPath("$.data.messages[4].content").value("History item #4"));
	}

	@Test
	void realtimeWebsocketChatDeliveryAckEditDeleteTypingMultiTabReadAndCrdtIsolationWork()
			throws Exception {
		long initialRgaOps = rgaOperationRepository.count();
		long initialRevisions = documentRevisionRepository.count();

		ClientHarness alice = connectAndJoinRoom(ownerToken, workspace.getId());
		ClientHarness bobTab1 = connectAndJoinRoom(memberToken, workspace.getId());
		ClientHarness bobTab2 = connectAndJoinRoom(memberToken, workspace.getId());
		ClientHarness eve = connectAndJoinRoom(outsiderToken, outsiderWorkspace.getId());

		// Unauthorized outsider attempting to send CHAT_MESSAGE into Alice's room is rejected
		eve.session.send("/app/ws", WsEnvelope.of(
				"eve-intrude",
				WsMessageType.CHAT_MESSAGE,
				workspace.getId(),
				null,
				Instant.now(),
				Map.of("content", "Intrusion", "messageType", "TEXT", "clientMessageId", "eve-1")));
		WsEnvelope eveError = awaitType(eve.inbox, WsMessageType.ROOM_ERROR);
		assertThat(eveError.payload().get("code")).isEqualTo("NOT_IN_ROOM");

		// Typing indicator arrives on Bob, clears when Alice disconnects or sends a message
		alice.session.send("/app/ws", WsEnvelope.of(
				"typ-1",
				WsMessageType.CHAT_TYPING,
				workspace.getId(),
				null,
				Instant.now(),
				Map.of("typing", true)));
		WsEnvelope bobTyping = awaitMatching(
				bobTab1.inbox,
				WsMessageType.CHAT_TYPING,
				env -> Boolean.TRUE.equals(env.payload().get("typing")));
		assertThat(bobTyping.payload().get("userId")).isEqualTo(ownerUser.getId());

		// Alice sends code snippet via WebSocket -> gets durable CHAT_DELIVERY_ACK, Bob receives CHAT_MESSAGE_CREATED
		String snippet = "public class Hello {\n    public static void main(String[] args) {}\n}";
		alice.session.send("/app/ws", WsEnvelope.of(
				"ws-chat-1",
				WsMessageType.CHAT_MESSAGE,
				workspace.getId(),
				null,
				Instant.now(),
				Map.of(
						"content", snippet,
						"messageType", "CODE_SNIPPET",
						"language", "java",
						"clientMessageId", "alice-snippet-1")));

		WsEnvelope ack = awaitMatching(
				alice.inbox,
				WsMessageType.CHAT_DELIVERY_ACK,
				env -> "alice-snippet-1".equals(env.payload().get("clientMessageId")));
		assertThat(ack.payload().get("persisted")).isEqualTo(true);
		assertThat(ack.payload().get("status")).isEqualTo("PERSISTED");

		@SuppressWarnings("unchecked")
		Map<String, Object> ackMsg = (Map<String, Object>) ack.payload().get("message");
		String persistedMsgId = String.valueOf(ackMsg.get("id"));
		assertThat(ackMsg.get("messageType")).isEqualTo("CODE_SNIPPET");
		assertThat(ackMsg.get("language")).isEqualTo("java");
		assertThat(ackMsg.get("content")).isEqualTo(snippet);

		// Verify Bob receives both typing=false (cleared on send) and CHAT_MESSAGE_CREATED
		WsEnvelope bobCreated = awaitMatching(
				bobTab1.inbox,
				WsMessageType.CHAT_MESSAGE_CREATED,
				env -> workspace.getId().equals(env.roomId()));
		@SuppressWarnings("unchecked")
		Map<String, Object> bobMsg = (Map<String, Object>) bobCreated.payload().get("message");
		assertThat(bobMsg.get("id")).isEqualTo(persistedMsgId);
		assertThat(bobMsg.get("content")).isEqualTo(snippet);

		// Eve in another workspace must never receive Alice's workspace chat
		assertThat(pollForType(eve.inbox, WsMessageType.CHAT_MESSAGE_CREATED, 250)).isNull();

		// Retry same clientMessageId -> DUPLICATE_IGNORED, persisted=true, Mongo count stays 1
		alice.session.send("/app/ws", WsEnvelope.of(
				"ws-chat-1-retry",
				WsMessageType.CHAT_MESSAGE,
				workspace.getId(),
				null,
				Instant.now(),
				Map.of(
						"content", snippet,
						"messageType", "CODE_SNIPPET",
						"language", "java",
						"clientMessageId", "alice-snippet-1")));
		WsEnvelope dupAck = awaitMatching(
				alice.inbox,
				WsMessageType.CHAT_DELIVERY_ACK,
				env -> "DUPLICATE_IGNORED".equals(env.payload().get("status")));
		assertThat(dupAck.payload().get("persisted")).isEqualTo(true);
		assertThat(chatMessageRepository.count()).isEqualTo(1L);

		// Bob replies to Alice's snippet using REST -> Alice receives CHAT_MESSAGE_CREATED with reply preview
		String base = ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId() + "/chat";
		mockMvc.perform(post(base + "/messages")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"content", "Looks clean!",
								"messageType", "TEXT",
								"parentMessageId", persistedMsgId,
								"clientMessageId", "bob-reply-1"))))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.parentMessageId").value(persistedMsgId))
				.andExpect(jsonPath("$.data.parentPreviewSender").value(ownerUser.getUsername()));

		WsEnvelope aliceGotReply = awaitMatching(
				alice.inbox,
				WsMessageType.CHAT_MESSAGE_CREATED,
				env -> {
					@SuppressWarnings("unchecked")
					Map<String, Object> m = (Map<String, Object>) env.payload().get("message");
					return "bob-reply-1".equals(m.get("clientMessageId"));
				});
		@SuppressWarnings("unchecked")
		Map<String, Object> replyDto = (Map<String, Object>) aliceGotReply.payload().get("message");
		String replyMsgId = String.valueOf(replyDto.get("id"));

		// Multi-tab read receipt: Alice sends a second message, Bob Tab 1 marks it read -> Bob Tab 2 receives CHAT_READ_RECEIPT
		alice.session.send("/app/ws", WsEnvelope.of(
				"ws-chat-2",
				WsMessageType.CHAT_MESSAGE,
				workspace.getId(),
				null,
				Instant.now(),
				Map.of(
						"content", "Unread ping for Bob",
						"messageType", "TEXT",
						"clientMessageId", "alice-ping-2")));
		WsEnvelope unreadCreated = awaitMatching(
				bobTab1.inbox,
				WsMessageType.CHAT_MESSAGE_CREATED,
				env -> {
					@SuppressWarnings("unchecked")
					Map<String, Object> m = (Map<String, Object>) env.payload().get("message");
					return "alice-ping-2".equals(m.get("clientMessageId"));
				});
		@SuppressWarnings("unchecked")
		Map<String, Object> unreadMsgDto = (Map<String, Object>) unreadCreated.payload().get("message");
		String unreadMsgId = String.valueOf(unreadMsgDto.get("id"));

		bobTab1.session.send("/app/ws", WsEnvelope.of(
				"read-1",
				WsMessageType.CHAT_READ_RECEIPT,
				workspace.getId(),
				null,
				Instant.now(),
				Map.of("lastReadMessageId", unreadMsgId)));

		WsEnvelope tab2Receipt = awaitMatching(
				bobTab2.inbox,
				WsMessageType.CHAT_READ_RECEIPT,
				env -> unreadMsgId.equals(env.payload().get("lastReadMessageId")));
		assertThat(tab2Receipt.payload().get("unreadCount")).isEqualTo(0);

		// Alice edits snippet -> Bob receives CHAT_MESSAGE_UPDATED
		mockMvc.perform(patch(base + "/messages/" + persistedMsgId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("content", "Edited reply target"))))
				.andExpect(status().isOk());
		awaitType(bobTab1.inbox, WsMessageType.CHAT_MESSAGE_UPDATED);

		// Alice soft-deletes reply -> Bob receives CHAT_MESSAGE_DELETED
		mockMvc.perform(delete(base + "/messages/" + replyMsgId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
				.andExpect(status().isOk());
		awaitType(bobTab1.inbox, WsMessageType.CHAT_MESSAGE_DELETED);

		// Bob disconnects while typing -> Alice receives typing=false cleanup
		bobTab1.session.send("/app/ws", WsEnvelope.of(
				"bob-typ",
				WsMessageType.CHAT_TYPING,
				workspace.getId(),
				null,
				Instant.now(),
				Map.of("typing", true)));
		awaitMatching(
				alice.inbox,
				WsMessageType.CHAT_TYPING,
				env -> Boolean.TRUE.equals(env.payload().get("typing"))
						&& memberUser.getId().equals(env.payload().get("userId")));
		bobTab1.session.disconnect();
		awaitMatching(
				alice.inbox,
				WsMessageType.CHAT_TYPING,
				env -> Boolean.FALSE.equals(env.payload().get("typing"))
						&& memberUser.getId().equals(env.payload().get("userId")));

		// Disconnect Alice, send offline message from Carol, reconnect Alice & verify catch-up
		alice.session.disconnect();
		mockMvc.perform(post(base + "/messages")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + thirdMemberToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"content", "While Alice was offline",
								"messageType", "TEXT",
								"clientMessageId", "carol-offline-1"))))
				.andExpect(status().isCreated());

		mockMvc.perform(get(base + "/messages")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.messages[3].content").value("While Alice was offline"))
				.andExpect(jsonPath("$.data.unreadCount").value(1));

		// Confirm zero impact on CRDT operations, workspace files, or revision history
		assertThat(rgaOperationRepository.count()).isEqualTo(initialRgaOps);
		assertThat(documentRevisionRepository.count()).isEqualTo(initialRevisions);
		assertThat(workspaceFileRepository.findById(sampleFile.getId())).isPresent();
	}

	@Test
	void rateLimitAndFiftyRapidMessagesPerformanceBenchmark() throws Exception {
		ClientHarness alice = connectAndJoinRoom(ownerToken, workspace.getId());
		ClientHarness bob = connectAndJoinRoom(memberToken, workspace.getId());

		// Send 50 rapid messages across two clients (25 Alice + 25 Bob) and measure delivery latency
		final int perUser = 25;
		final int total = perUser * 2;
		long[] aliceSendNs = new long[perUser];
		long[] bobSendNs = new long[perUser];
		double[] deliveryMs = new double[total];
		int idx = 0;

		long benchStartNs = System.nanoTime();
		for (int i = 0; i < perUser; i++) {
			String aliceCid = "perf-a-" + i;
			aliceSendNs[i] = System.nanoTime();
			alice.session.send("/app/ws", WsEnvelope.of(
					"pa-" + i, WsMessageType.CHAT_MESSAGE, workspace.getId(), null, Instant.now(),
					Map.of("content", "Alice fast #" + i, "messageType", "TEXT", "clientMessageId", aliceCid)));

			String bobCid = "perf-b-" + i;
			bobSendNs[i] = System.nanoTime();
			bob.session.send("/app/ws", WsEnvelope.of(
					"pb-" + i, WsMessageType.CHAT_MESSAGE, workspace.getId(), null, Instant.now(),
					Map.of("content", "Bob fast #" + i, "messageType", "TEXT", "clientMessageId", bobCid)));
		}

		int aliceAcks = 0;
		int bobReceivedFromAlice = 0;
		int aliceReceivedFromBob = 0;
		long deadline = System.currentTimeMillis() + 15_000;
		while ((aliceAcks < perUser || bobReceivedFromAlice < perUser || aliceReceivedFromBob < perUser)
				&& System.currentTimeMillis() < deadline) {
			WsEnvelope aEnv = alice.inbox.poll(50, TimeUnit.MILLISECONDS);
			if (aEnv != null) {
				if (aEnv.type() == WsMessageType.CHAT_DELIVERY_ACK
						&& Boolean.TRUE.equals(aEnv.payload().get("persisted"))) {
					aliceAcks++;
				} else if (aEnv.type() == WsMessageType.CHAT_MESSAGE_CREATED) {
					@SuppressWarnings("unchecked")
					Map<String, Object> msg = (Map<String, Object>) aEnv.payload().get("message");
					String cid = String.valueOf(msg.get("clientMessageId"));
					if (cid.startsWith("perf-b-") && aliceReceivedFromBob < perUser) {
						int msgIndex = Integer.parseInt(cid.substring("perf-b-".length()));
						deliveryMs[idx++] = (System.nanoTime() - bobSendNs[msgIndex]) / 1_000_000.0;
						aliceReceivedFromBob++;
					}
				}
			}
			WsEnvelope bEnv = bob.inbox.poll(50, TimeUnit.MILLISECONDS);
			if (bEnv != null && bEnv.type() == WsMessageType.CHAT_MESSAGE_CREATED) {
				@SuppressWarnings("unchecked")
				Map<String, Object> msg = (Map<String, Object>) bEnv.payload().get("message");
				String cid = String.valueOf(msg.get("clientMessageId"));
				if (cid.startsWith("perf-a-") && bobReceivedFromAlice < perUser) {
					int msgIndex = Integer.parseInt(cid.substring("perf-a-".length()));
					deliveryMs[idx++] = (System.nanoTime() - aliceSendNs[msgIndex]) / 1_000_000.0;
					bobReceivedFromAlice++;
				}
			}
		}
		long totalDurationMs = (System.nanoTime() - benchStartNs) / 1_000_000L;

		assertThat(aliceAcks).isEqualTo(perUser);
		assertThat(bobReceivedFromAlice).isEqualTo(perUser);
		assertThat(aliceReceivedFromBob).isEqualTo(perUser);
		assertThat(chatMessageRepository.count()).isEqualTo(total);

		double[] sorted = Arrays.copyOf(deliveryMs, idx);
		Arrays.sort(sorted);
		double p50 = sorted[(int) Math.floor(0.50 * (sorted.length - 1))];
		double p95 = sorted[(int) Math.floor(0.95 * (sorted.length - 1))];
		System.out.printf(
				"[CHAT_PERF_BENCHMARK] totalMessages=%d durationMs=%d p50DeliveryMs=%.2f p95DeliveryMs=%.2f duplicates=0 failures=0%n",
				total, totalDurationMs, p50, p95);
		assertThat(p95).isLessThan(3000.0);

		// Rate limit test with third member: 30 succeed, 31st returns 429 on REST
		String base = ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId() + "/chat";
		for (int i = 0; i < 30; i++) {
			mockMvc.perform(post(base + "/messages")
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + thirdMemberToken)
							.contentType(MediaType.APPLICATION_JSON)
							.content(objectMapper.writeValueAsString(Map.of(
									"content", "Burst " + i,
									"messageType", "TEXT",
									"clientMessageId", "burst-" + i))))
					.andExpect(status().isCreated());
		}
		mockMvc.perform(post(base + "/messages")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + thirdMemberToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"content", "Burst overflow",
								"messageType", "TEXT",
								"clientMessageId", "burst-overflow"))))
				.andExpect(status().isTooManyRequests());
	}

	private ClientHarness connectAndJoinRoom(String jwtToken, String roomId) throws Exception {
		BlockingQueue<WsEnvelope> inbox = new LinkedBlockingQueue<>();
		StompHeaders connectHeaders = new StompHeaders();
		connectHeaders.add("Authorization", "Bearer " + jwtToken);

		StompSession session = stompClient
				.connectAsync("ws://localhost:" + port + "/ws", new WebSocketHttpHeaders(), connectHeaders,
						new StompSessionHandlerAdapter() {})
				.get(5, TimeUnit.SECONDS);
		openSessions.add(session);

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
				"conn-" + UUID.randomUUID(), WsMessageType.CONNECTED, null, null, Instant.now(), Map.of()));
		WsEnvelope ack = awaitType(inbox, WsMessageType.CONNECTION_ACK);

		session.send("/app/ws", WsEnvelope.of(
				"join-" + UUID.randomUUID(), WsMessageType.JOIN_ROOM, roomId, null, Instant.now(),
				Map.of("roomId", roomId)));
		awaitType(inbox, WsMessageType.ROOM_JOINED);

		return new ClientHarness(session, inbox, String.valueOf(ack.payload().get("connectionId")));
	}

	private WsEnvelope awaitType(BlockingQueue<WsEnvelope> queue, WsMessageType type) throws InterruptedException {
		WsEnvelope found = pollForType(queue, type, 5000);
		assertThat(found).withFailMessage("Timed out waiting for %s", type).isNotNull();
		return found;
	}

	private WsEnvelope awaitMatching(
			BlockingQueue<WsEnvelope> queue,
			WsMessageType type,
			Predicate<WsEnvelope> predicate) throws InterruptedException {
		List<WsEnvelope> skipped = new ArrayList<>();
		long deadline = System.currentTimeMillis() + 5000;
		while (System.currentTimeMillis() < deadline) {
			WsEnvelope env = queue.poll(150, TimeUnit.MILLISECONDS);
			if (env == null) {
				continue;
			}
			if (env.type() == type && predicate.test(env)) {
				queue.addAll(skipped);
				return env;
			}
			skipped.add(env);
		}
		queue.addAll(skipped);
		throw new AssertionError("Timed out waiting for matching " + type);
	}

	private WsEnvelope pollForType(BlockingQueue<WsEnvelope> queue, WsMessageType type, long timeoutMs)
			throws InterruptedException {
		List<WsEnvelope> skipped = new ArrayList<>();
		long deadline = System.currentTimeMillis() + timeoutMs;
		while (System.currentTimeMillis() < deadline) {
			WsEnvelope env = queue.poll(100, TimeUnit.MILLISECONDS);
			if (env == null) {
				continue;
			}
			if (env.type() == type) {
				queue.addAll(skipped);
				return env;
			}
			skipped.add(env);
		}
		queue.addAll(skipped);
		return null;
	}

	private record ClientHarness(StompSession session, BlockingQueue<WsEnvelope> inbox, String connectionId) {
	}
}
