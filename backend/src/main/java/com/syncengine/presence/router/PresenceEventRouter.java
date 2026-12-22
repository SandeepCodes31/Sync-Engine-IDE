package com.syncengine.presence.router;

import com.syncengine.activity.service.WorkspaceActivityService;
import com.syncengine.presence.dto.PresencePayloads.CollaboratorPresenceView;
import com.syncengine.presence.dto.PresencePayloads.CursorBroadcastEvent;
import com.syncengine.presence.dto.PresencePayloads.CursorUpdateRequest;
import com.syncengine.presence.dto.PresencePayloads.DocumentViewRequest;
import com.syncengine.presence.dto.PresencePayloads.DocumentViewersUpdatedEvent;
import com.syncengine.presence.dto.PresencePayloads.PresenceActivityRequest;
import com.syncengine.presence.dto.PresencePayloads.PresenceSnapshotEvent;
import com.syncengine.presence.dto.PresencePayloads.SelectionBroadcastEvent;
import com.syncengine.presence.dto.PresencePayloads.SelectionUpdateRequest;
import com.syncengine.presence.dto.PresencePayloads.UserLeftEvent;
import com.syncengine.presence.dto.PresencePayloads.UserPresenceChangedEvent;
import com.syncengine.presence.manager.PresenceManager;
import com.syncengine.presence.manager.PresenceManager.ActivityUpdateResult;
import com.syncengine.presence.manager.PresenceManager.DocumentViewChangeResult;
import com.syncengine.presence.manager.PresenceManager.DocumentViewStopResult;
import com.syncengine.presence.manager.PresenceManager.JoinPresenceResult;
import com.syncengine.presence.manager.PresenceManager.LeavePresenceResult;
import com.syncengine.presence.model.PresenceConnectionRecord;
import com.syncengine.presence.model.RemoteCursorState;
import com.syncengine.presence.model.RemoteSelectionState;
import com.syncengine.presence.service.CursorService;
import com.syncengine.presence.service.SelectionService;
import com.syncengine.redis.event.DistributedEventEnvelope;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.presence.DistributedPresenceStore;
import com.syncengine.redis.publisher.RedisEventPublisher;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Orchestrates authorized routing of presence snapshots, user join/leave notifications,
 * document viewer lists, scoped cursor/selection broadcasts, and cross-instance Redis sync.
 */
@Service
public class PresenceEventRouter {

	private final PresenceManager presenceManager;
	private final CursorService cursorService;
	private final SelectionService selectionService;
	private final WebSocketMessageSender messageSender;
	private final DateTimeUtil dateTimeUtil;
	private ObjectProvider<RedisEventPublisher> redisEventPublisherProvider;
	private ObjectProvider<DistributedPresenceStore> distributedPresenceStoreProvider;
	private ObjectProvider<ObjectMapper> objectMapperProvider;
	private ObjectProvider<WorkspaceActivityService> activityServiceProvider;
	private final Map<String, List<String>> lastReconciledRoomSignatures = new ConcurrentHashMap<>();

	public PresenceEventRouter(
			PresenceManager presenceManager,
			CursorService cursorService,
			SelectionService selectionService,
			WebSocketMessageSender messageSender,
			DateTimeUtil dateTimeUtil) {
		this.presenceManager = presenceManager;
		this.cursorService = cursorService;
		this.selectionService = selectionService;
		this.messageSender = messageSender;
		this.dateTimeUtil = dateTimeUtil;
	}

	@Autowired(required = false)
	public void setRedisEventPublisherProvider(ObjectProvider<RedisEventPublisher> provider) {
		this.redisEventPublisherProvider = provider;
	}

	@Autowired(required = false)
	public void setDistributedPresenceStoreProvider(ObjectProvider<DistributedPresenceStore> provider) {
		this.distributedPresenceStoreProvider = provider;
	}

	@Autowired(required = false)
	public void setObjectMapperProvider(ObjectProvider<ObjectMapper> provider) {
		this.objectMapperProvider = provider;
	}

	@Autowired(required = false)
	public void setActivityServiceProvider(ObjectProvider<WorkspaceActivityService> provider) {
		this.activityServiceProvider = provider;
	}

