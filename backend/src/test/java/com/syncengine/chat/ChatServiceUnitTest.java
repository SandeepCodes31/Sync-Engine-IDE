package com.syncengine.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import com.syncengine.chat.service.ChatRealtimeBroadcaster;
import com.syncengine.chat.service.ChatService;
import com.syncengine.chat.service.ChatService.CreateMessageOutcome;
import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.repository.UserRepository;
import com.syncengine.service.WorkspaceAuthorizationService;
import com.syncengine.util.DateTimeUtil;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.security.access.AccessDeniedException;

/**
 * Unit tests verifying Phase 17 ChatService validation, authorization, idempotency,
 * rate limiting, cursor pagination, soft deletion, code snippet preservation, and
 * monotonic read-position tracking.
 */
class ChatServiceUnitTest {

	private static final String WORKSPACE_ID = "67a000000000000000000001";
	private static final String OWNER_ID = "user-owner";
	private static final String ADMIN_ID = "user-admin";
	private static final String MEMBER_ID = "user-member";
	private static final String OTHER_ID = "user-other";
	private static final String MSG_ID_1 = "67a000000000000000000101";
	private static final String MSG_ID_2 = "67a000000000000000000102";
	private static final String MSG_ID_3 = "67a000000000000000000103";

	private ChatMessageRepository messageRepository;
	private ChatReadPositionRepository readPositionRepository;
	private WorkspaceAuthorizationService authorizationService;
	private UserRepository userRepository;
	private MongoTemplate mongoTemplate;
	private ChatRealtimeBroadcaster broadcaster;
	private DateTimeUtil dateTimeUtil;
	private Workspace workspace;
	private ChatService chatService;

	private Instant currentTime;

	@BeforeEach
	void setUp() {
		messageRepository = mock(ChatMessageRepository.class);
		readPositionRepository = mock(ChatReadPositionRepository.class);
		authorizationService = mock(WorkspaceAuthorizationService.class);
		userRepository = mock(UserRepository.class);
		mongoTemplate = mock(MongoTemplate.class);
		broadcaster = mock(ChatRealtimeBroadcaster.class);
		dateTimeUtil = mock(DateTimeUtil.class);

		currentTime = Instant.parse("2026-12-01T10:00:00Z");
		when(dateTimeUtil.nowUtc()).thenAnswer(inv -> currentTime);

		workspace = mock(Workspace.class);
		WorkspaceMember ownerMember = new WorkspaceMember(
				OWNER_ID, "OwnerUser", "owner@example.com", WorkspaceRole.OWNER, currentTime);
		WorkspaceMember adminMember = new WorkspaceMember(
				ADMIN_ID, "AdminUser", "admin@example.com", WorkspaceRole.ADMIN, currentTime);
		WorkspaceMember regularMember = new WorkspaceMember(
				MEMBER_ID, "AliceDev", "alice@example.com", WorkspaceRole.MEMBER, currentTime);
		WorkspaceMember otherMember = new WorkspaceMember(
				OTHER_ID, "BobDev", "bob@example.com", WorkspaceRole.MEMBER, currentTime);

		when(workspace.findMemberByUserId(OWNER_ID)).thenReturn(Optional.of(ownerMember));
		when(workspace.findMemberByUserId(ADMIN_ID)).thenReturn(Optional.of(adminMember));
		when(workspace.findMemberByUserId(MEMBER_ID)).thenReturn(Optional.of(regularMember));
		when(workspace.findMemberByUserId(OTHER_ID)).thenReturn(Optional.of(otherMember));

		when(authorizationService.requireWorkspaceMember(eq(WORKSPACE_ID), anyString()))
				.thenReturn(workspace);
		when(authorizationService.requireMember(workspace, OWNER_ID)).thenReturn(ownerMember);
		when(authorizationService.requireMember(workspace, ADMIN_ID)).thenReturn(adminMember);
		when(authorizationService.requireMember(workspace, MEMBER_ID)).thenReturn(regularMember);
		when(authorizationService.requireMember(workspace, OTHER_ID)).thenReturn(otherMember);

		when(readPositionRepository.findByWorkspaceIdAndUserId(anyString(), anyString()))
				.thenReturn(Optional.empty());
		when(readPositionRepository.save(any(ChatReadPositionEntity.class)))
				.thenAnswer(inv -> inv.getArgument(0));
		when(messageRepository.save(any(ChatMessageEntity.class))).thenAnswer(inv -> {
			ChatMessageEntity entity = inv.getArgument(0);
			if (entity.getId() == null) {
				entity.setId(MSG_ID_1);
			}
			return entity;
		});

		chatService = new ChatService(
				messageRepository,
				readPositionRepository,
				authorizationService,
				userRepository,
				mongoTemplate,
				broadcaster,
				dateTimeUtil,
				3,
				10);
	}

