package com.syncengine.chat.dto;

import jakarta.validation.constraints.NotBlank;

public record MarkChatReadRequest(
		@NotBlank(message = "lastReadMessageId is required")
		String lastReadMessageId) {
}