	public void handleJoin(
			WebSocketConnectionMetadata connection,
			String roomId,
			String correlationMessageId,
			String optionalActiveDocId) {
		JoinPresenceResult result = presenceManager.joinRoomPresence(connection, roomId, optionalActiveDocId);
		lastReconciledRoomSignatures.put(roomId, computeCollaboratorSignature(result.collaborators()));

		// Send authoritative snapshot strictly to joining connection
		WsEnvelope snapshotEnv = messageSender.createEnvelope(
				WsMessageType.PRESENCE_SNAPSHOT,
				roomId,
				correlationMessageId,
				new PresenceSnapshotEvent(roomId, result.collaborators()));
		messageSender.sendToConnection(connection, snapshotEnv);

		if (result.selfView() == null) {
			if (optionalActiveDocId != null && !optionalActiveDocId.isBlank()) {
				sendExistingDocumentCursorsAndSelections(connection, roomId, optionalActiveDocId);
			}
			return;
		}

		// Broadcast updated room presence / USER_JOINED to other members in the room
		WsEnvelope joinedEnv = messageSender.createEnvelope(
				result.userNewlyEnteredRoom() ? WsMessageType.USER_JOINED : WsMessageType.USER_STATUS_CHANGED,
				roomId,
				correlationMessageId,
				new UserPresenceChangedEvent(roomId, result.selfView(), result.collaborators()));
		sendToConnections(result.roomConnectionIds(), connection.getConnectionId(), joinedEnv);

		if (optionalActiveDocId != null && !optionalActiveDocId.isBlank()) {
			emitDocumentViewersUpdated(
					roomId,
					optionalActiveDocId,
					presenceManager.getDocumentViewers(roomId, optionalActiveDocId),
					result.roomConnectionIds(),
					correlationMessageId);
			sendExistingDocumentCursorsAndSelections(connection, roomId, optionalActiveDocId);
		}

		publishDistributedEvent(
				DistributedEventType.PRESENCE_JOIN,
				roomId,
				optionalActiveDocId,
				connection.getUserId(),
				connection.getConnectionId(),
				Map.of(
						"collaborator", result.selfView(),
						"userNewlyEnteredRoom", result.userNewlyEnteredRoom(),
						"activeDocumentId", optionalActiveDocId != null ? optionalActiveDocId : ""));

		if (result.userNewlyEnteredRoom() && activityServiceProvider != null) {
			activityServiceProvider.ifAvailable(act -> act.recordCollaboratorJoined(
					roomId,
					connection.getUserId(),
					connection.getUsername(),
					optionalActiveDocId));
		}
	}

	public void handleLeaveOrDisconnect(String connectionId, String correlationMessageId) {
		presenceManager.leaveRoomPresence(connectionId).ifPresent(leaveResult -> {
			String roomId = leaveResult.removedRecord().getWorkspaceId();
			String docId = leaveResult.previousDocumentId();
			if (docId != null) {
				clearAndBroadcastCursorSelectionRemoval(
						roomId, docId, leaveResult.removedRecord(), correlationMessageId);
				emitDocumentViewersUpdated(
						roomId,
						docId,
						leaveResult.remainingDocumentViewers(),
						leaveResult.remainingRoomConnectionIds(),
						correlationMessageId);
			}
			emitUserLeftOrStatusUpdated(leaveResult, correlationMessageId);
			if (leaveResult.remainingRoomConnectionIds().isEmpty()) {
				lastReconciledRoomSignatures.remove(roomId);
			} else {
				lastReconciledRoomSignatures.put(
						roomId, computeCollaboratorSignature(leaveResult.remainingCollaborators()));
			}

			publishDistributedEvent(
					DistributedEventType.PRESENCE_LEAVE,
					roomId,
					docId,
					leaveResult.removedRecord().getUserId(),
					leaveResult.removedRecord().getConnectionId(),
					Map.of(
							"userId", leaveResult.removedRecord().getUserId(),
							"displayName", leaveResult.removedRecord().getDisplayName(),
							"connectionId", leaveResult.removedRecord().getConnectionId(),
							"userFullyOfflineInRoom", leaveResult.userFullyOfflineInRoom(),
							"previousDocumentId", docId != null ? docId : ""));

			if (leaveResult.userFullyOfflineInRoom() && activityServiceProvider != null) {
				activityServiceProvider.ifAvailable(act -> act.recordCollaboratorLeft(
						roomId,
						leaveResult.removedRecord().getUserId(),
						leaveResult.removedRecord().getDisplayName(),
						docId));
			}
		});
	}

