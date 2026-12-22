package com.syncengine.dto.response;

import java.time.Instant;

public record CodeSyncEventResponse(
		String workspaceId,
		String fileId,
		String content,
		long revision,
		String senderId,
		String senderUsername,
		String clientSessionId,
		Instant timestamp) {
}
