package com.syncengine.chat.controller;

import com.syncengine.chat.dto.ChatHistoryResponse;
import com.syncengine.chat.dto.ChatMessageResponse;
import com.syncengine.chat.dto.ChatUnreadSummaryResponse;
import com.syncengine.chat.dto.CreateChatMessageRequest;
import com.syncengine.chat.dto.MarkChatReadRequest;
import com.syncengine.chat.dto.UpdateChatMessageRequest;
import com.syncengine.chat.service.ChatService;
import com.syncengine.chat.service.ChatService.CreateMessageOutcome;
import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.security.SecurityUtils;
import com.syncengine.util.DateTimeUtil;
import jakarta.validation.Valid;
import java.time.Instant;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(ApiConstants.WORKSPACES_BASE_PATH + "/{workspaceId}/chat")
public class ChatController {

	private final ChatService chatService;
	private final DateTimeUtil dateTimeUtil;

	public ChatController(ChatService chatService, DateTimeUtil dateTimeUtil) {
		this.chatService = chatService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@GetMapping("/messages")
	public ResponseEntity<ApiResponse<ChatHistoryResponse>> getMessages(
			@PathVariable String workspaceId,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant beforeCreatedAt,
			@RequestParam(required = false) String beforeMessageId,
			@RequestParam(required = false) Integer limit) {
		String actorUserId = SecurityUtils.getCurrentUserId();
		ChatHistoryResponse history = chatService.getMessages(
				workspaceId, actorUserId, beforeCreatedAt, beforeMessageId, limit);
		return ResponseEntity.ok(
				ApiResponse.success("Chat messages retrieved", history, dateTimeUtil.nowUtc()));
	}

	@PostMapping("/messages")
	public ResponseEntity<ApiResponse<ChatMessageResponse>> sendMessage(
			@PathVariable String workspaceId,
			@Valid @RequestBody CreateChatMessageRequest request) {
		String actorUserId = SecurityUtils.getCurrentUserId();
		CreateMessageOutcome outcome = chatService.createMessage(
				workspaceId, actorUserId, request, null, true);
		HttpStatus status = outcome.createdNew() ? HttpStatus.CREATED : HttpStatus.OK;
		String msg = outcome.createdNew()
				? "Chat message sent"
				: "Duplicate message ignored";
		return ResponseEntity.status(status)
				.body(ApiResponse.success(msg, outcome.message(), dateTimeUtil.nowUtc()));
	}

	@PatchMapping("/messages/{messageId}")
	public ResponseEntity<ApiResponse<ChatMessageResponse>> editMessage(
			@PathVariable String workspaceId,
			@PathVariable String messageId,
			@Valid @RequestBody UpdateChatMessageRequest request) {
		String actorUserId = SecurityUtils.getCurrentUserId();
		ChatMessageResponse updated = chatService.editMessage(
				workspaceId, messageId, actorUserId, request, null);
		return ResponseEntity.ok(
				ApiResponse.success("Chat message updated", updated, dateTimeUtil.nowUtc()));
	}

	@DeleteMapping("/messages/{messageId}")
	public ResponseEntity<ApiResponse<ChatMessageResponse>> deleteMessage(
			@PathVariable String workspaceId,
			@PathVariable String messageId) {
		String actorUserId = SecurityUtils.getCurrentUserId();
		ChatMessageResponse deleted = chatService.deleteMessage(
				workspaceId, messageId, actorUserId, null);
		return ResponseEntity.ok(
				ApiResponse.success("Chat message deleted", deleted, dateTimeUtil.nowUtc()));
	}

	@PostMapping("/read")
	public ResponseEntity<ApiResponse<ChatUnreadSummaryResponse>> markAsRead(
			@PathVariable String workspaceId,
			@Valid @RequestBody MarkChatReadRequest request) {
		String actorUserId = SecurityUtils.getCurrentUserId();
		ChatUnreadSummaryResponse summary = chatService.markAsRead(
				workspaceId, actorUserId, request.lastReadMessageId(), null, true);
		return ResponseEntity.ok(
				ApiResponse.success("Chat read position updated", summary, dateTimeUtil.nowUtc()));
	}

	@GetMapping("/unread")
	public ResponseEntity<ApiResponse<ChatUnreadSummaryResponse>> getUnreadSummary(
			@PathVariable String workspaceId) {
		String actorUserId = SecurityUtils.getCurrentUserId();
		ChatUnreadSummaryResponse summary = chatService.getUnreadSummary(workspaceId, actorUserId);
		return ResponseEntity.ok(
				ApiResponse.success("Unread summary retrieved", summary, dateTimeUtil.nowUtc()));
	}
}