	public void handleActivityUpdate(
			WebSocketConnectionMetadata connection,
			String correlationMessageId,
			PresenceActivityRequest request) {
		presenceManager.updateActivity(
				connection.getConnectionId(),
				request.status(),
				request.activeDocumentId()).ifPresent(res -> {
					if (res.updatedUser() == null) {
						return;
					}
					WsEnvelope statusEnv = messageSender.createEnvelope(
							WsMessageType.USER_STATUS_CHANGED,
							res.roomId(),
							correlationMessageId,
							new UserPresenceChangedEvent(res.roomId(), res.updatedUser(), res.collaborators()));
					sendToConnections(res.roomConnectionIds(), null, statusEnv);

					publishDistributedEvent(
							DistributedEventType.PRESENCE_ACTIVITY,
							res.roomId(),
							request.activeDocumentId(),
							connection.getUserId(),
							connection.getConnectionId(),
							Map.of(
									"collaborator", res.updatedUser(),
									"status", request.status().name()));
				});
	}

	public void handleDocumentViewStarted(
			WebSocketConnectionMetadata connection,
			String roomId,
			String correlationMessageId,
			DocumentViewRequest request) {
		DocumentViewChangeResult res = presenceManager.startDocumentView(
				connection.getConnectionId(),
				roomId,
				request.documentId());

		if (res.previousDocumentId() != null && !res.previousDocumentId().equals(res.documentId())) {
			clearAndBroadcastCursorSelectionRemoval(
					roomId,
					res.previousDocumentId(),
					connection.getConnectionId(),
					connection.getUserId(),
					connection.getUsername(),
					correlationMessageId);
			emitDocumentViewersUpdated(
					roomId,
					res.previousDocumentId(),
					res.previousDocumentViewers(),
					res.roomConnectionIds(),
					correlationMessageId);
		}

		emitDocumentViewersUpdated(
				roomId,
				res.documentId(),
				res.currentDocumentViewers(),
				res.roomConnectionIds(),
				correlationMessageId);

		CollaboratorPresenceView selfView = res.roomCollaborators().stream()
				.filter(c -> c.userId().equals(connection.getUserId()))
				.findFirst()
				.orElse(null);
		if (selfView != null) {
			WsEnvelope statusEnv = messageSender.createEnvelope(
					WsMessageType.USER_STATUS_CHANGED,
					roomId,
					correlationMessageId,
					new UserPresenceChangedEvent(roomId, selfView, res.roomCollaborators()));
			sendToConnections(res.roomConnectionIds(), null, statusEnv);
		}

		sendExistingDocumentCursorsAndSelections(connection, roomId, res.documentId());

		publishDistributedEvent(
				DistributedEventType.DOCUMENT_VIEW_CHANGED,
				roomId,
				res.documentId(),
				connection.getUserId(),
				connection.getConnectionId(),
				Map.of(
						"documentId", res.documentId(),
						"previousDocumentId", res.previousDocumentId() != null ? res.previousDocumentId() : "",
						"displayName", connection.getUsername()));
	}

	public void handleDocumentViewStopped(
			WebSocketConnectionMetadata connection,
			String roomId,
			String correlationMessageId,
			DocumentViewRequest request) {
		presenceManager.stopDocumentView(connection.getConnectionId(), roomId, request.documentId())
				.ifPresent(res -> {
					clearAndBroadcastCursorSelectionRemoval(
							roomId,
							res.documentId(),
							connection.getConnectionId(),
							connection.getUserId(),
							connection.getUsername(),
							correlationMessageId);
					emitDocumentViewersUpdated(
							roomId,
							res.documentId(),
							res.remainingViewers(),
							res.roomConnectionIds(),
							correlationMessageId);

					publishDistributedEvent(
							DistributedEventType.DOCUMENT_VIEW_CHANGED,
							roomId,
							res.documentId(),
							connection.getUserId(),
							connection.getConnectionId(),
							Map.of(
									"documentId", "",
									"previousDocumentId", res.documentId(),
									"displayName", connection.getUsername()));
				});
	}

