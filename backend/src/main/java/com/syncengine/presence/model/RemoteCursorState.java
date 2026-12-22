package com.syncengine.presence.model;

import java.time.Instant;

/**
 * Latest server-validated cursor state for a single active document viewer connection.
 */
public record RemoteCursorState(
		String connectionId,
		String userId,
		String displayName,
		String cursorColor,
		String workspaceId,
		String documentId,
		CrdtAnchor anchor,
		int lineNumber,
		int column,
		Instant updatedAt) {
}
