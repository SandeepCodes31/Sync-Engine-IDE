package com.syncengine.chat.service;

import com.syncengine.chat.dto.ChatHistoryResponse;
import com.syncengine.chat.dto.ChatMessageResponse;
import com.syncengine.chat.dto.ChatUnreadSummaryResponse;
import com.syncengine.chat.dto.CreateChatMessageRequest;
import com.syncengine.chat.dto.UpdateChatMessageRequest;
import com.syncengine.chat.exception.ChatRateLimitException;
import com.syncengine.chat.model.ChatMessageEntity;
import com.syncengine.chat.model.ChatMessageType;
import com.syncengine.chat.model.ChatReadPositionEntity;
import com.syncengine.chat.repository.ChatMessageRepository;
import com.syncengine.chat.repository.ChatReadPositionRepository;
import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.notification.model.NotificationType;
import com.syncengine.notification.service.NotificationService;
import com.syncengine.repository.UserRepository;
import com.syncengine.service.WorkspaceAuthorizationService;
import com.syncengine.util.DateTimeUtil;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Core domain service for Phase 17 persistent workspace chat:
 * authorization, validation, rate limiting, idempotent creation, cursor pagination,
 * soft deletion, read-position tracking, and realtime broadcast coordination.
 */
@Service
public class ChatService {

	public static final int MAX_TEXT_LENGTH = 4_000;
	public static final int MAX_CODE_SNIPPET_LENGTH = 16_000;
	public static final int DEFAULT_PAGE_LIMIT = 50;
	public static final int MAX_PAGE_LIMIT = 100;
	private static final int PARENT_SNIPPET_PREVIEW_LIMIT = 120;
	private static final Set<String> SUPPORTED_SNIPPET_LANGUAGES =
			Set.of("java", "python", "cpp", "javascript", "plaintext");

	private final ChatMessageRepository messageRepository;
	private final ChatReadPositionRepository readPositionRepository;
	private final WorkspaceAuthorizationService authorizationService;
	private final UserRepository userRepository;
	private final MongoTemplate mongoTemplate;
	private final ChatRealtimeBroadcaster broadcaster;
	private final DateTimeUtil dateTimeUtil;

	private final int maxMessagesPerWindow;
	private final int rateLimitWindowSeconds;
	private final ConcurrentHashMap<String, Deque<Instant>> rateLimitWindows = new ConcurrentHashMap<>();
	private ObjectProvider<NotificationService> notificationServiceProvider;

	@Autowired
	public ChatService(
			ChatMessageRepository messageRepository,
			ChatReadPositionRepository readPositionRepository,
			WorkspaceAuthorizationService authorizationService,
			UserRepository userRepository,
			MongoTemplate mongoTemplate,
			ChatRealtimeBroadcaster broadcaster,
			DateTimeUtil dateTimeUtil,
			@Value("${app.chat.rate-limit-max-messages:30}") int maxMessagesPerWindow,
			@Value("${app.chat.rate-limit-window-seconds:10}") int rateLimitWindowSeconds) {
		this.messageRepository = messageRepository;
		this.readPositionRepository = readPositionRepository;
		this.authorizationService = authorizationService;
		this.userRepository = userRepository;
		this.mongoTemplate = mongoTemplate;
		this.broadcaster = broadcaster;
		this.dateTimeUtil = dateTimeUtil;
		this.maxMessagesPerWindow = Math.max(1, maxMessagesPerWindow);
		this.rateLimitWindowSeconds = Math.max(1, rateLimitWindowSeconds);
	}

	@Autowired(required = false)
	public void setNotificationServiceProvider(ObjectProvider<NotificationService> notificationServiceProvider) {
		this.notificationServiceProvider = notificationServiceProvider;
	}