	public void handleCursorUpdate(
			WebSocketConnectionMetadata connection,
			String roomId,
			String correlationMessageId,
			CursorUpdateRequest request) {
		PresenceConnectionRecord viewer = presenceManager.requireDocumentViewer(
				connection.getConnectionId(), roomId, request.documentId());

		cursorService.updateCursor(viewer, roomId, request).ifPresent(state -> {
			DistributedPresenceStore store = distributedStore();
			if (store != null && store.isActive()) {
				store.saveCursor(state);
			}
			WsEnvelope env = messageSender.createEnvelope(
					WsMessageType.CURSOR_BROADCAST,
					roomId,
					correlationMessageId,
					toCursorBroadcast(state, true));
			Set<String> peerViewers = presenceManager.getDocumentViewerConnectionIds(
					roomId, request.documentId(), connection.getConnectionId());
			sendToConnections(peerViewers, null, env);

			publishDistributedEvent(
					DistributedEventType.CURSOR_UPDATE,
					roomId,
					request.documentId(),
					connection.getUserId(),
					connection.getConnectionId(),
					Map.of("cursorState", state));
		});
	}

	public void handleSelectionUpdate(
			WebSocketConnectionMetadata connection,
			String roomId,
			String correlationMessageId,
			SelectionUpdateRequest request) {
		PresenceConnectionRecord viewer = presenceManager.requireDocumentViewer(
				connection.getConnectionId(), roomId, request.documentId());

		selectionService.updateSelection(viewer, roomId, request).ifPresent(state -> {
			DistributedPresenceStore store = distributedStore();
			if (store != null && store.isActive()) {
				store.saveSelection(state);
			}
			WsEnvelope env = messageSender.createEnvelope(
					WsMessageType.SELECTION_BROADCAST,
					roomId,
					correlationMessageId,
					toSelectionBroadcast(state, !state.empty()));
			Set<String> peerViewers = presenceManager.getDocumentViewerConnectionIds(
					roomId, request.documentId(), connection.getConnectionId());
			sendToConnections(peerViewers, null, env);

			publishDistributedEvent(
					DistributedEventType.SELECTION_UPDATE,
					roomId,
					request.documentId(),
					connection.getUserId(),
					connection.getConnectionId(),
					Map.of("selectionState", state));
		});
	}

