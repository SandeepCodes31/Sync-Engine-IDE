package com.syncengine.chat.dto;

import java.time.Instant;

public record ChatMessageResponse(
		String id,
		String workspaceId,
		String senderId,
		String senderName,
		String content,
		String messageType,
		String language,
		String parentMessageId,
		String parentPreviewSender,
		String parentPreviewSnippet,
		String clientMessageId,
		Instant createdAt,
		Instant updatedAt,
		boolean edited,
		boolean deleted) {
}
