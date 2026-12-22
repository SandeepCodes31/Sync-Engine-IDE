package com.syncengine.service;

import com.syncengine.dto.response.WorkspacePresenceCollaboratorResponse;
import com.syncengine.dto.response.WorkspacePresenceEventResponse;
import com.syncengine.util.DateTimeUtil;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

@Service
public class WorkspacePresenceService {

	private final Map<String, Map<String, ActiveSession>> sessionsByWorkspace = new ConcurrentHashMap<>();
	private final Map<String, Set<String>> workspacesBySession = new ConcurrentHashMap<>();

	private final ObjectProvider<SimpMessagingTemplate> messagingTemplateProvider;
	private final DateTimeUtil dateTimeUtil;

	public WorkspacePresenceService(
			ObjectProvider<SimpMessagingTemplate> messagingTemplateProvider,
			DateTimeUtil dateTimeUtil) {
		this.messagingTemplateProvider = messagingTemplateProvider;
		this.dateTimeUtil = dateTimeUtil;
	}

	public WorkspacePresenceEventResponse joinWorkspace(
			String workspaceId,
			String sessionId,
			String userId,
			String username) {
		Instant now = dateTimeUtil.nowUtc();
		sessionsByWorkspace
				.computeIfAbsent(workspaceId, ignored -> new ConcurrentHashMap<>())
				.put(sessionId, new ActiveSession(userId, username, now));
		workspacesBySession
				.computeIfAbsent(sessionId, ignored -> ConcurrentHashMap.newKeySet())
				.add(workspaceId);

		return buildPresenceEvent(workspaceId);
	}

	public WorkspacePresenceEventResponse leaveWorkspace(String workspaceId, String sessionId) {
		Map<String, ActiveSession> workspaceSessions = sessionsByWorkspace.get(workspaceId);
		if (workspaceSessions != null) {
			workspaceSessions.remove(sessionId);
			if (workspaceSessions.isEmpty()) {
				sessionsByWorkspace.remove(workspaceId, workspaceSessions);
			}
		}
		Set<String> joinedWorkspaces = workspacesBySession.get(sessionId);
		if (joinedWorkspaces != null) {
			joinedWorkspaces.remove(workspaceId);
			if (joinedWorkspaces.isEmpty()) {
				workspacesBySession.remove(sessionId, joinedWorkspaces);
			}
		}
		return buildPresenceEvent(workspaceId);
	}

	public List<WorkspacePresenceCollaboratorResponse> getCollaborators(String workspaceId) {
		Map<String, ActiveSession> workspaceSessions = sessionsByWorkspace.get(workspaceId);
		if (workspaceSessions == null || workspaceSessions.isEmpty()) {
			return List.of();
		}

		// Deduplicate multiple tabs/sessions belonging to the same user
		Map<String, WorkspacePresenceCollaboratorResponse> deduplicated = new LinkedHashMap<>();
		for (ActiveSession session : workspaceSessions.values()) {
			deduplicated.compute(session.userId(), (ignored, existing) -> {
				if (existing == null || session.joinedAt().isBefore(existing.joinedAt())) {
					return new WorkspacePresenceCollaboratorResponse(
							session.userId(),
							session.username(),
							session.joinedAt());
				}
				return existing;
			});
		}

		List<WorkspacePresenceCollaboratorResponse> collaborators = new ArrayList<>(deduplicated.values());
		collaborators.sort(Comparator
				.comparing(WorkspacePresenceCollaboratorResponse::joinedAt)
				.thenComparing(WorkspacePresenceCollaboratorResponse::username, String.CASE_INSENSITIVE_ORDER));
		return collaborators;
	}

	public WorkspacePresenceEventResponse buildPresenceEvent(String workspaceId) {
		return new WorkspacePresenceEventResponse(
				workspaceId,
				getCollaborators(workspaceId),
				dateTimeUtil.nowUtc());
	}

	public void broadcastPresence(String workspaceId) {
		messagingTemplateProvider.ifAvailable(template -> template.convertAndSend(
				"/topic/workspaces/" + workspaceId + "/presence",
				buildPresenceEvent(workspaceId)));
	}

	@EventListener
	public void handleSessionDisconnect(SessionDisconnectEvent event) {
		StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
		String sessionId = accessor.getSessionId();
		if (sessionId == null) {
			return;
		}
		Set<String> workspaceIds = workspacesBySession.remove(sessionId);
		if (workspaceIds == null || workspaceIds.isEmpty()) {
			return;
		}
		for (String workspaceId : workspaceIds) {
			Map<String, ActiveSession> workspaceSessions = sessionsByWorkspace.get(workspaceId);
			if (workspaceSessions != null && workspaceSessions.remove(sessionId) != null) {
				if (workspaceSessions.isEmpty()) {
					sessionsByWorkspace.remove(workspaceId, workspaceSessions);
				}
				broadcastPresence(workspaceId);
			}
		}
	}

	private record ActiveSession(String userId, String username, Instant joinedAt) {
	}
}