	public void handleDistributedPresenceEvent(DistributedEventEnvelope envelope) {
		if (envelope == null) {
			return;
		}
		if (envelope.eventType() == DistributedEventType.INSTANCE_HEARTBEAT_SYNC) {
			reconcileAllLocalRooms();
			return;
		}
		String roomId = envelope.roomId();
		if (roomId == null) {
			return;
		}
		Set<String> localRoomConns = presenceManager.getRoomConnectionIds(roomId);
		if (localRoomConns.isEmpty()) {
			return;
		}
		List<CollaboratorPresenceView> collaborators = presenceManager.getRoomCollaborators(roomId);
		lastReconciledRoomSignatures.put(roomId, computeCollaboratorSignature(collaborators));

		switch (envelope.eventType()) {
			case PRESENCE_JOIN -> {
				boolean newlyEntered = Boolean.TRUE.equals(envelope.payload().get("userNewlyEnteredRoom"));
				String activeDocId = asNonBlankString(envelope.payload().get("activeDocumentId"));
				CollaboratorPresenceView selfView = findCollaborator(collaborators, envelope.userId());
				if (selfView == null && objectMapperAvailable() != null && envelope.payload().get("collaborator") != null) {
					selfView = objectMapperAvailable().convertValue(
							envelope.payload().get("collaborator"), CollaboratorPresenceView.class);
				}
				if (selfView != null) {
					WsEnvelope joinedEnv = messageSender.createEnvelope(
							newlyEntered ? WsMessageType.USER_JOINED : WsMessageType.USER_STATUS_CHANGED,
							roomId,
							envelope.eventId(),
							new UserPresenceChangedEvent(roomId, selfView, collaborators));
					sendToConnections(localRoomConns, envelope.connectionId(), joinedEnv);
				}
				if (activeDocId != null) {
					emitDocumentViewersUpdated(
							roomId,
							activeDocId,
							presenceManager.getDocumentViewers(roomId, activeDocId),
							localRoomConns,
							envelope.eventId());
				}
			}
			case PRESENCE_LEAVE -> {
				String prevDocId = asNonBlankString(envelope.payload().get("previousDocumentId"));
				String leftUserId = envelope.userId();
				String leftConnId = envelope.connectionId();
				String displayName = asNonBlankString(envelope.payload().get("displayName"));
				if (prevDocId != null && leftConnId != null) {
					clearAndBroadcastCursorSelectionRemoval(
							roomId,
							prevDocId,
							leftConnId,
							leftUserId,
							displayName != null ? displayName : leftUserId,
							envelope.eventId());
					emitDocumentViewersUpdated(
							roomId,
							prevDocId,
							presenceManager.getDocumentViewers(roomId, prevDocId),
							localRoomConns,
							envelope.eventId());
				}
				boolean fullyOffline = collaborators.stream().noneMatch(c -> c.userId().equals(leftUserId));
				WsEnvelope leftEnv = messageSender.createEnvelope(
						WsMessageType.USER_LEFT,
						roomId,
						envelope.eventId(),
						new UserLeftEvent(roomId, leftUserId, leftConnId, fullyOffline, collaborators));
				sendToConnections(localRoomConns, null, leftEnv);
			}
			case PRESENCE_ACTIVITY -> {
				CollaboratorPresenceView updated = findCollaborator(collaborators, envelope.userId());
				if (updated != null) {
					WsEnvelope statusEnv = messageSender.createEnvelope(
							WsMessageType.USER_STATUS_CHANGED,
							roomId,
							envelope.eventId(),
							new UserPresenceChangedEvent(roomId, updated, collaborators));
					sendToConnections(localRoomConns, null, statusEnv);
				}
			}
			case DOCUMENT_VIEW_CHANGED -> {
				String prevDocId = asNonBlankString(envelope.payload().get("previousDocumentId"));
				String nextDocId = asNonBlankString(envelope.payload().get("documentId"));
				String displayName = asNonBlankString(envelope.payload().get("displayName"));
				if (prevDocId != null && !prevDocId.equals(nextDocId) && envelope.connectionId() != null) {
					clearAndBroadcastCursorSelectionRemoval(
							roomId,
							prevDocId,
							envelope.connectionId(),
							envelope.userId(),
							displayName != null ? displayName : envelope.userId(),
							envelope.eventId());
					emitDocumentViewersUpdated(
							roomId,
							prevDocId,
							presenceManager.getDocumentViewers(roomId, prevDocId),
							localRoomConns,
							envelope.eventId());
				}
				if (nextDocId != null) {
					emitDocumentViewersUpdated(
							roomId,
							nextDocId,
							presenceManager.getDocumentViewers(roomId, nextDocId),
							localRoomConns,
							envelope.eventId());
				}
				CollaboratorPresenceView updated = findCollaborator(collaborators, envelope.userId());
				if (updated != null) {
					WsEnvelope statusEnv = messageSender.createEnvelope(
							WsMessageType.USER_STATUS_CHANGED,
							roomId,
							envelope.eventId(),
							new UserPresenceChangedEvent(roomId, updated, collaborators));
					sendToConnections(localRoomConns, null, statusEnv);
				}
			}
			default -> {
			}
		}
	}

	public void handleDistributedCursorEvent(DistributedEventEnvelope envelope) {
		ObjectMapper mapper = objectMapperAvailable();
		if (envelope == null || mapper == null) {
			return;
		}
		Object rawCursor = envelope.payload().get("cursorState");
		if (rawCursor == null) {
			return;
		}
		RemoteCursorState state = mapper.convertValue(rawCursor, RemoteCursorState.class);
		if (state == null
				|| !envelope.roomId().equals(state.workspaceId())
				|| !envelope.documentId().equals(state.documentId())) {
			return;
		}
		if (!cursorService.cacheRemoteCursor(state)) {
			return;
		}
		Set<String> localViewers = presenceManager.getDocumentViewerConnectionIds(
				state.workspaceId(), state.documentId(), state.connectionId());
		if (!localViewers.isEmpty()) {
			WsEnvelope env = messageSender.createEnvelope(
					WsMessageType.CURSOR_BROADCAST,
					state.workspaceId(),
					envelope.eventId(),
					toCursorBroadcast(state, true));
			sendToConnections(localViewers, null, env);
		}
	}