	@Test
	void createTextMessageResolvesMemberNameSanitizesNullAndUpdatesReadWatermark() {
		when(messageRepository.findByWorkspaceIdAndSenderIdAndClientMessageId(
				WORKSPACE_ID, MEMBER_ID, "c-1")).thenReturn(Optional.empty());

		CreateMessageOutcome outcome = chatService.createMessage(
				WORKSPACE_ID,
				MEMBER_ID,
				new CreateChatMessageRequest("  Hello\u0000 Sync Team!  ", "TEXT", null, null, "c-1"),
				"conn-1",
				true);

		assertThat(outcome.createdNew()).isTrue();
		ChatMessageResponse resp = outcome.message();
		assertThat(resp.senderId()).isEqualTo(MEMBER_ID);
		assertThat(resp.senderName()).isEqualTo("AliceDev");
		assertThat(resp.content()).isEqualTo("Hello Sync Team!");
		assertThat(resp.messageType()).isEqualTo("TEXT");
		assertThat(resp.language()).isNull();
		assertThat(resp.edited()).isFalse();
		assertThat(resp.deleted()).isFalse();

		verify(readPositionRepository).save(any(ChatReadPositionEntity.class));
		verify(broadcaster).publishMessageCreated(WORKSPACE_ID, resp, "conn-1");
	}

	@Test
	void createCodeSnippetNormalizesLanguageAliasesAndPreservesIndentation() {
		when(messageRepository.findByWorkspaceIdAndSenderIdAndClientMessageId(any(), any(), any()))
				.thenReturn(Optional.empty());

		String indentedCpp = "  int main() {\n      return 0;\n  }\n";
		CreateMessageOutcome outcome = chatService.createMessage(
				WORKSPACE_ID,
				MEMBER_ID,
				new CreateChatMessageRequest(indentedCpp, "CODE_SNIPPET", "C++", null, "c-cpp"),
				null,
				false);

		assertThat(outcome.createdNew()).isTrue();
		assertThat(outcome.message().messageType()).isEqualTo("CODE_SNIPPET");
		assertThat(outcome.message().language()).isEqualTo("cpp");
		assertThat(outcome.message().content()).isEqualTo(indentedCpp);
		verify(broadcaster, never()).publishMessageCreated(any(), any(), any());
	}

	@Test
	void createMessageValidatesLengthLanguageTypeAndParentBounds() {
		String oversizedText = "x".repeat(ChatService.MAX_TEXT_LENGTH + 1);
		assertThatThrownBy(() -> chatService.createMessage(
				WORKSPACE_ID,
				MEMBER_ID,
				new CreateChatMessageRequest(oversizedText, "TEXT", null, null, "c-over"),
				null,
				false))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("4000");

		String oversizedSnippet = "y".repeat(ChatService.MAX_CODE_SNIPPET_LENGTH + 1);
		assertThatThrownBy(() -> chatService.createMessage(
				WORKSPACE_ID,
				MEMBER_ID,
				new CreateChatMessageRequest(oversizedSnippet, "CODE_SNIPPET", "java", null, "c-code-over"),
				null,
				false))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("16000");

		assertThatThrownBy(() -> chatService.createMessage(
				WORKSPACE_ID,
				MEMBER_ID,
				new CreateChatMessageRequest("   ", "TEXT", null, null, "c-blank"),
				null,
				false))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("empty");

		assertThatThrownBy(() -> chatService.createMessage(
				WORKSPACE_ID,
				MEMBER_ID,
				new CreateChatMessageRequest("code", "CODE_SNIPPET", "ruby", null, "c-lang"),
				null,
				false))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Unsupported code snippet language");

		assertThatThrownBy(() -> chatService.createMessage(
				WORKSPACE_ID,
				MEMBER_ID,
				new CreateChatMessageRequest("hi", "BINARY_BLOB", null, null, "c-type"),
				null,
				false))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Unsupported chat message type");

		when(messageRepository.findByIdAndWorkspaceId(MSG_ID_2, WORKSPACE_ID))
				.thenReturn(Optional.empty());
		assertThatThrownBy(() -> chatService.createMessage(
				WORKSPACE_ID,
				MEMBER_ID,
				new CreateChatMessageRequest("reply", "TEXT", null, MSG_ID_2, "c-reply"),
				null,
				false))
				.isInstanceOf(ResourceNotFoundException.class);
	}

