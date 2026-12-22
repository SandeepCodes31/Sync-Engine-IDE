package com.syncengine.chat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UpdateChatMessageRequest(
		@NotBlank(message = "Updated message content is required")
		@Size(max = 16000, message = "Message content must not exceed 16000 characters")
		String content) {
}
