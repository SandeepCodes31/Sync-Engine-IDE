package com.syncengine.controller;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.dto.request.CrdtAwarenessUpdateRequest;
import com.syncengine.dto.request.CrdtJoinDocumentRequest;
import com.syncengine.dto.request.CrdtSnapshotSaveRequest;
import com.syncengine.dto.request.CrdtSyncReplyRequest;
import com.syncengine.dto.request.CrdtUpdateMessageRequest;
import com.syncengine.dto.response.CrdtProtocolMessageResponse;
import com.syncengine.security.StompAuthChannelInterceptor;
import com.syncengine.security.UserPrincipal;
import com.syncengine.service.CrdtPersistenceService;
import com.syncengine.service.CrdtSyncService;
import com.syncengine.service.CrdtSyncService.JoinResult;
import com.syncengine.service.CrdtSyncService.UpdateHandlingResult;
import com.syncengine.service.CrdtSyncService.ValidatedSnapshotPayload;
import com.syncengine.service.CrdtSyncService.ValidatedUpdatePayload;
import com.syncengine.service.YjsAsyncPersistenceCoordinator;
import com.syncengine.service.YjsAsyncPersistenceCoordinator.PendingYjsUpdate;
import com.syncengine.service.YjsDistributedRelayService;
import com.syncengine.util.DateTimeUtil;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.messaging.Message;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Controller;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Controller
public class CrdtSyncController {

	private static final Logger log = LoggerFactory.getLogger(CrdtSyncController.class);
	private static final Pattern CRDT_APP_DEST_PATTERN = Pattern.compile(
			"^/app/workspaces/([a-fA-F0-9]{24})/crdt/([a-fA-F0-9]{24})/(join|update|sync-response|snapshot|awareness)$");

	private final CrdtSyncService crdtSyncService;
	private final SimpMessagingTemplate messagingTemplate;
	private ObjectProvider<YjsDistributedRelayService> distributedRelayProvider;
	private ObjectProvider<SyncPerformanceMetrics> metricsProvider;
	private ObjectProvider<ObjectMapper> objectMapperProvider;
	private ObjectProvider<DateTimeUtil> dateTimeUtilProvider;
	private ObjectProvider<YjsAsyncPersistenceCoordinator> asyncPersistenceProvider;

	public CrdtSyncController(
			CrdtSyncService crdtSyncService,
			SimpMessagingTemplate messagingTemplate) {
		this.crdtSyncService = crdtSyncService;
		this.messagingTemplate = messagingTemplate;
	}

	@Autowired(required = false)
	public void setDistributedRelayProvider(ObjectProvider<YjsDistributedRelayService> distributedRelayProvider) {
		this.distributedRelayProvider = distributedRelayProvider;
	}

	@Autowired(required = false)
	public void setMetricsProvider(ObjectProvider<SyncPerformanceMetrics> metricsProvider) {
		this.metricsProvider = metricsProvider;
	}

	@Autowired(required = false)
	public void setObjectMapperProvider(ObjectProvider<ObjectMapper> objectMapperProvider) {
		this.objectMapperProvider = objectMapperProvider;
	}

	@Autowired(required = false)
	public void setDateTimeUtilProvider(ObjectProvider<DateTimeUtil> dateTimeUtilProvider) {
		this.dateTimeUtilProvider = dateTimeUtilProvider;
	}

	@Autowired(required = false)
	public void setAsyncPersistenceProvider(ObjectProvider<YjsAsyncPersistenceCoordinator> asyncPersistenceProvider) {
		this.asyncPersistenceProvider = asyncPersistenceProvider;
	}

	@MessageMapping("/workspaces/{workspaceId}/crdt/{fileId}/join")
	public void handleJoinDocument(
			@DestinationVariable String workspaceId,
			@DestinationVariable String fileId,
			@Valid @Payload CrdtJoinDocumentRequest request,
			Principal user) {
		long startNanos = System.nanoTime();
		recordWsReceived();
		UserPrincipal principal = StompAuthChannelInterceptor.extractPrincipal(user);
		JoinResult result = crdtSyncService.joinDocument(workspaceId, fileId, principal, request);
		String topic = documentTopic(workspaceId, fileId);

		messagingTemplate.convertAndSend(topic, result.syncResponse());
		recordWsBroadcast();
		if (result.peerSyncRequest() != null) {
			messagingTemplate.convertAndSend(topic, result.peerSyncRequest());
			recordWsBroadcast();
			relayDistributed(result.peerSyncRequest(), principal.getId(), request.clientSessionId());
		}
		if (log.isDebugEnabled()) {
			log.debug(
					"Handled CRDT join workspace={} file={} session={} seq={} updates={} elapsedMs={}",
					workspaceId,
					fileId,
					request.clientSessionId(),
					result.syncResponse().sequence(),
					result.syncResponse().updates() != null ? result.syncResponse().updates().size() : 0,
					(System.nanoTime() - startNanos) / 1_000_000.0);
		}
	}