	public ChatHistoryResponse getMessages(
			String workspaceId,
			String actorUserId,
			Instant beforeCreatedAt,
			String beforeMessageId,
			Integer limit) {
		authorizationService.requireWorkspaceMember(workspaceId, actorUserId);

		int pageSize = normalizeLimit(limit);
		if (beforeMessageId != null && !beforeMessageId.isBlank()) {
			authorizationService.validateObjectId(beforeMessageId.trim(), "Invalid cursor message ID format");
			if (beforeCreatedAt == null) {
				beforeCreatedAt = messageRepository.findByIdAndWorkspaceId(beforeMessageId.trim(), workspaceId)
						.map(ChatMessageEntity::getCreatedAt)
						.orElseThrow(() -> new ResourceNotFoundException("Cursor chat message not found"));
			}
		}

		Criteria criteria = Criteria.where("workspaceId").is(workspaceId);
		if (beforeCreatedAt != null && beforeMessageId != null && !beforeMessageId.isBlank()) {
			Criteria strictBeforeTime = Criteria.where("createdAt").lt(beforeCreatedAt);
			Criteria sameTimeBeforeId = new Criteria().andOperator(
					Criteria.where("createdAt").is(beforeCreatedAt),
					Criteria.where("_id").lt(beforeMessageId.trim()));
			criteria = new Criteria().andOperator(
					Criteria.where("workspaceId").is(workspaceId),
					new Criteria().orOperator(strictBeforeTime, sameTimeBeforeId));
		} else if (beforeCreatedAt != null) {
			criteria = new Criteria().andOperator(
					Criteria.where("workspaceId").is(workspaceId),
					Criteria.where("createdAt").lt(beforeCreatedAt));
		}

		Query query = Query.query(criteria)
				.with(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("_id")))
				.limit(pageSize + 1);

		List<ChatMessageEntity> fetched = mongoTemplate.find(query, ChatMessageEntity.class);
		boolean hasMore = fetched.size() > pageSize;
		List<ChatMessageEntity> pageSlice = hasMore
				? new ArrayList<>(fetched.subList(0, pageSize))
				: new ArrayList<>(fetched);
		// Reverse newest-first slice into chronological order (oldest -> newest)
		Collections.reverse(pageSlice);

		Map<String, ChatMessageEntity> parentsById = loadParentsBatch(workspaceId, pageSlice);
		List<ChatMessageResponse> responses = pageSlice.stream()
				.map(entity -> {
					String pId = entity.getParentMessageId();
					ChatMessageEntity parent = (pId != null && !pId.isBlank()) ? parentsById.get(pId) : null;
					return toResponse(entity, parent);
				})
				.toList();

		Instant nextCursorCreatedAt = !responses.isEmpty() && hasMore ? responses.get(0).createdAt() : null;
		String nextCursorMessageId = !responses.isEmpty() && hasMore ? responses.get(0).id() : null;

