package com.syncengine.presence.model;

import java.time.Instant;

/**
 * Latest server-validated text selection state for a single active document viewer connection.
 */
public record RemoteSelectionState(
		String connectionId,
		String userId,
		String displayName,
		String cursorColor,
		String workspaceId,
		String documentId,
		CrdtAnchor anchor,
		CrdtAnchor head,
		boolean empty,
		Instant updatedAt) {
}
