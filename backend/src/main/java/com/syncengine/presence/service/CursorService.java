package com.syncengine.presence.service;

import com.syncengine.presence.dto.PresencePayloads.CursorUpdateRequest;
import com.syncengine.presence.model.PresenceConnectionRecord;
import com.syncengine.presence.model.PresenceStatus;
import com.syncengine.presence.model.RemoteCursorState;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * Validates, stores, and cleans up per-connection collaborative cursor positions.
 */
@Service
public class CursorService {

	private static final int MAX_CURSOR_UPDATES_PER_SECOND = 60;

	private final Map<String, Map<String, RemoteCursorState>> cursorsByDocument = new ConcurrentHashMap<>();
	private final DateTimeUtil dateTimeUtil;

	public CursorService(DateTimeUtil dateTimeUtil) {
		this.dateTimeUtil = dateTimeUtil;
	}

	public Optional<RemoteCursorState> updateCursor(
			PresenceConnectionRecord viewer,
			String roomId,
			CursorUpdateRequest request) {
		if (request == null || request.documentId() == null || request.anchor() == null) {
			throw new WebSocketProtocolException(
					"INVALID_CURSOR_PAYLOAD",
					"documentId and CRDT cursor anchor are required",
					true,
					false,
					true);
		}
		int line = request.lineNumber() != null ? request.lineNumber() : 1;
		int col = request.column() != null ? request.column() : 1;
		if (line < 1 || col < 1) {
			throw new WebSocketProtocolException(
					"INVALID_CURSOR_POSITION",
					"lineNumber and column must be >= 1",
					true,
					false,
					true);
		}

		Instant now = dateTimeUtil.nowUtc();
		if (!viewer.allowCursorOrSelectionUpdate(now, MAX_CURSOR_UPDATES_PER_SECOND)) {
			// Drop excessive burst silently while keeping connection alive
			return Optional.empty();
		}

		viewer.setStatus(PresenceStatus.ACTIVE);
		viewer.updateLastActivityAt(now);

		RemoteCursorState state = new RemoteCursorState(
				viewer.getConnectionId(),
				viewer.getUserId(),
				viewer.getDisplayName(),
				viewer.getCursorColor(),
				roomId,
				request.documentId(),
				request.anchor(),
				line,
				col,
				now);

		cursorsByDocument
				.computeIfAbsent(docKey(roomId, request.documentId()), ignored -> new ConcurrentHashMap<>())
				.put(viewer.getConnectionId(), state);
		return Optional.of(state);
	}

	public boolean cacheRemoteCursor(RemoteCursorState remoteState) {
		if (remoteState == null || remoteState.workspaceId() == null || remoteState.documentId() == null) {
			return false;
		}
		Map<String, RemoteCursorState> docCursors = cursorsByDocument
				.computeIfAbsent(docKey(remoteState.workspaceId(), remoteState.documentId()),
						ignored -> new ConcurrentHashMap<>());
		RemoteCursorState existing = docCursors.get(remoteState.connectionId());
		if (existing != null && remoteState.updatedAt() != null && existing.updatedAt() != null
				&& remoteState.updatedAt().isBefore(existing.updatedAt())) {
			return false;
		}
		docCursors.put(remoteState.connectionId(), remoteState);
		return true;
	}

	public Optional<RemoteCursorState> removeCursor(String roomId, String documentId, String connectionId) {
		if (roomId == null || documentId == null || connectionId == null) {
			return Optional.empty();
		}
		String key = docKey(roomId, documentId);
		Map<String, RemoteCursorState> docCursors = cursorsByDocument.get(key);
		if (docCursors == null) {
			return Optional.empty();
		}
		RemoteCursorState removed = docCursors.remove(connectionId);
		if (docCursors.isEmpty()) {
			cursorsByDocument.remove(key, docCursors);
		}
		return Optional.ofNullable(removed);
	}

	public List<RemoteCursorState> getActiveCursors(String roomId, String documentId, String excludedConnectionId) {
		Map<String, RemoteCursorState> docCursors = cursorsByDocument.get(docKey(roomId, documentId));
		if (docCursors == null || docCursors.isEmpty()) {
			return List.of();
		}
		return docCursors.values().stream()
				.filter(state -> excludedConnectionId == null || !excludedConnectionId.equals(state.connectionId()))
				.toList();
	}

	private static String docKey(String roomId, String documentId) {
		return roomId + ":" + documentId;
	}
}
