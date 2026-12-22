package com.syncengine.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.syncengine.controller.CrdtSyncController;
import com.syncengine.dto.request.CrdtJoinDocumentRequest;
import com.syncengine.dto.request.CrdtSnapshotSaveRequest;
import com.syncengine.dto.request.CrdtSyncReplyRequest;
import com.syncengine.dto.request.CrdtUpdateMessageRequest;
import com.syncengine.dto.response.CrdtProtocolMessageResponse;
import com.syncengine.dto.response.CrdtProtocolMessageType;
import com.syncengine.model.CrdtDocumentMetadata;
import com.syncengine.model.User;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.redis.event.DistributedEventEnvelope;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.router.DistributedEventRouter;
import com.syncengine.redis.service.InstanceIdentityService;
import com.syncengine.security.UserPrincipal;
import com.syncengine.service.CrdtPersistenceService.RecoveryState;
import com.syncengine.util.DateTimeUtil;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.ObjectMapper;

class YjsDistributedAndAuthIntegrationTest {

	private static UserPrincipal principal(String userId, String username) {
		Instant now = Instant.now();
		User user = new User(username, username + "@example.com", "hashed", now, now, true);
		user.setId(userId);
		return new UserPrincipal(user);
	}

	private static WorkspaceFile sampleFile(String wsId, String fileId, String content) {
		WorkspaceFile file = new WorkspaceFile();
		file.setId(fileId);
		file.setWorkspaceId(wsId);
		file.setName("Main.java");
		file.setPath("/Main.java");
		file.setType(WorkspaceFileType.FILE);
		file.setContent(content);
		file.setRevision(1L);
		return file;
	}

	@SuppressWarnings("unchecked")
	private static <T> ObjectProvider<T> providerOf(T instance) {
		ObjectProvider<T> provider = mock(ObjectProvider.class);
		when(provider.getIfAvailable()).thenReturn(instance);
		org.mockito.Mockito.lenient()
				.doAnswer(inv -> {
					((java.util.function.Consumer<T>) inv.getArgument(0)).accept(instance);
					return null;
				})
				.when(provider)
				.ifAvailable(any());
		return provider;
	}

	@Test
	void viewerCannotWriteUpdateSnapshotOrSyncReplyAndDoesNotClaimSeedOwnership() {
		WorkspaceFileService fileService = mock(WorkspaceFileService.class);
		CrdtPersistenceService persistenceService = mock(CrdtPersistenceService.class);
		WorkspaceAuthorizationService authService = mock(WorkspaceAuthorizationService.class);
		DateTimeUtil dateTimeUtil = new DateTimeUtil(Clock.systemUTC());

		String wsId = "675000000000000000000010";
		String fileId = "675000000000000000000020";
		UserPrincipal viewer = principal("viewer-1", "viewer_bob");
		WorkspaceFile file = sampleFile(wsId, fileId, "class Main {}");

		when(fileService.requireAuthorizedFile(wsId, fileId, "viewer-1")).thenReturn(file);
		org.mockito.Mockito.doThrow(new AccessDeniedException("Viewers cannot edit"))
				.when(authService)
				.requireEditorAccess(wsId, "viewer-1");

		Instant now = Instant.now();
		CrdtDocumentMetadata uninitMeta = new CrdtDocumentMetadata(
				wsId + ":" + fileId, wsId, fileId, false, now, now);
		when(persistenceService.loadRecoveryState(wsId, fileId))
				.thenReturn(new RecoveryState(uninitMeta, null, List.of()));

		CrdtSyncService syncService = new CrdtSyncService(fileService, persistenceService, dateTimeUtil);
		syncService.setAuthorizationServiceProvider(providerOf(authService));

		// Viewer join returns transient seedContent WITHOUT claiming initial seed ownership
		var joinResult = syncService.joinDocument(
				wsId, fileId, viewer, new CrdtJoinDocumentRequest("sess-v1", null));
		assertThat(joinResult.syncResponse().requiresSeedFromContent()).isEqualTo("class Main {}");
		verify(persistenceService, never()).claimInitialSeedOwnership(wsId, fileId);

		// Viewer /update returns FORBIDDEN error without persisting
		String payloadB64 = Base64.getEncoder().encodeToString("abc".getBytes(StandardCharsets.UTF_8));
		var updateResult = syncService.handleDocumentUpdate(
				wsId,
				fileId,
				viewer,
				new CrdtUpdateMessageRequest(payloadB64, "upd-v1", "sess-v1"));
		assertThat(updateResult.errorResponse()).isNotNull();
		assertThat(updateResult.errorResponse().errorCode()).isEqualTo("FORBIDDEN");
		assertThat(updateResult.ackResponse()).isNull();
		verify(persistenceService, never()).appendUpdate(any(), any(), any(), any(), any(), any());

		// Viewer /snapshot returns FORBIDDEN error without compacting
		Optional<CrdtProtocolMessageResponse> snapResult = syncService.handleSnapshotSave(
				wsId,
				fileId,
				viewer,
				new CrdtSnapshotSaveRequest(payloadB64, null, 1L, "sess-v1"));
		assertThat(snapResult).isPresent();
		assertThat(snapResult.get().errorCode()).isEqualTo("FORBIDDEN");
		verify(persistenceService, never()).saveSnapshotAndCompact(any(), any(), eq(1L), any(), any(), any());

		// Viewer /sync-reply throws AccessDeniedException
		assertThatThrownBy(() -> syncService.handleSyncReply(
				wsId,
				fileId,
				viewer,
				new CrdtSyncReplyRequest("sess-v1", "sess-target", payloadB64)))
				.isInstanceOf(AccessDeniedException.class);
	}

