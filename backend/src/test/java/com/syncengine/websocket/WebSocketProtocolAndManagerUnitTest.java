package com.syncengine.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.ElementId;
import com.syncengine.crdt.serializer.DocumentSerializer;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.security.UserPrincipal;
import com.syncengine.service.WorkspaceAuthorizationService;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.config.WebSocketProperties;
import com.syncengine.websocket.exception.WebSocketExceptionHandler;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import com.syncengine.websocket.handler.CommunicationMessageHandler;
import com.syncengine.websocket.handler.DocumentCollaborationHandler;
import com.syncengine.websocket.handler.HeartbeatMessageHandler;
import com.syncengine.websocket.handler.RoomMessageHandler;
import com.syncengine.websocket.heartbeat.WebSocketHeartbeatMonitor;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.routing.WebSocketMessageRouter;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.ConnectionStatus;
import com.syncengine.websocket.session.InMemoryConnectionRegistry;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import com.syncengine.websocket.session.WebSocketSessionTerminator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.socket.CloseStatus;
import tools.jackson.databind.ObjectMapper;

class WebSocketProtocolAndManagerUnitTest {

	private WebSocketProperties properties;
	private InMemoryConnectionRegistry connectionRegistry;
	private WorkspaceAuthorizationService authorizationService;
	private WorkspaceFileRepository workspaceFileRepository;
	private RoomManager roomManager;
	private DocumentCollaborationManager collaborationManager;
	private SimpMessagingTemplate messagingTemplate;
	private WebSocketMessageSender messageSender;
	private WebSocketSessionTerminator sessionTerminator;
	private WebSocketHeartbeatMonitor heartbeatMonitor;
	private WebSocketMessageRouter router;
	private DateTimeUtil dateTimeUtil;
	private Instant currentTime;

	@BeforeEach
	@SuppressWarnings("unchecked")
	void setUp() {
		currentTime = Instant.parse("2026-12-02T10:00:00Z");
		Clock mutableClock = new Clock() {
			@Override
			public java.time.ZoneId getZone() {
				return ZoneOffset.UTC;
			}

			@Override
			public Clock withZone(java.time.ZoneId zone) {
				return this;
			}

			@Override
			public Instant instant() {
				return currentTime;
			}
		};
		dateTimeUtil = new DateTimeUtil(mutableClock);

		properties = new WebSocketProperties(2, 5, 1024, 15000, 45000, 10, 50, 100);
		connectionRegistry = new InMemoryConnectionRegistry(properties);
		authorizationService = mock(WorkspaceAuthorizationService.class);
		roomManager = new RoomManager(connectionRegistry, authorizationService, properties);

		messagingTemplate = mock(SimpMessagingTemplate.class);
		ObjectProvider<SimpMessagingTemplate> provider = mock(ObjectProvider.class);
		when(provider.getIfAvailable()).thenReturn(messagingTemplate);

		ObjectMapper mapper = new ObjectMapper();
		workspaceFileRepository = mock(WorkspaceFileRepository.class);
		collaborationManager = new DocumentCollaborationManager(
				roomManager, workspaceFileRepository, new DocumentSerializer(mapper));
		ObjectProvider<DocumentCollaborationManager> collabProvider = mock(ObjectProvider.class);
		when(collabProvider.getIfAvailable()).thenReturn(collaborationManager);

		messageSender = new WebSocketMessageSender(
				provider, connectionRegistry, roomManager, mapper, dateTimeUtil);
		sessionTerminator = mock(WebSocketSessionTerminator.class);
		heartbeatMonitor = new WebSocketHeartbeatMonitor(
				connectionRegistry, roomManager, messageSender, sessionTerminator, properties, dateTimeUtil, collabProvider);

		WebSocketExceptionHandler exceptionHandler = new WebSocketExceptionHandler(
				messageSender, connectionRegistry, dateTimeUtil);
		router = new WebSocketMessageRouter(
				List.of(
						new RoomMessageHandler(roomManager, messageSender, mapper, collabProvider),
						new CommunicationMessageHandler(roomManager, messageSender, properties, mapper),
						new HeartbeatMessageHandler(connectionRegistry, messageSender, properties, dateTimeUtil, mapper),
						new DocumentCollaborationHandler(collaborationManager, messageSender, mapper)),
				connectionRegistry,
				messageSender,
				exceptionHandler,
				properties,
				dateTimeUtil);
	}

