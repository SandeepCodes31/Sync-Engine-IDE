package com.syncengine.collaboration.model;

import com.syncengine.websocket.exception.WebSocketProtocolException;
import java.util.regex.Pattern;

/**
 * Stable collaborative document identifier tying an authorized workspace/room ({@code workspaceId})
 * cleanly to an immutable {@code fileId}. Immune to file renames and cross-workspace path collisions.
 */
public record DocumentKey(String workspaceId, String fileId) {

	private static final Pattern OBJECT_ID_PATTERN = Pattern.compile("^[a-fA-F0-9]{24}$");

	public DocumentKey {
		if (workspaceId == null || !OBJECT_ID_PATTERN.matcher(workspaceId).matches()) {
			throw new WebSocketProtocolException(
					"INVALID_WORKSPACE_ID",
					"workspaceId must be a valid 24-character hex identifier",
					true,
					true);
		}
		if (fileId == null || !OBJECT_ID_PATTERN.matcher(fileId).matches()) {
			throw new WebSocketProtocolException(
					"INVALID_DOCUMENT_ID",
					"documentId must be a valid 24-character hex file identifier",
					true,
					true);
		}
	}

	public String asKey() {
		return workspaceId + ":" + fileId;
	}
}