	public void handleDistributedSelectionEvent(DistributedEventEnvelope envelope) {
		ObjectMapper mapper = objectMapperAvailable();
		if (envelope == null || mapper == null) {
			return;
		}
		Object rawSel = envelope.payload().get("selectionState");
		if (rawSel == null) {
			return;
		}
		RemoteSelectionState state = mapper.convertValue(rawSel, RemoteSelectionState.class);
		if (state == null
				|| !envelope.roomId().equals(state.workspaceId())
				|| !envelope.documentId().equals(state.documentId())) {
			return;
		}
		if (!selectionService.cacheRemoteSelection(state)) {
			return;
		}
		Set<String> localViewers = presenceManager.getDocumentViewerConnectionIds(
				state.workspaceId(), state.documentId(), state.connectionId());
		if (!localViewers.isEmpty()) {
			WsEnvelope env = messageSender.createEnvelope(
					WsMessageType.SELECTION_BROADCAST,
					state.workspaceId(),
					envelope.eventId(),
					toSelectionBroadcast(state, !state.empty()));
			sendToConnections(localViewers, null, env);
		}
	}

	public void broadcastWorkspacePresenceSnapshot(String roomId) {
		if (roomId == null || roomId.isBlank()) {
			return;
		}
		Set<String> localRoomConns = presenceManager.getRoomConnectionIds(roomId);
		if (localRoomConns.isEmpty()) {
			lastReconciledRoomSignatures.remove(roomId);
			return;
		}
		List<CollaboratorPresenceView> collaborators = presenceManager.getRoomCollaborators(roomId);
		lastReconciledRoomSignatures.put(roomId, computeCollaboratorSignature(collaborators));
		WsEnvelope snapshotEnv = messageSender.createEnvelope(
				WsMessageType.PRESENCE_SNAPSHOT,
				roomId,
				null,
				new PresenceSnapshotEvent(roomId, collaborators));
		sendToConnections(localRoomConns, null, snapshotEnv);
		for (String docId : presenceManager.getActiveLocalDocumentIds(roomId)) {
			emitDocumentViewersUpdated(
					roomId,
					docId,
					presenceManager.getDocumentViewers(roomId, docId),
					localRoomConns,
					null);
		}
	}

	public void reconcileAllLocalRooms() {
		for (String roomId : presenceManager.getActiveLocalRoomIds()) {
			Set<String> localRoomConns = presenceManager.getRoomConnectionIds(roomId);
			if (localRoomConns.isEmpty()) {
				lastReconciledRoomSignatures.remove(roomId);
				continue;
			}
			List<CollaboratorPresenceView> collaborators = presenceManager.getRoomCollaborators(roomId);
			lastReconciledRoomSignatures.put(roomId, computeCollaboratorSignature(collaborators));
			WsEnvelope snapshotEnv = messageSender.createEnvelope(
					WsMessageType.PRESENCE_SNAPSHOT,
					roomId,
					null,
					new PresenceSnapshotEvent(roomId, collaborators));
			sendToConnections(localRoomConns, null, snapshotEnv);
			for (String docId : presenceManager.getActiveLocalDocumentIds(roomId)) {
				emitDocumentViewersUpdated(
						roomId,
						docId,
						presenceManager.getDocumentViewers(roomId, docId),
						localRoomConns,
						null);
			}
		}
	}

	/**
	 * Checks active local rooms against live Redis state and pushes fresh snapshots whenever
	 * expired remote connections are pruned passively by Redis TTL.
	 */
	public void reconcileChangedRooms() {
		for (String roomId : presenceManager.getActiveLocalRoomIds()) {
			Set<String> localRoomConns = presenceManager.getRoomConnectionIds(roomId);
			if (localRoomConns.isEmpty()) {
				lastReconciledRoomSignatures.remove(roomId);
				continue;
			}
			List<CollaboratorPresenceView> collaborators = presenceManager.getRoomCollaborators(roomId);
			List<String> nextSig = computeCollaboratorSignature(collaborators);
			List<String> prevSig = lastReconciledRoomSignatures.put(roomId, nextSig);
			if (prevSig != null && !prevSig.equals(nextSig)) {
				WsEnvelope snapshotEnv = messageSender.createEnvelope(
						WsMessageType.PRESENCE_SNAPSHOT,
						roomId,
						null,
						new PresenceSnapshotEvent(roomId, collaborators));
				sendToConnections(localRoomConns, null, snapshotEnv);
				for (String docId : presenceManager.getActiveLocalDocumentIds(roomId)) {
					emitDocumentViewersUpdated(
							roomId,
							docId,
							presenceManager.getDocumentViewers(roomId, docId),
							localRoomConns,
							null);
				}
			}
		}
	}

