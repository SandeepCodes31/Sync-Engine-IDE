package com.syncengine.presence.service;

import com.syncengine.presence.dto.PresencePayloads.SelectionUpdateRequest;
import com.syncengine.presence.model.PresenceConnectionRecord;
import com.syncengine.presence.model.PresenceStatus;
import com.syncengine.presence.model.RemoteSelectionState;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * Validates, stores, and cleans up per-connection CRDT-anchored text selections.
 */
@Service
public class SelectionService {

	private static final int MAX_SELECTION_UPDATES_PER_SECOND = 60;

	private final Map<String, Map<String, RemoteSelectionState>> selectionsByDocument = new ConcurrentHashMap<>();
	private final DateTimeUtil dateTimeUtil;

	public SelectionService(DateTimeUtil dateTimeUtil) {
		this.dateTimeUtil = dateTimeUtil;
	}

	public Optional<RemoteSelectionState> updateSelection(
			PresenceConnectionRecord viewer,
			String roomId,
			SelectionUpdateRequest request) {
		if (request == null || request.documentId() == null || request.anchor() == null || request.head() == null) {
			throw new WebSocketProtocolException(
					"INVALID_SELECTION_PAYLOAD",
					"documentId, anchor, and head are required",
					true,
					false,
					true);
		}

		Instant now = dateTimeUtil.nowUtc();
		if (!viewer.allowCursorOrSelectionUpdate(now, MAX_SELECTION_UPDATES_PER_SECOND)) {
			return Optional.empty();
		}

		viewer.setStatus(PresenceStatus.ACTIVE);
		viewer.updateLastActivityAt(now);

		boolean empty = Boolean.TRUE.equals(request.empty());
		RemoteSelectionState state = new RemoteSelectionState(
				viewer.getConnectionId(),
				viewer.getUserId(),
				viewer.getDisplayName(),
				viewer.getCursorColor(),
				roomId,
				request.documentId(),
				request.anchor(),
				request.head(),
				empty,
				now);

		String key = docKey(roomId, request.documentId());
		if (empty) {
			Map<String, RemoteSelectionState> map = selectionsByDocument.get(key);
			if (map != null) {
				map.remove(viewer.getConnectionId());
				if (map.isEmpty()) {
					selectionsByDocument.remove(key, map);
				}
			}
		} else {
			selectionsByDocument
					.computeIfAbsent(key, ignored -> new ConcurrentHashMap<>())
					.put(viewer.getConnectionId(), state);
		}
		return Optional.of(state);
	}

	public boolean cacheRemoteSelection(RemoteSelectionState remoteState) {
		if (remoteState == null || remoteState.workspaceId() == null || remoteState.documentId() == null) {
			return false;
		}
		String key = docKey(remoteState.workspaceId(), remoteState.documentId());
		Map<String, RemoteSelectionState> map = selectionsByDocument.get(key);
		if (remoteState.empty()) {
			if (map != null) {
				RemoteSelectionState existing = map.get(remoteState.connectionId());
				if (existing != null && remoteState.updatedAt() != null && existing.updatedAt() != null
						&& remoteState.updatedAt().isBefore(existing.updatedAt())) {
					return false;
				}
				map.remove(remoteState.connectionId());
				if (map.isEmpty()) {
					selectionsByDocument.remove(key, map);
				}
			}
			return true;
		}
		Map<String, RemoteSelectionState> activeMap = selectionsByDocument
				.computeIfAbsent(key, ignored -> new ConcurrentHashMap<>());
		RemoteSelectionState existing = activeMap.get(remoteState.connectionId());
		if (existing != null && remoteState.updatedAt() != null && existing.updatedAt() != null
				&& remoteState.updatedAt().isBefore(existing.updatedAt())) {
			return false;
		}
		activeMap.put(remoteState.connectionId(), remoteState);
		return true;
	}

	public Optional<RemoteSelectionState> removeSelection(String roomId, String documentId, String connectionId) {
		if (roomId == null || documentId == null || connectionId == null) {
			return Optional.empty();
		}
		String key = docKey(roomId, documentId);
		Map<String, RemoteSelectionState> docSelections = selectionsByDocument.get(key);
		if (docSelections == null) {
			return Optional.empty();
		}
		RemoteSelectionState removed = docSelections.remove(connectionId);
		if (docSelections.isEmpty()) {
			selectionsByDocument.remove(key, docSelections);
		}
		return Optional.ofNullable(removed);
	}

	public List<RemoteSelectionState> getActiveSelections(String roomId, String documentId, String excludedConnectionId) {
		Map<String, RemoteSelectionState> docSelections = selectionsByDocument.get(docKey(roomId, documentId));
		if (docSelections == null || docSelections.isEmpty()) {
			return List.of();
		}
		return docSelections.values().stream()
				.filter(state -> excludedConnectionId == null || !excludedConnectionId.equals(state.connectionId()))
				.toList();
	}

	private static String docKey(String roomId, String documentId) {
		return roomId + ":" + documentId;
	}
}
