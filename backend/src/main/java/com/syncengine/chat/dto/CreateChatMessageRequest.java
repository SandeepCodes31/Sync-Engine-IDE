package com.syncengine.chat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateChatMessageRequest(
		@NotBlank(message = "Message content is required")
		@Size(max = 16000, message = "Message content must not exceed 16000 characters")
		String content,

		String messageType,

		String language,

		String parentMessageId,

		@Size(max = 128, message = "clientMessageId must not exceed 128 characters")
		String clientMessageId) {
}