	private static List<String> computeCollaboratorSignature(List<CollaboratorPresenceView> collaborators) {
		return collaborators.stream()
				.map(c -> c.userId() + ":" + c.connectionCount() + ":" + c.status() + ":" + c.activeDocumentIds())
				.toList();
	}

	private void sendExistingDocumentCursorsAndSelections(
			WebSocketConnectionMetadata recipient,
			String roomId,
			String documentId) {
		Map<String, RemoteCursorState> mergedCursors = new LinkedHashMap<>();
		for (RemoteCursorState cursor : cursorService.getActiveCursors(roomId, documentId, recipient.getConnectionId())) {
			mergedCursors.put(cursor.connectionId(), cursor);
		}
		DistributedPresenceStore store = distributedStore();
		if (store != null && store.isActive()) {
			for (RemoteCursorState distCursor : store.findLiveDocumentCursors(
					roomId, documentId, recipient.getConnectionId())) {
				cursorService.cacheRemoteCursor(distCursor);
				mergedCursors.putIfAbsent(distCursor.connectionId(), distCursor);
			}
		}
		for (RemoteCursorState cursor : mergedCursors.values()) {
			messageSender.sendToConnection(
					recipient,
					messageSender.createEnvelope(
							WsMessageType.CURSOR_BROADCAST,
							roomId,
							null,
							toCursorBroadcast(cursor, true)));
		}

		Map<String, RemoteSelectionState> mergedSelections = new LinkedHashMap<>();
		for (RemoteSelectionState sel : selectionService.getActiveSelections(roomId, documentId, recipient.getConnectionId())) {
			mergedSelections.put(sel.connectionId(), sel);
		}
		if (store != null && store.isActive()) {
			for (RemoteSelectionState distSel : store.findLiveDocumentSelections(
					roomId, documentId, recipient.getConnectionId())) {
				selectionService.cacheRemoteSelection(distSel);
				mergedSelections.putIfAbsent(distSel.connectionId(), distSel);
			}
		}
		for (RemoteSelectionState sel : mergedSelections.values()) {
			messageSender.sendToConnection(
					recipient,
					messageSender.createEnvelope(
							WsMessageType.SELECTION_BROADCAST,
							roomId,
							null,
							toSelectionBroadcast(sel, true)));
		}
	}

	private void publishDistributedEvent(
			DistributedEventType type,
			String roomId,
			String documentId,
			String userId,
			String connectionId,
			Map<String, Object> payload) {
		if (redisEventPublisherProvider == null) {
			return;
		}
		redisEventPublisherProvider.ifAvailable(
				publisher -> publisher.publish(type, roomId, documentId, userId, connectionId, new HashMap<>(payload)));
	}

	private DistributedPresenceStore distributedStore() {
		return distributedPresenceStoreProvider != null
				? distributedPresenceStoreProvider.getIfAvailable()
				: null;
	}

	private ObjectMapper objectMapperAvailable() {
		return objectMapperProvider != null
				? objectMapperProvider.getIfAvailable()
				: null;
	}

	private static CollaboratorPresenceView findCollaborator(
			List<CollaboratorPresenceView> collaborators,
			String userId) {
		if (userId == null) {
			return null;
		}
		return collaborators.stream().filter(c -> userId.equals(c.userId())).findFirst().orElse(null);
	}

	private static String asNonBlankString(Object val) {
		if (val == null) {
			return null;
		}
		String str = String.valueOf(val).trim();
		return str.isEmpty() ? null : str;
	}

	private void clearAndBroadcastCursorSelectionRemoval(
			String roomId,
			String documentId,
			PresenceConnectionRecord removed,
			String correlationId) {
		clearAndBroadcastCursorSelectionRemoval(
				roomId,
				documentId,
				removed.getConnectionId(),
				removed.getUserId(),
				removed.getDisplayName(),
				correlationId);
	}