	@Test
	void connectionRegistryEnforcesMaxConnectionsPerUserAndCleansUpOnRemove() {
		connectionRegistry.register("c1", "u1", "u1@example.com", "alice", currentTime);
		connectionRegistry.register("c2", "u1", "u1@example.com", "alice", currentTime);

		// Duplicate registration of same connection id returns existing without exceeding limit
		assertThat(connectionRegistry.register("c2", "u1", "u1@example.com", "alice", currentTime)
				.getConnectionId()).isEqualTo("c2");

		// Third distinct connection exceeds maxConnectionsPerUser=2
		assertThatThrownBy(() ->
				connectionRegistry.register("c3", "u1", "u1@example.com", "alice", currentTime))
				.isInstanceOf(WebSocketProtocolException.class)
				.hasMessageContaining("Maximum active WebSocket connections");

		WebSocketConnectionMetadata removed = connectionRegistry.remove("c1").orElseThrow();
		assertThat(removed.getStatus()).isEqualTo(ConnectionStatus.DISCONNECTED);
		assertThat(connectionRegistry.getActiveConnectionCount()).isEqualTo(1);
		assertThat(connectionRegistry.findByUserId("u1")).hasSize(1);
	}

	@Test
	void roomManagerValidatesAuthorizationIdempotencyPartialLeaveAndDisconnectCleanup() {
		String roomA = new ObjectId().toHexString();
		String roomB = new ObjectId().toHexString();
		String deniedRoom = new ObjectId().toHexString();

		when(authorizationService.requireWorkspaceMember(roomA, "u1")).thenReturn(new Workspace());
		when(authorizationService.requireWorkspaceMember(roomB, "u1")).thenReturn(new Workspace());
		when(authorizationService.requireWorkspaceMember(deniedRoom, "u1"))
				.thenThrow(new AccessDeniedException("denied"));

		WebSocketConnectionMetadata conn = connectionRegistry.register(
				"c1", "u1", "u1@example.com", "alice", currentTime);

		assertThatThrownBy(() -> roomManager.joinRoom("c1", "u1", "bad-room-id"))
				.isInstanceOf(WebSocketProtocolException.class);
		assertThatThrownBy(() -> roomManager.joinRoom("c1", "u1", deniedRoom))
				.isInstanceOf(WebSocketProtocolException.class);

		roomManager.joinRoom("c1", "u1", roomA);
		// Duplicate join is idempotent
		roomManager.joinRoom("c1", "u1", roomA);
		roomManager.joinRoom("c1", "u1", roomB);

		assertThat(roomManager.getRoomConnectionIds(roomA)).containsExactly("c1");
		assertThat(roomManager.getRoomConnectionIds(roomB)).containsExactly("c1");

		// Leaving roomA keeps roomB intact
		roomManager.leaveRoom("c1", roomA);
		assertThat(roomManager.isConnectionInRoom("c1", roomA)).isFalse();
		assertThat(roomManager.isConnectionInRoom("c1", roomB)).isTrue();
		assertThat(roomManager.getActiveRoomCount()).isEqualTo(1);

		// Disconnecting cleans remaining rooms
		roomManager.removeConnectionFromAllRooms(conn);
		assertThat(roomManager.getActiveRoomCount()).isZero();
	}

