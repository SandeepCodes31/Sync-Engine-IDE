package com.syncengine.controller;

import com.syncengine.dto.request.CodeSyncMessageRequest;
import com.syncengine.dto.response.WorkspacePresenceEventResponse;
import com.syncengine.security.StompAuthChannelInterceptor;
import com.syncengine.security.UserPrincipal;
import com.syncengine.service.CodeSyncService;
import com.syncengine.service.WorkspaceAuthorizationService;
import com.syncengine.service.WorkspacePresenceService;
import jakarta.validation.Valid;
import java.security.Principal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;

@Controller
public class WorkspaceCollaborationController {

	private static final Logger log = LoggerFactory.getLogger(WorkspaceCollaborationController.class);

	private final CodeSyncService codeSyncService;
	private final WorkspacePresenceService presenceService;
	private final WorkspaceAuthorizationService authorizationService;
	private final SimpMessagingTemplate messagingTemplate;

	public WorkspaceCollaborationController(
			CodeSyncService codeSyncService,
			WorkspacePresenceService presenceService,
			WorkspaceAuthorizationService authorizationService,
			SimpMessagingTemplate messagingTemplate) {
		this.codeSyncService = codeSyncService;
		this.presenceService = presenceService;
		this.authorizationService = authorizationService;
		this.messagingTemplate = messagingTemplate;
	}

	@MessageMapping("/workspaces/{workspaceId}/sync")
	public void handleCodeSync(
			@DestinationVariable String workspaceId,
			@Valid @Payload CodeSyncMessageRequest request,
			Principal user) {
		UserPrincipal principal = StompAuthChannelInterceptor.extractPrincipal(user);
		codeSyncService.processSyncUpdate(workspaceId, principal, request)
				.ifPresent(event -> messagingTemplate.convertAndSend(
						"/topic/workspaces/" + workspaceId + "/sync",
						event));
	}

	@MessageMapping("/workspaces/{workspaceId}/presence/join")
	public void handlePresenceJoin(
			@DestinationVariable String workspaceId,
			@Header("simpSessionId") String sessionId,
			Principal user) {
		UserPrincipal principal = StompAuthChannelInterceptor.extractPrincipal(user);
		authorizationService.requireWorkspaceMember(workspaceId, principal.getId());
		WorkspacePresenceEventResponse event = presenceService.joinWorkspace(
				workspaceId,
				sessionId,
				principal.getId(),
				principal.getDisplayUsername());
		messagingTemplate.convertAndSend(
				"/topic/workspaces/" + workspaceId + "/presence",
				event);
	}

	@MessageMapping("/workspaces/{workspaceId}/presence/leave")
	public void handlePresenceLeave(
			@DestinationVariable String workspaceId,
			@Header("simpSessionId") String sessionId,
			Principal user) {
		UserPrincipal principal = StompAuthChannelInterceptor.extractPrincipal(user);
		authorizationService.requireWorkspaceMember(workspaceId, principal.getId());
		WorkspacePresenceEventResponse event = presenceService.leaveWorkspace(workspaceId, sessionId);
		messagingTemplate.convertAndSend(
				"/topic/workspaces/" + workspaceId + "/presence",
				event);
	}

	@MessageExceptionHandler
	public void handleMessagingException(Exception ex) {
		log.warn("Rejected invalid WebSocket collaboration message: {}", ex.getMessage());
	}
}