	@MessageMapping("/workspaces/{workspaceId}/crdt/{fileId}/update")
	public void handleDocumentUpdate(
			@DestinationVariable String workspaceId,
			@DestinationVariable String fileId,
			@Valid @Payload CrdtUpdateMessageRequest request,
			Principal user) {
		long startNanos = System.nanoTime();
		recordWsReceived();
		UserPrincipal principal = StompAuthChannelInterceptor.extractPrincipal(user);
		YjsAsyncPersistenceCoordinator asyncCoordinator = asyncPersistenceProvider != null
				? asyncPersistenceProvider.getIfAvailable()
				: null;
		String topic = documentTopic(workspaceId, fileId);

		if (asyncCoordinator != null) {
			ValidatedUpdatePayload validated =
					crdtSyncService.authorizeAndDecodeUpdate(workspaceId, fileId, principal, request);
			if (validated.errorResponse() != null) {
				messagingTemplate.convertAndSend(topic, validated.errorResponse());
				recordWsBroadcast();
				return;
			}
			asyncCoordinator.enqueueUpdate(new PendingYjsUpdate(
					workspaceId,
					validated.resolvedFileId(),
					principal.getId(),
					principal.getDisplayUsername(),
					request.clientSessionId(),
					request.updateId(),
					request.updatePayloadBase64(),
					validated.decodedBytes(),
					startNanos));
			return;
		}

		UpdateHandlingResult result =
				crdtSyncService.handleDocumentUpdate(workspaceId, fileId, principal, request);

		if (result.errorResponse() != null) {
			messagingTemplate.convertAndSend(topic, result.errorResponse());
			recordWsBroadcast();
			return;
		}
		if (result.ackResponse() != null) {
			messagingTemplate.convertAndSend(topic, result.ackResponse());
			recordWsBroadcast();
		}
		if (result.relayMessage() != null) {
			messagingTemplate.convertAndSend(topic, result.relayMessage());
			recordWsBroadcast();
			relayDistributed(result.relayMessage(), principal.getId(), request.clientSessionId());
		}
		if (log.isDebugEnabled()) {
			log.debug(
					"Handled CRDT update workspace={} file={} session={} updateId={} seq={} totalMs={}",
					workspaceId,
					fileId,
					request.clientSessionId(),
					request.updateId(),
					result.ackResponse() != null ? result.ackResponse().sequence() : null,
					(System.nanoTime() - startNanos) / 1_000_000.0);
		}
	}

	@MessageMapping("/workspaces/{workspaceId}/crdt/{fileId}/sync-response")
	public void handlePeerSyncResponse(
			@DestinationVariable String workspaceId,
			@DestinationVariable String fileId,
			@Valid @Payload CrdtSyncReplyRequest request,
			Principal user) {
		UserPrincipal principal = StompAuthChannelInterceptor.extractPrincipal(user);
		crdtSyncService.handleSyncReply(workspaceId, fileId, principal, request)
				.ifPresent(msg -> {
					messagingTemplate.convertAndSend(documentTopic(workspaceId, fileId), msg);
					relayDistributed(msg, principal.getId(), request.clientSessionId());
				});
	}

	@MessageMapping("/workspaces/{workspaceId}/crdt/{fileId}/snapshot")
	public void handleSnapshotSave(
			@DestinationVariable String workspaceId,
			@DestinationVariable String fileId,
			@Valid @Payload CrdtSnapshotSaveRequest request,
			Principal user) {
		UserPrincipal principal = StompAuthChannelInterceptor.extractPrincipal(user);
		YjsAsyncPersistenceCoordinator asyncCoordinator = asyncPersistenceProvider != null
				? asyncPersistenceProvider.getIfAvailable()
				: null;
		if (asyncCoordinator != null) {
			ValidatedSnapshotPayload validated =
					crdtSyncService.authorizeAndDecodeSnapshot(workspaceId, fileId, principal, request);
			if (validated.errorResponse() != null) {
				messagingTemplate.convertAndSend(
						documentTopic(workspaceId, fileId), validated.errorResponse());
				recordWsBroadcast();
				return;
			}
			asyncCoordinator.enqueueSnapshotSave(
					workspaceId,
					validated.resolvedFileId(),
					request.baseSequence(),
					validated.snapshotBytes(),
					validated.stateVectorBytes(),
					principal.getId(),
					principal.getDisplayUsername(),
					request.clientSessionId());
			return;
		}
		crdtSyncService.handleSnapshotSave(workspaceId, fileId, principal, request)
				.ifPresent(msg -> {
					messagingTemplate.convertAndSend(documentTopic(workspaceId, fileId), msg);
					if (msg.errorCode() == null) {
						relayDistributed(msg, principal.getId(), request.clientSessionId());
					}
				});
	}