	@Test
	void routerValidatesProtocolDeduplicatesMessagesAndValidatesSyncPlaceholders() {
		String roomA = new ObjectId().toHexString();
		when(authorizationService.requireWorkspaceMember(roomA, "u1")).thenReturn(new Workspace());
		UsernamePasswordAuthenticationToken auth = authPrincipal("u1", "u1@example.com", "alice");

		List<WsEnvelope> delivered = captureSentEnvelopes("c1");

		// Unsupported protocol version -> CONNECTION_ERROR
		WsEnvelope badVersion = new WsEnvelope(99, "m1", WsMessageType.PING, null, null, currentTime, Map.of());
		router.route("c1", auth, badVersion);
		assertThat(delivered.get(0).type()).isEqualTo(WsMessageType.CONNECTION_ERROR);

		// Join roomA
		delivered.clear();
		router.route("c1", auth, WsEnvelope.of(
				"m2", WsMessageType.JOIN_ROOM, roomA, null, currentTime, Map.of("roomId", roomA)));
		assertThat(delivered.get(0).type()).isEqualTo(WsMessageType.ROOM_JOINED);

		// Send message + replay exact duplicate messageId
		delivered.clear();
		WsEnvelope chat = WsEnvelope.of(
				"m3", WsMessageType.CLIENT_MESSAGE, roomA, null, currentTime, Map.of("content", "hi"));
		router.route("c1", auth, chat);
		router.route("c1", auth, chat);

		// First call: ROOM_BROADCAST + MESSAGE_ACK(ACCEPTED_FOR_ROUTING); second: only MESSAGE_ACK(DUPLICATE_IGNORED)
		assertThat(delivered).extracting(WsEnvelope::type)
				.containsExactly(WsMessageType.ROOM_BROADCAST, WsMessageType.MESSAGE_ACK, WsMessageType.MESSAGE_ACK);
		assertThat(delivered.get(2).payload().get("status")).isEqualTo("DUPLICATE_IGNORED");

		// Phase 10 real CRDT sync & operation envelopes work through DocumentCollaborationManager
		String fileId = new ObjectId().toHexString();
		WorkspaceFile sampleFile = new WorkspaceFile(
				roomA, "Main.java", "/Main.java", null, WorkspaceFileType.FILE,
				"java", "", 0L, "u1", "u1", currentTime, currentTime);
		sampleFile.setId(fileId);
		when(workspaceFileRepository.findByIdAndWorkspaceId(fileId, roomA))
				.thenReturn(java.util.Optional.of(sampleFile));

		delivered.clear();
		router.route("c1", auth, WsEnvelope.of(
				"m4",
				WsMessageType.DOCUMENT_SYNC_REQUEST,
				roomA,
				null,
				currentTime,
				Map.of("documentId", fileId, "replicaId", "c1", "versionVector", Map.of())));
		CrdtOperation insertOp = CrdtOperation.insert(
				"c1:1", fileId, new ElementId(1, "c1"), null, "x");
		router.route("c1", auth, WsEnvelope.of(
				"m5",
				WsMessageType.DOCUMENT_OPERATION,
				roomA,
				null,
				currentTime,
				Map.of("documentId", fileId, "operationId", "c1:1", "operationType", "INSERT", "operation", insertOp)));
		assertThat(delivered).extracting(WsEnvelope::type)
				.containsExactly(WsMessageType.DOCUMENT_SYNC_RESPONSE, WsMessageType.DOCUMENT_OPERATION_ACK);
		assertThat(collaborationManager.getAuthoritativeVisibleText(roomA, fileId)).contains("x");
	}

	@Test
	void heartbeatMonitorSendsPingsAndEvictsTimedOutConnections() {
		String roomA = new ObjectId().toHexString();
		when(authorizationService.requireWorkspaceMember(roomA, "u1")).thenReturn(new Workspace());
		when(authorizationService.requireWorkspaceMember(roomA, "u2")).thenReturn(new Workspace());

		connectionRegistry.register("c-stale", "u1", "u1@example.com", "alice", currentTime);
		connectionRegistry.register("c-fresh", "u2", "u2@example.com", "bob", currentTime);
		roomManager.joinRoom("c-stale", "u1", roomA);
		roomManager.joinRoom("c-fresh", "u2", roomA);

		// Advance clock 30s and touch c-fresh only
		currentTime = currentTime.plusSeconds(30);
		connectionRegistry.touchHeartbeat("c-fresh", currentTime);

		// Advance another 20s -> c-stale is 50s idle (> 45s timeout), c-fresh is 20s idle
		currentTime = currentTime.plusSeconds(20);
		heartbeatMonitor.sweepConnections();

		assertThat(connectionRegistry.findByConnectionId("c-stale")).isEmpty();
		assertThat(connectionRegistry.findByConnectionId("c-fresh")).isPresent();
		assertThat(roomManager.getRoomConnectionIds(roomA)).containsExactly("c-fresh");
		verify(sessionTerminator, times(1)).closeConnection("c-stale", CloseStatus.SESSION_NOT_RELIABLE);
		verify(sessionTerminator, never()).closeConnection(eq("c-fresh"), any());
	}

	private UsernamePasswordAuthenticationToken authPrincipal(String id, String email, String username) {
		User user = new User(username, email, "hash", currentTime, currentTime, true);
		user.setId(id);
		UserPrincipal principal = new UserPrincipal(user);
		return new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
	}

	private List<WsEnvelope> captureSentEnvelopes(String targetConnectionId) {
		List<WsEnvelope> captured = new ArrayList<>();
		org.mockito.Mockito.doAnswer(invocation -> {
			Object payload = invocation.getArgument(2);
			if (payload instanceof WsEnvelope env) {
				captured.add(env);
			}
			return null;
		}).when(messagingTemplate).convertAndSendToUser(
				eq(targetConnectionId), eq("/queue/ws"), any(), any(MessageHeaders.class));
		return captured;
	}
}