	private void clearAndBroadcastCursorSelectionRemoval(
			String roomId,
			String documentId,
			String connectionId,
			String userId,
			String displayName,
			String correlationId) {
		Set<String> remainingViewers = presenceManager.getDocumentViewerConnectionIds(
				roomId, documentId, connectionId);

		cursorService.removeCursor(roomId, documentId, connectionId).ifPresent(removedCursor -> {
			DistributedPresenceStore store = distributedStore();
			if (store != null && store.isActive()) {
				store.removeCursor(roomId, documentId, connectionId);
			}
			WsEnvelope clearCursor = messageSender.createEnvelope(
					WsMessageType.CURSOR_BROADCAST,
					roomId,
					correlationId,
					new CursorBroadcastEvent(
							roomId,
							documentId,
							connectionId,
							userId,
							displayName,
							removedCursor.cursorColor(),
							removedCursor.anchor(),
							removedCursor.lineNumber(),
							removedCursor.column(),
							false,
							dateTimeUtil.nowUtc()));
			sendToConnections(remainingViewers, null, clearCursor);
		});

		selectionService.removeSelection(roomId, documentId, connectionId).ifPresent(removedSel -> {
			DistributedPresenceStore store = distributedStore();
			if (store != null && store.isActive()) {
				store.removeSelection(roomId, documentId, connectionId);
			}
			WsEnvelope clearSelection = messageSender.createEnvelope(
					WsMessageType.SELECTION_BROADCAST,
					roomId,
					correlationId,
					new SelectionBroadcastEvent(
							roomId,
							documentId,
							connectionId,
							userId,
							displayName,
							removedSel.cursorColor(),
							removedSel.anchor(),
							removedSel.head(),
							true,
							false,
							dateTimeUtil.nowUtc()));
			sendToConnections(remainingViewers, null, clearSelection);
		});
	}

	private void emitUserLeftOrStatusUpdated(LeavePresenceResult leaveResult, String correlationId) {
		if (leaveResult.remainingRoomConnectionIds().isEmpty()) {
			return;
		}
		String roomId = leaveResult.removedRecord().getWorkspaceId();
		WsEnvelope envelope = messageSender.createEnvelope(
				WsMessageType.USER_LEFT,
				roomId,
				correlationId,
				new UserLeftEvent(
						roomId,
						leaveResult.removedRecord().getUserId(),
						leaveResult.removedRecord().getConnectionId(),
						leaveResult.userFullyOfflineInRoom(),
						leaveResult.remainingCollaborators()));
		sendToConnections(leaveResult.remainingRoomConnectionIds(), null, envelope);
	}

	private void emitDocumentViewersUpdated(
			String roomId,
			String documentId,
			java.util.List<com.syncengine.presence.dto.PresencePayloads.DocumentViewerView> viewers,
			Set<String> targets,
			String correlationId) {
		WsEnvelope env = messageSender.createEnvelope(
				WsMessageType.DOCUMENT_VIEWERS_UPDATED,
				roomId,
				correlationId,
				new DocumentViewersUpdatedEvent(roomId, documentId, viewers != null ? viewers : java.util.List.of()));
		sendToConnections(targets, null, env);
	}

	private void sendToConnections(Set<String> targetConnectionIds, String excludedId, WsEnvelope envelope) {
		for (String targetId : targetConnectionIds) {
			if (excludedId != null && excludedId.equals(targetId)) {
				continue;
			}
			messageSender.sendToConnectionId(targetId, envelope);
		}
	}

	private static CursorBroadcastEvent toCursorBroadcast(RemoteCursorState s, boolean active) {
		return new CursorBroadcastEvent(
				s.workspaceId(),
				s.documentId(),
				s.connectionId(),
				s.userId(),
				s.displayName(),
				s.cursorColor(),
				s.anchor(),
				s.lineNumber(),
				s.column(),
				active,
				s.updatedAt());
	}

	private static SelectionBroadcastEvent toSelectionBroadcast(RemoteSelectionState s, boolean active) {
		return new SelectionBroadcastEvent(
				s.workspaceId(),
				s.documentId(),
				s.connectionId(),
				s.userId(),
				s.displayName(),
				s.cursorColor(),
				s.anchor(),
				s.head(),
				s.empty(),
				active,
				s.updatedAt());
	}
}
