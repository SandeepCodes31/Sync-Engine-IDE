package com.syncengine.presence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.syncengine.crdt.model.ElementId;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.presence.dto.PresencePayloads.CursorUpdateRequest;
import com.syncengine.presence.dto.PresencePayloads.SelectionUpdateRequest;
import com.syncengine.presence.handler.PresenceAndCursorHandler;
import com.syncengine.presence.manager.PresenceColorAssigner;
import com.syncengine.presence.manager.PresenceManager;
import com.syncengine.presence.manager.PresenceManager.DocumentViewChangeResult;
import com.syncengine.presence.manager.PresenceManager.JoinPresenceResult;
import com.syncengine.presence.manager.PresenceManager.LeavePresenceResult;
import com.syncengine.presence.model.AnchorBias;
import com.syncengine.presence.model.CrdtAnchor;
import com.syncengine.presence.model.PresenceConnectionRecord;
import com.syncengine.presence.model.PresenceStatus;
import com.syncengine.presence.model.RemoteCursorState;
import com.syncengine.presence.model.RemoteSelectionState;
import com.syncengine.presence.router.PresenceEventRouter;
import com.syncengine.presence.service.CursorService;
import com.syncengine.presence.service.SelectionService;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.service.WorkspaceAuthorizationService;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.config.WebSocketProperties;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.session.InMemoryConnectionRegistry;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class PresenceManagerAndCursorUnitTest {

	private RoomManager roomManager;
	private InMemoryConnectionRegistry registry;
	private PresenceManager presenceManager;
	private CursorService cursorService;
	private SelectionService selectionService;
	private DateTimeUtil dateTimeUtil;

	private String wsId;
	private String fileAId;
	private String fileBId;
	private String folderId;
	private WebSocketConnectionMetadata connA1;
	private WebSocketConnectionMetadata connA2;
	private WebSocketConnectionMetadata connB;

	@BeforeEach
	void setUp() {
		WebSocketProperties props = new WebSocketProperties(10, 20, 65536, 15000, 45000, 10, 600, 500);
		registry = new InMemoryConnectionRegistry(props);
		WorkspaceAuthorizationService authService = mock(WorkspaceAuthorizationService.class);
		roomManager = new RoomManager(registry, authService, props);
		WorkspaceFileRepository fileRepository = mock(WorkspaceFileRepository.class);
		dateTimeUtil = new DateTimeUtil(java.time.Clock.systemUTC());

		presenceManager = new PresenceManager(roomManager, fileRepository, dateTimeUtil);
		cursorService = new CursorService(dateTimeUtil);
		selectionService = new SelectionService(dateTimeUtil);

		wsId = new ObjectId().toHexString();
		fileAId = new ObjectId().toHexString();
		fileBId = new ObjectId().toHexString();
		folderId = new ObjectId().toHexString();

		Instant now = Instant.now();
		when(authService.requireWorkspaceMember(wsId, "u1")).thenReturn(new Workspace());
		when(authService.requireWorkspaceMember(wsId, "u2")).thenReturn(new Workspace());

		WorkspaceFile fileA = new WorkspaceFile(
				wsId, "main.ts", "/main.ts", null, WorkspaceFileType.FILE, "typescript",
				"const a = 1;", 1L, "u1", "u1", now, now);
		fileA.setId(fileAId);
		WorkspaceFile fileB = new WorkspaceFile(
				wsId, "util.ts", "/util.ts", null, WorkspaceFileType.FILE, "typescript",
				"export {}", 1L, "u1", "u1", now, now);
		fileB.setId(fileBId);
		WorkspaceFile folder = new WorkspaceFile(
				wsId, "src", "/src", null, WorkspaceFileType.FOLDER, null,
				null, 0L, "u1", "u1", now, now);
		folder.setId(folderId);

		when(fileRepository.findByIdAndWorkspaceId(fileAId, wsId)).thenReturn(Optional.of(fileA));
		when(fileRepository.findByIdAndWorkspaceId(fileBId, wsId)).thenReturn(Optional.of(fileB));
		when(fileRepository.findByIdAndWorkspaceId(folderId, wsId)).thenReturn(Optional.of(folder));

		connA1 = registry.register("conn-a1", "u1", "alice@example.com", "alice", now);
		connA2 = registry.register("conn-a2", "u1", "alice@example.com", "alice", now);
		connB = registry.register("conn-b", "u2", "bob@example.com", "bob", now);
		roomManager.joinRoom("conn-a1", "u1", wsId);
		roomManager.joinRoom("conn-a2", "u1", wsId);
		roomManager.joinRoom("conn-b", "u2", wsId);
	}

	@Test
	void assignsDeterministicAccessibleColors() {
		String colorA = PresenceColorAssigner.colorForUserId("user-alpha-1");
		String colorARepeat = PresenceColorAssigner.colorForUserId("user-alpha-1");
		assertThat(colorA).isEqualTo(colorARepeat).matches("^#[0-9A-F]{6}$");
	}

	@Test
	void aggregatesMultiTabPresenceAndMaintainsDocumentViewerScoping() {
		// Unjoined connection rejected
		WebSocketConnectionMetadata unjoined = registry.register(
				"conn-out", "u3", "out@example.com", "outsider", Instant.now());
		assertThatThrownBy(() -> presenceManager.joinRoomPresence(unjoined, wsId, fileAId))
				.isInstanceOf(WebSocketProtocolException.class)
				.hasMessageContaining("Join the workspace room");

		// Folder cannot open as document view
		assertThatThrownBy(() -> presenceManager.joinRoomPresence(connA1, wsId, folderId))
				.isInstanceOf(WebSocketProtocolException.class);

		JoinPresenceResult join1 = presenceManager.joinRoomPresence(connA1, wsId, fileAId);
		assertThat(join1.userNewlyEnteredRoom()).isTrue();
		assertThat(join1.collaborators()).hasSize(1);
		assertThat(join1.collaborators().get(0).connectionCount()).isEqualTo(1);

		// Second tab for same user aggregates without duplicating collaborator entry
		JoinPresenceResult join2 = presenceManager.joinRoomPresence(connA2, wsId, fileBId);
		assertThat(join2.userNewlyEnteredRoom()).isFalse();
		assertThat(join2.collaborators()).hasSize(1);
		assertThat(join2.collaborators().get(0).connectionCount()).isEqualTo(2);
		assertThat(join2.collaborators().get(0).activeDocumentIds()).containsExactlyInAnyOrder(fileAId, fileBId);

		// Closing one tab keeps user online in room
		LeavePresenceResult partialLeave = presenceManager.leaveRoomPresence("conn-a2").orElseThrow();
		assertThat(partialLeave.userFullyOfflineInRoom()).isFalse();
		assertThat(partialLeave.remainingCollaborators()).hasSize(1);
		assertThat(partialLeave.remainingCollaborators().get(0).connectionCount()).isEqualTo(1);

		// Closing final tab removes user from room
		LeavePresenceResult finalLeave = presenceManager.leaveRoomPresence("conn-a1").orElseThrow();
		assertThat(finalLeave.userFullyOfflineInRoom()).isTrue();
		assertThat(finalLeave.remainingCollaborators()).isEmpty();
	}

	@Test
	void switchesDocumentsTracksActivityAndEnforcesViewerAuthorization() {
		presenceManager.joinRoomPresence(connA1, wsId, fileAId);
		presenceManager.joinRoomPresence(connB, wsId, fileBId);

		assertThatThrownBy(() -> presenceManager.requireDocumentViewer("conn-a1", wsId, fileBId))
				.isInstanceOf(WebSocketProtocolException.class)
				.hasMessageContaining("Open document view");

		DocumentViewChangeResult switched = presenceManager.startDocumentView("conn-b", wsId, fileAId);
		assertThat(switched.previousDocumentId()).isEqualTo(fileBId);
		assertThat(switched.previousDocumentViewers()).isEmpty();
		assertThat(switched.currentDocumentViewers()).hasSize(2);

		var idleUpdate = presenceManager.updateActivity("conn-a1", PresenceStatus.IDLE, fileAId).orElseThrow();
		assertThat(idleUpdate.updatedUser().status()).isEqualTo(PresenceStatus.IDLE);

		presenceManager.stopDocumentView("conn-b", wsId, fileAId).orElseThrow();
		assertThatThrownBy(() -> presenceManager.requireDocumentViewer("conn-b", wsId, fileAId))
				.isInstanceOf(WebSocketProtocolException.class);
	}

	@Test
	void storesValidatesRateLimitsAndCleansUpCursorsAndSelections() {
		presenceManager.joinRoomPresence(connA1, wsId, fileAId);
		PresenceConnectionRecord viewer = presenceManager.requireDocumentViewer("conn-a1", wsId, fileAId);

		CrdtAnchor anchor = new CrdtAnchor(new ElementId(1, "alice"), new ElementId(2, "alice"), AnchorBias.AFTER_LEFT);
		CrdtAnchor head = new CrdtAnchor(new ElementId(5, "alice"), null, AnchorBias.AFTER_LEFT);

		RemoteCursorState cursor = cursorService.updateCursor(
				viewer, wsId, new CursorUpdateRequest(fileAId, anchor, 2, 4)).orElseThrow();
		assertThat(cursor.lineNumber()).isEqualTo(2);
		assertThat(cursorService.getActiveCursors(wsId, fileAId, "conn-other")).hasSize(1);

		assertThatThrownBy(() -> cursorService.updateCursor(
				viewer, wsId, new CursorUpdateRequest(fileAId, anchor, 0, 1)))
				.isInstanceOf(WebSocketProtocolException.class)
				.hasMessageContaining("lineNumber");

		RemoteSelectionState selection = selectionService.updateSelection(
				viewer, wsId, new SelectionUpdateRequest(fileAId, anchor, head, false)).orElseThrow();
		assertThat(selection.empty()).isFalse();
		assertThat(selectionService.getActiveSelections(wsId, fileAId, "conn-other")).hasSize(1);

		// Empty selection removes active selection state cleanly
		selectionService.updateSelection(
				viewer, wsId, new SelectionUpdateRequest(fileAId, anchor, anchor, true)).orElseThrow();
		assertThat(selectionService.getActiveSelections(wsId, fileAId, "conn-other")).isEmpty();

		// Rate limit protects server above 60/s burst on same connection
		Optional<RemoteCursorState> throttled = Optional.empty();
		for (int i = 0; i < 80; i++) {
			throttled = cursorService.updateCursor(viewer, wsId, new CursorUpdateRequest(fileAId, anchor, 1, 2));
		}
		assertThat(throttled).isEmpty();

		assertThat(cursorService.removeCursor(wsId, fileAId, "conn-a1")).isPresent();
		assertThat(cursorService.getActiveCursors(wsId, fileAId, "conn-other")).isEmpty();
	}

	@Test
	void handlerExposesAllPhase11MessageTypesAndRejectsMissingRoomId() {
		PresenceAndCursorHandler handler = new PresenceAndCursorHandler(
				mock(PresenceEventRouter.class), new ObjectMapper());
		assertThat(handler.supportedTypes()).containsExactlyInAnyOrder(
				WsMessageType.PRESENCE_JOIN,
				WsMessageType.PRESENCE_LEAVE,
				WsMessageType.PRESENCE_ACTIVITY,
				WsMessageType.DOCUMENT_VIEW_STARTED,
				WsMessageType.DOCUMENT_VIEW_STOPPED,
				WsMessageType.CURSOR_UPDATE,
				WsMessageType.SELECTION_UPDATE);

		WsEnvelope missingRoom = WsEnvelope.of(
				"m-1", WsMessageType.CURSOR_UPDATE, null, null, Instant.now(), Map.of("documentId", fileAId));
		assertThatThrownBy(() -> handler.handle(connA1, missingRoom))
				.isInstanceOf(WebSocketProtocolException.class)
				.hasMessageContaining("roomId");
	}

	@Test
	void reconcileChangedRoomsPushesSnapshotWhenRemoteRedisPeerExpires() {
		com.syncengine.redis.presence.DistributedPresenceStore store =
				mock(com.syncengine.redis.presence.DistributedPresenceStore.class);
		when(store.isActive()).thenReturn(true);
		when(store.findLiveRoomRecords(wsId))
				.thenReturn(
						java.util.List.of(new com.syncengine.redis.presence.DistributedPresenceRecord(
								"remote-conn-b", "inst-2", "u2", "Bob", wsId, fileAId,
								"#F472B6", PresenceStatus.ACTIVE, Instant.now())),
						java.util.List.of(new com.syncengine.redis.presence.DistributedPresenceRecord(
								"remote-conn-b", "inst-2", "u2", "Bob", wsId, fileAId,
								"#F472B6", PresenceStatus.ACTIVE, Instant.now())),
						java.util.List.of());
		when(store.findLiveDocumentRecords(wsId, fileAId))
				.thenReturn(
						java.util.List.of(new com.syncengine.redis.presence.DistributedPresenceRecord(
								"remote-conn-b", "inst-2", "u2", "Bob", wsId, fileAId,
								"#F472B6", PresenceStatus.ACTIVE, Instant.now())),
						java.util.List.of());

		@SuppressWarnings("unchecked")
		org.springframework.beans.factory.ObjectProvider<com.syncengine.redis.presence.DistributedPresenceStore> storeProvider =
				mock(org.springframework.beans.factory.ObjectProvider.class);
		when(storeProvider.getIfAvailable()).thenReturn(store);
		presenceManager.setDistributedStoreProvider(storeProvider);

		com.syncengine.websocket.service.WebSocketMessageSender sender =
				mock(com.syncengine.websocket.service.WebSocketMessageSender.class);
		when(sender.createEnvelope(
				org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.any(),
				org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> WsEnvelope.of(
						"srv-" + System.nanoTime(),
						inv.getArgument(0),
						inv.getArgument(1),
						inv.getArgument(2),
						Instant.now(),
						new ObjectMapper().convertValue(inv.getArgument(3), Map.class)));

		PresenceEventRouter router = new PresenceEventRouter(
				presenceManager, cursorService, selectionService, sender, new DateTimeUtil(java.time.Clock.systemUTC()));
		router.setDistributedPresenceStoreProvider(storeProvider);

		roomManager.joinRoom("conn-a1", "u1", wsId);
		router.handleJoin(connA1, wsId, "j1", fileAId);

		// Simulate Redis TTL expiry of remote-conn-b -> reconcileChangedRooms pushes updated snapshot + viewers
		router.reconcileChangedRooms();

		org.mockito.Mockito.verify(sender, org.mockito.Mockito.times(1))
				.sendToConnectionId(org.mockito.ArgumentMatchers.eq("conn-a1"), org.mockito.ArgumentMatchers.argThat(
						env -> env.type() == WsMessageType.PRESENCE_SNAPSHOT
								&& ((java.util.List<?>) env.payload().get("collaborators")).size() == 1));
		org.mockito.Mockito.verify(sender, org.mockito.Mockito.times(1))
				.sendToConnectionId(org.mockito.ArgumentMatchers.eq("conn-a1"), org.mockito.ArgumentMatchers.argThat(
						env -> env.type() == WsMessageType.DOCUMENT_VIEWERS_UPDATED
								&& ((java.util.List<?>) env.payload().get("viewers")).size() == 1));
	}
}