	@Test
	void idempotentClientMessageIdReturnsExistingAndRecoversFromDuplicateKeyRace() {
		ChatMessageEntity existingEntity = entity(
				MSG_ID_1, MEMBER_ID, "AliceDev", "First", ChatMessageType.TEXT, currentTime);
		existingEntity.setClientMessageId("dup-1");

		when(messageRepository.findByWorkspaceIdAndSenderIdAndClientMessageId(
				WORKSPACE_ID, MEMBER_ID, "dup-1"))
				.thenReturn(Optional.of(existingEntity));

		CreateMessageOutcome retry = chatService.createMessage(
				WORKSPACE_ID,
				MEMBER_ID,
				new CreateChatMessageRequest("First", "TEXT", null, null, "dup-1"),
				"conn-1",
				true);

		assertThat(retry.createdNew()).isFalse();
		assertThat(retry.message().id()).isEqualTo(MSG_ID_1);
		verify(messageRepository, never()).save(any());
		verify(broadcaster, never()).publishMessageCreated(any(), any(), any());

		when(messageRepository.findByWorkspaceIdAndSenderIdAndClientMessageId(
				WORKSPACE_ID, MEMBER_ID, "dup-race"))
				.thenReturn(Optional.empty())
				.thenReturn(Optional.of(existingEntity));
		when(messageRepository.save(any(ChatMessageEntity.class)))
				.thenThrow(new DuplicateKeyException("duplicate key"));

		CreateMessageOutcome raced = chatService.createMessage(
				WORKSPACE_ID,
				MEMBER_ID,
				new CreateChatMessageRequest("First", "TEXT", null, null, "dup-race"),
				"conn-1",
				true);

		assertThat(raced.createdNew()).isFalse();
		assertThat(raced.message().id()).isEqualTo(MSG_ID_1);
		verify(broadcaster, never()).publishMessageCreated(any(), any(), any());
	}