	@MessageMapping("/workspaces/{workspaceId}/crdt/{fileId}/awareness")
	public void handleAwarenessUpdate(
			@DestinationVariable String workspaceId,
			@DestinationVariable String fileId,
			@Valid @Payload CrdtAwarenessUpdateRequest request,
			Principal user) {
		UserPrincipal principal = StompAuthChannelInterceptor.extractPrincipal(user);
		crdtSyncService.handleAwarenessUpdate(workspaceId, fileId, principal, request)
				.ifPresent(msg -> {
					messagingTemplate.convertAndSend(documentTopic(workspaceId, fileId), msg);
					recordWsBroadcast();
					relayDistributed(msg, principal.getId(), request.clientSessionId());
				});
	}

	private void relayDistributed(
			com.syncengine.dto.response.CrdtProtocolMessageResponse message,
			String actorUserId,
			String clientSessionId) {
		if (distributedRelayProvider != null) {
			distributedRelayProvider.ifAvailable(
					relay -> relay.publishDistributedOnly(message, actorUserId, clientSessionId));
		}
	}

	@MessageExceptionHandler
	public void handleCrdtMessagingException(Exception ex, Message<?> failedMessage) {
		log.warn("Rejected invalid CRDT WebSocket message: {}", ex.getMessage());
		if (metricsProvider != null) {
			metricsProvider.ifAvailable(SyncPerformanceMetrics::recordPersistenceFailure);
		}
		if (failedMessage == null) {
			return;
		}
		String destination = SimpMessageHeaderAccessor.getDestination(failedMessage.getHeaders());
		if (destination == null) {
			return;
		}
		Matcher matcher = CRDT_APP_DEST_PATTERN.matcher(destination);
		if (!matcher.matches()) {
			return;
		}
		String workspaceId = matcher.group(1);
		String fileId = matcher.group(2);
		String updateId = null;
		String clientSessionId = null;
		ObjectMapper mapper = objectMapperProvider != null ? objectMapperProvider.getIfAvailable() : null;
		if (mapper != null && failedMessage.getPayload() != null) {
			try {
				String rawJson = null;
				Object payload = failedMessage.getPayload();
				if (payload instanceof byte[] bytes) {
					rawJson = new String(bytes, StandardCharsets.UTF_8);
				} else if (payload instanceof String str) {
					rawJson = str;
				}
				if (rawJson != null && !rawJson.isBlank()) {
					JsonNode node = mapper.readTree(rawJson);
					if (node.hasNonNull("updateId")) {
						updateId = node.get("updateId").asString();
					}
					if (node.hasNonNull("clientSessionId")) {
						clientSessionId = node.get("clientSessionId").asString();
					}
				}
			} catch (Exception ignored) {
				// Best-effort correlation extraction only
			}
		}

		String errorCode = "INVALID_MESSAGE";
		String safeMessage = "Invalid CRDT synchronization payload";
		if (ex instanceof AccessDeniedException) {
			errorCode = "FORBIDDEN";
			safeMessage = "Not authorized to modify this collaborative document";
		} else if (ex instanceof DataAccessException) {
			errorCode = "PERSISTENCE_FAILED";
			safeMessage = "Failed to persist CRDT update. Local state retained for retry.";
		} else if (ex.getMessage() != null && !ex.getMessage().isBlank()) {
			safeMessage = ex.getMessage().length() > 180
					? ex.getMessage().substring(0, 180)
					: ex.getMessage();
		}

		DateTimeUtil clock = dateTimeUtilProvider != null ? dateTimeUtilProvider.getIfAvailable() : null;
		CrdtProtocolMessageResponse errMsg = CrdtProtocolMessageResponse.error(
				CrdtPersistenceService.buildDocumentId(workspaceId, fileId),
				workspaceId,
				fileId,
				clientSessionId,
				updateId,
				errorCode,
				safeMessage,
				clock != null ? clock.nowUtc() : java.time.Instant.now());
		messagingTemplate.convertAndSend(documentTopic(workspaceId, fileId), errMsg);
		recordWsBroadcast();
	}

	private void recordWsReceived() {
		if (metricsProvider != null) {
			metricsProvider.ifAvailable(SyncPerformanceMetrics::recordWsMessageReceived);
		}
	}

	private void recordWsBroadcast() {
		if (metricsProvider != null) {
			metricsProvider.ifAvailable(SyncPerformanceMetrics::recordWsBroadcastSent);
		}
	}

	public static String documentTopic(String workspaceId, String fileId) {
		return "/topic/workspaces/" + workspaceId + "/docs/" + fileId;
	}
}