	@Test
	void distributedYjsEventRoutesAcrossInstancesDeduplicatesAndIgnoresSelfOrigin() {
		SimpMessagingTemplate messagingTemplate = mock(SimpMessagingTemplate.class);
		ObjectMapper objectMapper = new ObjectMapper();
		YjsDistributedRelayService relayService = new YjsDistributedRelayService(messagingTemplate, objectMapper);

		InstanceIdentityService identityService = mock(InstanceIdentityService.class);
		when(identityService.getInstanceId()).thenReturn("instance-b");

		DistributedEventRouter router = new DistributedEventRouter(
				identityService,
				providerOf(null),
				providerOf(null),
				providerOf(null));
		router.setYjsRelayServiceProvider(providerOf(relayService));

		String wsId = "675000000000000000000010";
		String fileId = "675000000000000000000020";
		CrdtProtocolMessageResponse protoMsg = CrdtProtocolMessageResponse.documentUpdate(
				wsId + ":" + fileId,
				wsId,
				fileId,
				"user-1",
				"alice",
				"yjs-alice-1",
				null,
				"upd-remote-1",
				12L,
				"AAEC",
				Instant.now());
		@SuppressWarnings("unchecked")
		Map<String, Object> convertedMsg = objectMapper.convertValue(protoMsg, Map.class);

		// Self-originated event is ignored cleanly
		DistributedEventEnvelope selfEnvelope = new DistributedEventEnvelope(
				"evt-self-1",
				DistributedEventType.YJS_DOCUMENT_EVENT,
				1,
				"instance-b",
				wsId,
				wsId,
				fileId,
				"user-1",
				"yjs-alice-1",
				Instant.now(),
				Map.of("message", convertedMsg));
		assertThat(router.route(selfEnvelope)).isFalse();

		// Remote instance event routes once to STOMP document topic
		DistributedEventEnvelope remoteEnvelope = new DistributedEventEnvelope(
				"evt-remote-1",
				DistributedEventType.YJS_DOCUMENT_EVENT,
				1,
				"instance-a",
				wsId,
				wsId,
				fileId,
				"user-1",
				"yjs-alice-1",
				Instant.now(),
				Map.of("message", convertedMsg));
		assertThat(router.route(remoteEnvelope)).isTrue();
		// Duplicate delivery of same eventId is suppressed
		assertThat(router.route(remoteEnvelope)).isFalse();

		ArgumentCaptor<CrdtProtocolMessageResponse> sentCaptor =
				ArgumentCaptor.forClass(CrdtProtocolMessageResponse.class);
		verify(messagingTemplate, times(1))
				.convertAndSend(eq(CrdtSyncController.documentTopic(wsId, fileId)), sentCaptor.capture());
		assertThat(sentCaptor.getValue().messageType()).isEqualTo(CrdtProtocolMessageType.DOCUMENT_UPDATE);
		assertThat(sentCaptor.getValue().updateId()).isEqualTo("upd-remote-1");
		assertThat(sentCaptor.getValue().sequence()).isEqualTo(12L);
	}
}
