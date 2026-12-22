package com.syncengine.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.syncengine.dto.request.CodeSyncMessageRequest;
import com.syncengine.dto.response.CodeSyncEventResponse;
import com.syncengine.dto.response.WorkspacePresenceEventResponse;
import com.syncengine.model.User;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.security.UserPrincipal;
import com.syncengine.util.DateTimeUtil;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

class CodeSyncAndPresenceServiceTest {

	private WorkspaceFileService workspaceFileService;
	private CodeSyncService codeSyncService;
	private DateTimeUtil dateTimeUtil;

	@BeforeEach
	void setUp() {
		workspaceFileService = mock(WorkspaceFileService.class);
		dateTimeUtil = new DateTimeUtil(Clock.systemUTC());
		codeSyncService = new CodeSyncService(workspaceFileService, dateTimeUtil);
	}

	@Test
	void syncAdvancesRevisionDeduplicatesAndRejectsStaleCrossSessionUpdates() {
		String workspaceId = "ws-1";
		String fileId = "file-1";
		WorkspaceFile file = new WorkspaceFile(
				workspaceId,
				"App.tsx",
				"/App.tsx",
				null,
				WorkspaceFileType.FILE,
				"typescript",
				"const a = 1;",
				0L,
				"user-1",
				"user-1",
				Instant.now(),
				Instant.now());
		file.setId(fileId);

		User user1 = new User("alice", "alice@example.com", "h", Instant.now(), Instant.now(), true);
		user1.setId("user-1");
		UserPrincipal principal1 = new UserPrincipal(user1);

		User user2 = new User("bob", "bob@example.com", "h", Instant.now(), Instant.now(), true);
		user2.setId("user-2");
		UserPrincipal principal2 = new UserPrincipal(user2);

		when(workspaceFileService.requireAuthorizedFile(workspaceId, fileId, "user-1")).thenReturn(file);
		when(workspaceFileService.requireAuthorizedFile(workspaceId, fileId, "user-2")).thenReturn(file);

		// First sync accepted (rev 0 -> 1)
		Optional<CodeSyncEventResponse> first = codeSyncService.processSyncUpdate(
				workspaceId,
				principal1,
				new CodeSyncMessageRequest(fileId, "const a = 2;", 0L, "tab-a"));
		assertThat(first).isPresent();
		assertThat(first.get().revision()).isEqualTo(1L);
		assertThat(first.get().senderUsername()).isEqualTo("alice");

		// Identical content deduplicated
		Optional<CodeSyncEventResponse> dup = codeSyncService.processSyncUpdate(
				workspaceId,
				principal1,
				new CodeSyncMessageRequest(fileId, "const a = 2;", 1L, "tab-a"));
		assertThat(dup).isEmpty();

		// Stale update from another session rejected
		Optional<CodeSyncEventResponse> stale = codeSyncService.processSyncUpdate(
				workspaceId,
				principal2,
				new CodeSyncMessageRequest(fileId, "const stale = 99;", 0L, "tab-b"));
		assertThat(stale).isEmpty();

		// Up-to-date update from second session accepted (rev 1 -> 2)
		Optional<CodeSyncEventResponse> second = codeSyncService.processSyncUpdate(
				workspaceId,
				principal2,
				new CodeSyncMessageRequest(fileId, "const a = 3;", 1L, "tab-b"));
		assertThat(second).isPresent();
		assertThat(second.get().revision()).isEqualTo(2L);
	}

	@Test
	@SuppressWarnings("unchecked")
	void presenceDeduplicatesMultiTabSessionsAndCleansUpOnDisconnect() {
		SimpMessagingTemplate template = mock(SimpMessagingTemplate.class);
		ObjectProvider<SimpMessagingTemplate> provider = mock(ObjectProvider.class);
		org.mockito.Mockito.doAnswer(inv -> {
			java.util.function.Consumer<SimpMessagingTemplate> consumer = inv.getArgument(0);
			consumer.accept(template);
			return null;
		}).when(provider).ifAvailable(org.mockito.ArgumentMatchers.any());

		WorkspacePresenceService presenceService = new WorkspacePresenceService(provider, dateTimeUtil);

		presenceService.joinWorkspace("ws-1", "sess-a1", "user-1", "alice");
		presenceService.joinWorkspace("ws-1", "sess-a2", "user-1", "alice");
		WorkspacePresenceEventResponse event =
				presenceService.joinWorkspace("ws-1", "sess-b1", "user-2", "bob");

		assertThat(event.collaborators()).hasSize(2);

		// Closing one tab for alice keeps alice present
		StompHeaderAccessor discAccessor = StompHeaderAccessor.create(StompCommand.DISCONNECT);
		discAccessor.setSessionId("sess-a1");
		presenceService.handleSessionDisconnect(new SessionDisconnectEvent(
				this,
				MessageBuilder.createMessage(new byte[0], discAccessor.getMessageHeaders()),
				"sess-a1",
				CloseStatus.NORMAL));

		assertThat(presenceService.getCollaborators("ws-1")).hasSize(2);
		verify(template).convertAndSend(
				eq("/topic/workspaces/ws-1/presence"),
				org.mockito.ArgumentMatchers.any(WorkspacePresenceEventResponse.class));

		// Closing second tab removes alice cleanly
		StompHeaderAccessor discAccessor2 = StompHeaderAccessor.create(StompCommand.DISCONNECT);
		discAccessor2.setSessionId("sess-a2");
		presenceService.handleSessionDisconnect(new SessionDisconnectEvent(
				this,
				MessageBuilder.createMessage(new byte[0], discAccessor2.getMessageHeaders()),
				"sess-a2",
				CloseStatus.NORMAL));

		assertThat(presenceService.getCollaborators("ws-1"))
				.extracting("username")
				.containsExactly("bob");
	}
}