		ChatUnreadSummaryResponse unread = getUnreadSummary(workspaceId, actorUserId);
		return new ChatHistoryResponse(
				workspaceId,
				responses,
				hasMore,
				nextCursorCreatedAt,
				nextCursorMessageId,
				unread.unreadCount(),
				unread.lastReadMessageId(),
				unread.lastReadCreatedAt());
	}

	public CreateMessageOutcome createMessage(
			String workspaceId,
			String actorUserId,
			CreateChatMessageRequest request,
			String originConnectionId,
			boolean broadcastNow) {
		Workspace workspace = authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		if (request == null) {
			throw new IllegalArgumentException("Message payload is required");
		}

		ChatMessageType messageType = parseMessageType(request.messageType());
		String normalizedLanguage = normalizeLanguage(messageType, request.language());
		String normalizedContent = validateAndNormalizeContent(request.content(), messageType);
		String parentId = normalizeOptionalParent(workspaceId, request.parentMessageId());
		String normalizedClientMsgId = normalizeClientMessageId(request.clientMessageId());

		// Check idempotent retry before rate-limiting so retrying an unacknowledged message isn't penalized
		Optional<ChatMessageEntity> existing = messageRepository.findByWorkspaceIdAndSenderIdAndClientMessageId(
				workspaceId, actorUserId, normalizedClientMsgId);
		if (existing.isPresent()) {
			ChatMessageResponse response = toResponseWithParentLookup(workspaceId, existing.get());
			return new CreateMessageOutcome(response, false);
		}

		enforceRateLimit(workspaceId, actorUserId);

		String resolvedSenderName = resolveSenderName(workspace, actorUserId);
		Instant now = dateTimeUtil.nowUtc();
		ChatMessageEntity entity = new ChatMessageEntity(
				workspaceId,
				actorUserId,
				resolvedSenderName,
				normalizedContent,
				messageType,
				normalizedLanguage,
				parentId,
				normalizedClientMsgId,
				now,
				now);

		ChatMessageEntity saved;
		boolean newlyCreated = true;
		try {
			saved = messageRepository.save(entity);
		} catch (DuplicateKeyException dupEx) {
			saved = messageRepository.findByWorkspaceIdAndSenderIdAndClientMessageId(
					workspaceId, actorUserId, normalizedClientMsgId)
					.orElseThrow(() -> dupEx);
			newlyCreated = false;
		}

		// Sending a message implies the sender has caught up to their own message
		if (newlyCreated) {
			upsertReadPositionMonotonic(workspaceId, actorUserId, saved.getId(), saved.getCreatedAt());
		}

		ChatMessageResponse response = toResponseWithParentLookup(workspaceId, saved);
		if (newlyCreated && broadcastNow && broadcaster != null) {
			broadcaster.publishMessageCreated(workspaceId, response, originConnectionId);
			notifyMembersOfChatMessage(workspace, actorUserId, resolvedSenderName, saved);
		}
		return new CreateMessageOutcome(response, newlyCreated);
	}

	private void notifyMembersOfChatMessage(
			Workspace workspace,
			String senderId,
			String senderName,
			ChatMessageEntity saved) {
		if (notificationServiceProvider == null || workspace == null) {
			return;
		}
		NotificationService notifService = notificationServiceProvider.getIfAvailable();
		if (notifService == null) {
			return;
		}
		String preview;
		if (saved.getMessageType() == ChatMessageType.CODE_SNIPPET) {
			String lang = saved.getLanguage() != null ? saved.getLanguage() : "code";
			preview = "@" + senderName + " shared a " + lang + " snippet";
		} else {
			String cleaned = saved.getContent() != null
					? saved.getContent().replaceAll("\\s+", " ").trim()
					: "";
			if (cleaned.length() > 100) {
				cleaned = cleaned.substring(0, 100) + "...";
			}
			preview = "@" + senderName + ": " + cleaned;
		}
		String title = "New message in " + workspace.getName();
		for (WorkspaceMember member : workspace.getMembers()) {
			if (member.getUserId() == null || member.getUserId().equals(senderId)) {
				continue;
			}
			notifService.createAndPublishNotification(
					member.getUserId(),
					NotificationType.CHAT_MESSAGE_RECEIVED,
					title,
					preview,
					workspace.getId(),
					workspace.getName(),
					null,
					senderId,
					senderName,
					member.getRole());
		}
	}

	public ChatMessageResponse editMessage(
			String workspaceId,
			String messageId,
			String actorUserId,
			UpdateChatMessageRequest request,
			String originConnectionId) {
		authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		authorizationService.validateObjectId(messageId, "Invalid message ID format");
		if (request == null) {
			throw new IllegalArgumentException("Updated message payload is required");
		}

		ChatMessageEntity existing = messageRepository.findByIdAndWorkspaceId(messageId, workspaceId)
				.orElseThrow(() -> new ResourceNotFoundException("Chat message was not found"));

		if (!existing.getSenderId().equals(actorUserId)) {
			throw new AccessDeniedException("Only the original sender can edit this message");
		}
		if (existing.isDeleted()) {
			throw new IllegalArgumentException("Deleted messages cannot be edited");
		}

		String updatedContent = validateAndNormalizeContent(request.content(), existing.getMessageType());
		Instant now = dateTimeUtil.nowUtc();
		existing.setContent(updatedContent);
		existing.setEdited(true);
		existing.setUpdatedAt(now);
		ChatMessageEntity saved = messageRepository.save(existing);

		ChatMessageResponse response = toResponseWithParentLookup(workspaceId, saved);
		if (broadcaster != null) {
			broadcaster.publishMessageUpdated(workspaceId, response, originConnectionId);
		}
		return response;
	}

	public ChatMessageResponse deleteMessage(
			String workspaceId,
			String messageId,
			String actorUserId,
			String originConnectionId) {
		Workspace workspace = authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		authorizationService.validateObjectId(messageId, "Invalid message ID format");

		ChatMessageEntity existing = messageRepository.findByIdAndWorkspaceId(messageId, workspaceId)
				.orElseThrow(() -> new ResourceNotFoundException("Chat message was not found"));

		WorkspaceMember actor = authorizationService.requireMember(workspace, actorUserId);
		boolean isSender = existing.getSenderId().equals(actorUserId);
		boolean isAdminOrOwner =
				actor.getRole() == WorkspaceRole.OWNER || actor.getRole() == WorkspaceRole.ADMIN;
		if (!isSender && !isAdminOrOwner) {
			throw new AccessDeniedException(
					"Only the message sender or a workspace admin/owner can delete this message");
		}

		if (existing.isDeleted()) {
			return toResponseWithParentLookup(workspaceId, existing);
		}

		Instant now = dateTimeUtil.nowUtc();
		existing.setDeleted(true);
		existing.setContent("");
		existing.setDeletedByUserId(actorUserId);
		existing.setDeletedAt(now);
		existing.setUpdatedAt(now);
		ChatMessageEntity saved = messageRepository.save(existing);

		ChatMessageResponse response = toResponseWithParentLookup(workspaceId, saved);
		if (broadcaster != null) {
			broadcaster.publishMessageDeleted(workspaceId, response, actorUserId, originConnectionId);
		}
		return response;
	}

	public ChatUnreadSummaryResponse markAsRead(
			String workspaceId,
			String actorUserId,
			String lastReadMessageId,
			String originConnectionId,
			boolean broadcastReceipt) {
		authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		authorizationService.validateObjectId(lastReadMessageId, "Invalid message ID format");

		ChatMessageEntity target = messageRepository.findByIdAndWorkspaceId(lastReadMessageId, workspaceId)
				.orElseThrow(() -> new ResourceNotFoundException("Chat message was not found"));

		upsertReadPositionMonotonic(workspaceId, actorUserId, target.getId(), target.getCreatedAt());
		ChatUnreadSummaryResponse summary = getUnreadSummary(workspaceId, actorUserId);
		if (broadcastReceipt && broadcaster != null) {
			broadcaster.publishReadReceipt(workspaceId, summary, actorUserId, originConnectionId);
		}
		return summary;
	}

	public ChatUnreadSummaryResponse getUnreadSummary(String workspaceId, String actorUserId) {
		authorizationService.requireWorkspaceMember(workspaceId, actorUserId);

		Optional<ChatReadPositionEntity> readPos =
				readPositionRepository.findByWorkspaceIdAndUserId(workspaceId, actorUserId);
		if (readPos.isEmpty() || readPos.get().getLastReadCreatedAt() == null) {
			long unread = messageRepository.countByWorkspaceIdAndSenderIdNotAndDeletedFalse(workspaceId, actorUserId);
			return new ChatUnreadSummaryResponse(workspaceId, unread, null, null);
		}
		ChatReadPositionEntity pos = readPos.get();
		long unread = messageRepository.countByWorkspaceIdAndCreatedAtGreaterThanAndSenderIdNotAndDeletedFalse(
				workspaceId, pos.getLastReadCreatedAt(), actorUserId);
		return new ChatUnreadSummaryResponse(
				workspaceId,
				unread,
				pos.getLastReadMessageId(),
				pos.getLastReadCreatedAt());
	}

	public void deleteByWorkspaceId(String workspaceId) {
		if (workspaceId == null || workspaceId.isBlank()) {
			return;
		}
		messageRepository.deleteByWorkspaceId(workspaceId);
		readPositionRepository.deleteByWorkspaceId(workspaceId);
	}

	public String resolveDisplayName(Workspace workspace, String userId) {
		return resolveSenderName(workspace, userId);
	}

	private void upsertReadPositionMonotonic(
			String workspaceId,
			String userId,
			String messageId,
			Instant messageCreatedAt) {
		Instant now = dateTimeUtil.nowUtc();
		String id = workspaceId + ":" + userId;
		Optional<ChatReadPositionEntity> existingOpt =
				readPositionRepository.findByWorkspaceIdAndUserId(workspaceId, userId);
		if (existingOpt.isPresent()) {
			ChatReadPositionEntity existing = existingOpt.get();
			if (existing.getLastReadCreatedAt() != null
					&& messageCreatedAt.isBefore(existing.getLastReadCreatedAt())) {
				return;
			}
			if (messageId.equals(existing.getLastReadMessageId())) {
				return;
			}
			existing.setLastReadMessageId(messageId);
			existing.setLastReadCreatedAt(messageCreatedAt);
			existing.setUpdatedAt(now);
			readPositionRepository.save(existing);
			return;
		}

		ChatReadPositionEntity created = new ChatReadPositionEntity(
				id, workspaceId, userId, messageId, messageCreatedAt, now);
		try {
			readPositionRepository.save(created);
		} catch (DuplicateKeyException ignored) {
			readPositionRepository.findByWorkspaceIdAndUserId(workspaceId, userId).ifPresent(existing -> {
				if (existing.getLastReadCreatedAt() == null
						|| messageCreatedAt.isAfter(existing.getLastReadCreatedAt())) {
					existing.setLastReadMessageId(messageId);
					existing.setLastReadCreatedAt(messageCreatedAt);
					existing.setUpdatedAt(now);
					readPositionRepository.save(existing);
				}
			});
		}
	}

	private void enforceRateLimit(String workspaceId, String actorUserId) {
		String key = workspaceId + ":" + actorUserId;
		Instant now = dateTimeUtil.nowUtc();
		Instant cutoff = now.minusSeconds(rateLimitWindowSeconds);
		if (rateLimitWindows.size() >= 10_000) {
			rateLimitWindows.entrySet().removeIf(entry -> {
				synchronized (entry.getValue()) {
					while (!entry.getValue().isEmpty() && entry.getValue().peekFirst().isBefore(cutoff)) {
						entry.getValue().pollFirst();
					}
					return entry.getValue().isEmpty();
				}
			});
		}
		Deque<Instant> window = rateLimitWindows.computeIfAbsent(key, ignored -> new ArrayDeque<>());
		synchronized (window) {
			while (!window.isEmpty() && window.peekFirst().isBefore(cutoff)) {
				window.pollFirst();
			}
			if (window.size() >= maxMessagesPerWindow) {
				throw new ChatRateLimitException(
						"Chat rate limit exceeded (" + maxMessagesPerWindow + " messages per "
								+ rateLimitWindowSeconds + "s). Please slow down.");
			}
			window.addLast(now);
		}
	}

	private ChatMessageType parseMessageType(String rawType) {
		if (rawType == null || rawType.isBlank()) {
			return ChatMessageType.TEXT;
		}
		try {
			return ChatMessageType.valueOf(rawType.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException ex) {
			throw new IllegalArgumentException("Unsupported chat message type. Allowed values: TEXT, CODE_SNIPPET");
		}
	}

	private String normalizeLanguage(ChatMessageType type, String rawLang) {
		if (type == ChatMessageType.TEXT) {
			return null;
		}
		if (rawLang == null || rawLang.isBlank()) {
			return "plaintext";
		}
		String lower = rawLang.trim().toLowerCase(Locale.ROOT);
		String canonical = switch (lower) {
			case "c++" -> "cpp";
			case "js" -> "javascript";
			case "py" -> "python";
			case "text", "txt", "plain" -> "plaintext";
			default -> lower;
		};
		if (!SUPPORTED_SNIPPET_LANGUAGES.contains(canonical)) {
			throw new IllegalArgumentException(
					"Unsupported code snippet language. Allowed: java, python, cpp, javascript, plaintext");
		}
		return canonical;
	}

	private String validateAndNormalizeContent(String rawContent, ChatMessageType type) {
		if (rawContent == null || rawContent.isBlank()) {
			throw new IllegalArgumentException("Message content must not be empty");
		}
		// Strip NUL bytes / control characters other than newline/tab while preserving code indentation
		String cleaned = rawContent.replace("\u0000", "");
		if (type == ChatMessageType.TEXT) {
			cleaned = cleaned.trim();
			if (cleaned.isEmpty()) {
				throw new IllegalArgumentException("Message content must not be empty");
			}
			if (cleaned.length() > MAX_TEXT_LENGTH) {
				throw new IllegalArgumentException(
						"Text message cannot exceed " + MAX_TEXT_LENGTH + " characters");
			}
			return cleaned;
		}
		if (cleaned.length() > MAX_CODE_SNIPPET_LENGTH) {
			throw new IllegalArgumentException(
					"Code snippet cannot exceed " + MAX_CODE_SNIPPET_LENGTH + " characters");
		}
		return cleaned;
	}

	private String normalizeOptionalParent(String workspaceId, String parentMessageId) {
		if (parentMessageId == null || parentMessageId.isBlank()) {
			return null;
		}
		String trimmed = parentMessageId.trim();
		authorizationService.validateObjectId(trimmed, "Invalid parent message ID format");
		boolean exists = messageRepository.findByIdAndWorkspaceId(trimmed, workspaceId).isPresent();
		if (!exists) {
			throw new ResourceNotFoundException("Replied message was not found in this workspace");
		}
		return trimmed;
	}

	private String normalizeClientMessageId(String rawClientMessageId) {
		if (rawClientMessageId == null || rawClientMessageId.isBlank()) {
			return "srv-" + UUID.randomUUID();
		}
		String trimmed = rawClientMessageId.trim();
		if (trimmed.length() > 128) {
			throw new IllegalArgumentException("clientMessageId must not exceed 128 characters");
		}
		return trimmed;
	}

	private String resolveSenderName(Workspace workspace, String userId) {
		Optional<String> fromMember = workspace.findMemberByUserId(userId)
				.map(WorkspaceMember::getUsername)
				.filter(name -> name != null && !name.isBlank());
		if (fromMember.isPresent()) {
			return fromMember.get();
		}
		return userRepository.findById(userId)
				.map(User::getUsername)
				.filter(name -> name != null && !name.isBlank())
				.orElse("Collaborator");
	}

	private int normalizeLimit(Integer requestedLimit) {
		if (requestedLimit == null) {
			return DEFAULT_PAGE_LIMIT;
		}
		return Math.max(1, Math.min(MAX_PAGE_LIMIT, requestedLimit));
	}

	private Map<String, ChatMessageEntity> loadParentsBatch(
			String workspaceId,
			List<ChatMessageEntity> messages) {
		Set<String> parentIds = new HashSet<>();
		for (ChatMessageEntity msg : messages) {
			if (msg.getParentMessageId() != null && !msg.getParentMessageId().isBlank()) {
				parentIds.add(msg.getParentMessageId());
			}
		}
		if (parentIds.isEmpty()) {
			return Map.of();
		}
		Map<String, ChatMessageEntity> result = new HashMap<>();
		for (ChatMessageEntity parent : messageRepository.findAllById(parentIds)) {
			if (workspaceId.equals(parent.getWorkspaceId())) {
				result.put(parent.getId(), parent);
			}
		}
		return result;
	}

	private ChatMessageResponse toResponseWithParentLookup(String workspaceId, ChatMessageEntity entity) {
		ChatMessageEntity parent = null;
		if (entity.getParentMessageId() != null && !entity.getParentMessageId().isBlank()) {
			parent = messageRepository.findByIdAndWorkspaceId(entity.getParentMessageId(), workspaceId)
					.orElse(null);
		}
		return toResponse(entity, parent);
	}

	private ChatMessageResponse toResponse(ChatMessageEntity entity, ChatMessageEntity parent) {
		String displayedContent = entity.isDeleted() ? "This message was deleted" : entity.getContent();
		String parentSender = null;
		String parentSnippet = null;
		if (parent != null) {
			parentSender = parent.getSenderName();
			if (parent.isDeleted()) {
				parentSnippet = "This message was deleted";
			} else {
				String raw = parent.getContent() != null ? parent.getContent().replace('\n', ' ').trim() : "";
				parentSnippet = raw.length() > PARENT_SNIPPET_PREVIEW_LIMIT
						? raw.substring(0, PARENT_SNIPPET_PREVIEW_LIMIT) + "..."
						: raw;
			}
		}
		return new ChatMessageResponse(
				entity.getId(),
				entity.getWorkspaceId(),
				entity.getSenderId(),
				entity.getSenderName(),
				displayedContent,
				entity.getMessageType() != null ? entity.getMessageType().name() : ChatMessageType.TEXT.name(),
				entity.getLanguage(),
				entity.getParentMessageId(),
				parentSender,
				parentSnippet,
				entity.getClientMessageId(),
				entity.getCreatedAt(),
				entity.getUpdatedAt(),
				entity.isEdited(),
				entity.isDeleted());
	}

	public record CreateMessageOutcome(ChatMessageResponse message, boolean createdNew) {
	}
}