	@Test
	void editMessageAllowsOnlyOriginalSenderAndRejectsDeletedMessages() {
		ChatMessageEntity own = entity(
				MSG_ID_1, MEMBER_ID, "AliceDev", "Initial", ChatMessageType.TEXT, currentTime);
		when(messageRepository.findByIdAndWorkspaceId(MSG_ID_1, WORKSPACE_ID))
				.thenReturn(Optional.of(own));

		assertThatThrownBy(() -> chatService.editMessage(
				WORKSPACE_ID, MSG_ID_1, OWNER_ID, new UpdateChatMessageRequest("Admin hijack"), "conn-o"))
				.isInstanceOf(AccessDeniedException.class);

		currentTime = currentTime.plusSeconds(5);
		ChatMessageResponse edited = chatService.editMessage(
				WORKSPACE_ID, MSG_ID_1, MEMBER_ID, new UpdateChatMessageRequest("Revised text"), "conn-m");

		assertThat(edited.content()).isEqualTo("Revised text");
		assertThat(edited.edited()).isTrue();
		assertThat(edited.updatedAt()).isEqualTo(currentTime);
		verify(broadcaster).publishMessageUpdated(WORKSPACE_ID, edited, "conn-m");

		own.setDeleted(true);
		assertThatThrownBy(() -> chatService.editMessage(
				WORKSPACE_ID, MSG_ID_1, MEMBER_ID, new UpdateChatMessageRequest("After delete"), "conn-m"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("Deleted");
	}

	@Test
	void deleteMessageAllowsSenderAdminOrOwnerAndBlocksOtherMember() {
		ChatMessageEntity memberMsg = entity(
				MSG_ID_1, MEMBER_ID, "AliceDev", "Secret draft", ChatMessageType.TEXT, currentTime);
		when(messageRepository.findByIdAndWorkspaceId(MSG_ID_1, WORKSPACE_ID))
				.thenReturn(Optional.of(memberMsg));

		assertThatThrownBy(() -> chatService.deleteMessage(WORKSPACE_ID, MSG_ID_1, OTHER_ID, "conn-other"))
				.isInstanceOf(AccessDeniedException.class);

		ChatMessageResponse deletedByAdmin = chatService.deleteMessage(
				WORKSPACE_ID, MSG_ID_1, ADMIN_ID, "conn-admin");
		assertThat(deletedByAdmin.deleted()).isTrue();
		assertThat(deletedByAdmin.content()).isEqualTo("This message was deleted");

		ArgumentCaptor<ChatMessageEntity> savedCaptor = ArgumentCaptor.forClass(ChatMessageEntity.class);
		verify(messageRepository).save(savedCaptor.capture());
		assertThat(savedCaptor.getValue().getContent()).isEmpty();
		assertThat(savedCaptor.getValue().getDeletedByUserId()).isEqualTo(ADMIN_ID);
		verify(broadcaster).publishMessageDeleted(WORKSPACE_ID, deletedByAdmin, ADMIN_ID, "conn-admin");

		// Calling delete again on an already soft-deleted message is an idempotent no-op
		ChatMessageResponse idempotentDelete = chatService.deleteMessage(
				WORKSPACE_ID, MSG_ID_1, OWNER_ID, "conn-owner");
		assertThat(idempotentDelete.deleted()).isTrue();
		verify(messageRepository).save(any());
	}

	@Test
	void getMessagesReturnsChronologicalSliceWithCursorAndDeletedParentPlaceholder() {
		Instant t1 = Instant.parse("2026-12-01T10:00:01Z");
		Instant t2 = Instant.parse("2026-12-01T10:00:02Z");
		Instant t3 = Instant.parse("2026-12-01T10:00:03Z");

		ChatMessageEntity deletedParent = entity(
				MSG_ID_1, MEMBER_ID, "AliceDev", "", ChatMessageType.TEXT, t1);
		deletedParent.setDeleted(true);

		ChatMessageEntity m2 = entity(
				MSG_ID_2, OTHER_ID, "BobDev", "Reply to deleted", ChatMessageType.TEXT, t2);
		m2.setParentMessageId(MSG_ID_1);
		ChatMessageEntity m3 = entity(
				MSG_ID_3, OWNER_ID, "OwnerUser", "Latest message", ChatMessageType.TEXT, t3);

		// MongoTemplate query sorts newest-first and fetches limit + 1 (2 + 1 = 3)
		when(mongoTemplate.find(any(Query.class), eq(ChatMessageEntity.class)))
				.thenReturn(List.of(m3, m2, deletedParent));
		when(messageRepository.findAllById(any()))
				.thenReturn(List.of(deletedParent));

		ChatHistoryResponse history = chatService.getMessages(WORKSPACE_ID, OTHER_ID, null, null, 2);

		assertThat(history.hasMore()).isTrue();
		assertThat(history.messages()).hasSize(2);
		assertThat(history.messages().get(0).id()).isEqualTo(MSG_ID_2);
		assertThat(history.messages().get(0).parentPreviewSender()).isEqualTo("AliceDev");
		assertThat(history.messages().get(0).parentPreviewSnippet()).isEqualTo("This message was deleted");
		assertThat(history.messages().get(1).id()).isEqualTo(MSG_ID_3);
		assertThat(history.nextCursorMessageId()).isEqualTo(MSG_ID_2);
		assertThat(history.nextCursorCreatedAt()).isEqualTo(t2);
	}

	@Test
	void rateLimitEnforcesMaxMessagesPerWindowAndResetsAfterWindowExpires() {
		when(messageRepository.findByWorkspaceIdAndSenderIdAndClientMessageId(any(), any(), any()))
				.thenReturn(Optional.empty());

		for (int i = 0; i < 3; i++) {
			chatService.createMessage(
					WORKSPACE_ID,
					MEMBER_ID,
					new CreateChatMessageRequest("msg " + i, "TEXT", null, null, "rl-" + i),
					null,
					false);
		}

		assertThatThrownBy(() -> chatService.createMessage(
				WORKSPACE_ID,
				MEMBER_ID,
				new CreateChatMessageRequest("msg 3", "TEXT", null, null, "rl-3"),
				null,
				false))
				.isInstanceOf(ChatRateLimitException.class)
				.hasMessageContaining("rate limit");

		currentTime = currentTime.plusSeconds(11);
		CreateMessageOutcome afterWindow = chatService.createMessage(
				WORKSPACE_ID,
				MEMBER_ID,
				new CreateChatMessageRequest("msg 4", "TEXT", null, null, "rl-4"),
				null,
				false);
		assertThat(afterWindow.createdNew()).isTrue();
	}

	@Test
	void markAsReadIsMonotonicAndComputesUnreadCountCorrectly() {
		Instant tOld = Instant.parse("2026-12-01T10:00:05Z");
		Instant tNew = Instant.parse("2026-12-01T10:00:20Z");
		Instant tOlder = Instant.parse("2026-12-01T10:00:01Z");

		ChatReadPositionEntity currentPos = new ChatReadPositionEntity(
				WORKSPACE_ID + ":" + MEMBER_ID, WORKSPACE_ID, MEMBER_ID, MSG_ID_1, tOld, tOld);
		when(readPositionRepository.findByWorkspaceIdAndUserId(WORKSPACE_ID, MEMBER_ID))
				.thenReturn(Optional.of(currentPos));

		ChatMessageEntity olderMsg = entity(
				MSG_ID_3, OTHER_ID, "BobDev", "Older", ChatMessageType.TEXT, tOlder);
		when(messageRepository.findByIdAndWorkspaceId(MSG_ID_3, WORKSPACE_ID))
				.thenReturn(Optional.of(olderMsg));
		when(messageRepository.countByWorkspaceIdAndCreatedAtGreaterThanAndSenderIdNotAndDeletedFalse(
				WORKSPACE_ID, tOld, MEMBER_ID)).thenReturn(2L);

		ChatUnreadSummaryResponse noRegress = chatService.markAsRead(
				WORKSPACE_ID, MEMBER_ID, MSG_ID_3, "conn-1", true);
		assertThat(noRegress.lastReadMessageId()).isEqualTo(MSG_ID_1);
		assertThat(noRegress.unreadCount()).isEqualTo(2L);
		verify(readPositionRepository, never()).save(any());

		ChatMessageEntity newerMsg = entity(
				MSG_ID_2, OTHER_ID, "BobDev", "Newer", ChatMessageType.TEXT, tNew);
		when(messageRepository.findByIdAndWorkspaceId(MSG_ID_2, WORKSPACE_ID))
				.thenReturn(Optional.of(newerMsg));
		when(messageRepository.countByWorkspaceIdAndCreatedAtGreaterThanAndSenderIdNotAndDeletedFalse(
				WORKSPACE_ID, tNew, MEMBER_ID)).thenReturn(0L);

		ChatUnreadSummaryResponse advanced = chatService.markAsRead(
				WORKSPACE_ID, MEMBER_ID, MSG_ID_2, "conn-1", true);
		assertThat(advanced.lastReadMessageId()).isEqualTo(MSG_ID_2);
		assertThat(advanced.unreadCount()).isZero();
		verify(readPositionRepository).save(currentPos);
		verify(broadcaster).publishReadReceipt(WORKSPACE_ID, advanced, MEMBER_ID, "conn-1");
	}

	private static ChatMessageEntity entity(
			String id,
			String senderId,
			String senderName,
			String content,
			ChatMessageType type,
			Instant createdAt) {
		ChatMessageEntity entity = new ChatMessageEntity(
				WORKSPACE_ID,
				senderId,
				senderName,
				content,
				type,
				type == ChatMessageType.CODE_SNIPPET ? "java" : null,
				null,
				"client-" + id,
				createdAt,
				createdAt);
		entity.setId(id);
		return entity;
	}
}
