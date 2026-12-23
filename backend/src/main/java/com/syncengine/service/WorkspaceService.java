package com.syncengine.service;

import com.syncengine.activity.service.WorkspaceActivityService;
import com.syncengine.chat.service.ChatService;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService;
import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.dto.request.AddWorkspaceMemberRequest;
import com.syncengine.dto.request.CreateFileRequest;
import com.syncengine.dto.request.CreateWorkspaceRequest;
import com.syncengine.dto.request.UpdateMemberRoleRequest;
import com.syncengine.dto.request.UpdateWorkspaceRequest;
import com.syncengine.dto.response.SharedWorkspaceSummaryResponse;
import com.syncengine.dto.response.SharedWorkspacesOverviewResponse;
import com.syncengine.dto.response.SharedWorkspacesOverviewResponse.SummaryStats;
import com.syncengine.dto.response.WorkspaceMemberResponse;
import com.syncengine.dto.response.WorkspaceResponse;
import com.syncengine.dto.response.WorkspaceSummaryResponse;
import com.syncengine.exception.DuplicateResourceException;
import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.mapper.WorkspaceMapper;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.notification.dto.NotificationResponse;
import com.syncengine.notification.model.NotificationType;
import com.syncengine.notification.service.NotificationService;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.revision.service.DocumentRevisionService;
import com.syncengine.settings.model.UserPreferencesEntity;
import com.syncengine.settings.model.UserPreferencesEntity.WorkspaceDefaultPreferences;
import com.syncengine.settings.service.UserPreferencesService;
import com.syncengine.sharing.model.WorkspaceInvitationEntity;
import com.syncengine.sharing.model.WorkspaceInvitationStatus;
import com.syncengine.sharing.repository.WorkspaceInvitationRepository;
import com.syncengine.sharing.service.SharingRealtimePublisher;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.protocol.WsMessageType;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

@Service
public class WorkspaceService {

	private final WorkspaceRepository workspaceRepository;
	private final WorkspaceFileRepository workspaceFileRepository;
	private final CrdtPersistenceService crdtPersistenceService;
	private final UserService userService;
	private final WorkspaceAuthorizationService authorizationService;
	private final WorkspaceMapper workspaceMapper;
	private final DateTimeUtil dateTimeUtil;
	private ObjectProvider<RgaPersistenceService> rgaPersistenceServiceProvider;
	private ObjectProvider<DocumentRevisionService> documentRevisionServiceProvider;
	private ObjectProvider<DocumentCollaborationManager> documentCollaborationManagerProvider;
	private ObjectProvider<ChatService> chatServiceProvider;
	private ObjectProvider<NotificationService> notificationServiceProvider;
	private ObjectProvider<SharingRealtimePublisher> sharingRealtimePublisherProvider;
	private ObjectProvider<WorkspaceInvitationRepository> invitationRepositoryProvider;
	private ObjectProvider<WorkspaceActivityService> activityServiceProvider;
	private ObjectProvider<UserPreferencesService> preferencesServiceProvider;
	private ObjectProvider<WorkspaceFileService> workspaceFileServiceProvider;

	public WorkspaceService(
			WorkspaceRepository workspaceRepository,
			WorkspaceFileRepository workspaceFileRepository,
			CrdtPersistenceService crdtPersistenceService,
			UserService userService,
			WorkspaceAuthorizationService authorizationService,
			WorkspaceMapper workspaceMapper,
			DateTimeUtil dateTimeUtil) {
		this.workspaceRepository = workspaceRepository;
		this.workspaceFileRepository = workspaceFileRepository;
		this.crdtPersistenceService = crdtPersistenceService;
		this.userService = userService;
		this.authorizationService = authorizationService;
		this.workspaceMapper = workspaceMapper;
		this.dateTimeUtil = dateTimeUtil;
	}

	@Autowired(required = false)
	public void setRgaPersistenceServiceProvider(
			ObjectProvider<RgaPersistenceService> rgaPersistenceServiceProvider) {
		this.rgaPersistenceServiceProvider = rgaPersistenceServiceProvider;
	}

	@Autowired(required = false)
	public void setDocumentRevisionServiceProvider(
			ObjectProvider<DocumentRevisionService> documentRevisionServiceProvider) {
		this.documentRevisionServiceProvider = documentRevisionServiceProvider;
	}

	@Autowired(required = false)
	public void setDocumentCollaborationManagerProvider(
			ObjectProvider<DocumentCollaborationManager> documentCollaborationManagerProvider) {
		this.documentCollaborationManagerProvider = documentCollaborationManagerProvider;
	}

	@Autowired(required = false)
	public void setChatServiceProvider(ObjectProvider<ChatService> chatServiceProvider) {
		this.chatServiceProvider = chatServiceProvider;
	}

	@Autowired(required = false)
	public void setNotificationServiceProvider(ObjectProvider<NotificationService> notificationServiceProvider) {
		this.notificationServiceProvider = notificationServiceProvider;
	}

	@Autowired(required = false)
	public void setSharingRealtimePublisherProvider(ObjectProvider<SharingRealtimePublisher> sharingRealtimePublisherProvider) {
		this.sharingRealtimePublisherProvider = sharingRealtimePublisherProvider;
	}

	@Autowired(required = false)
	public void setInvitationRepositoryProvider(ObjectProvider<WorkspaceInvitationRepository> invitationRepositoryProvider) {
		this.invitationRepositoryProvider = invitationRepositoryProvider;
	}

	@Autowired(required = false)
	public void setActivityServiceProvider(ObjectProvider<WorkspaceActivityService> activityServiceProvider) {
		this.activityServiceProvider = activityServiceProvider;
	}

	@Autowired(required = false)
	public void setPreferencesServiceProvider(ObjectProvider<UserPreferencesService> preferencesServiceProvider) {
		this.preferencesServiceProvider = preferencesServiceProvider;
	}

	@Autowired(required = false)
	public void setWorkspaceFileServiceProvider(ObjectProvider<WorkspaceFileService> workspaceFileServiceProvider) {
		this.workspaceFileServiceProvider = workspaceFileServiceProvider;
	}

	public WorkspaceResponse createWorkspace(String actorUserId, CreateWorkspaceRequest request) {
		User owner = userService.getActiveUserById(actorUserId);
		Instant now = dateTimeUtil.nowUtc();

		WorkspaceMember ownerMember = new WorkspaceMember(
				owner.getId(),
				owner.getUsername(),
				owner.getEmail(),
				WorkspaceRole.OWNER,
				now);

		Workspace workspace = new Workspace(
				request.name(),
				request.description(),
				owner.getId(),
				List.of(ownerMember),
				now,
				now);

		Workspace saved = workspaceRepository.save(workspace);
		maybeCreateStarterFile(saved, owner);
		withActivity(act -> act.recordWorkspaceCreated(saved, owner.getId(), owner.getUsername()));
		return workspaceMapper.toResponse(saved, WorkspaceRole.OWNER);
	}

	public List<WorkspaceSummaryResponse> listUserWorkspaces(String actorUserId) {
		return workspaceRepository.findByMembersUserIdOrderByUpdatedAtDesc(actorUserId).stream()
				.map(workspace -> {
					WorkspaceMember member = authorizationService.requireMember(workspace, actorUserId);
					return workspaceMapper.toSummaryResponse(workspace, member.getRole());
				})
				.toList();
	}

	public SharedWorkspacesOverviewResponse listSharedWorkspaces(
			String actorUserId,
			String rawSearch,
			String rawRoleFilter,
			String rawSort) {
		List<Workspace> memberWorkspaces = workspaceRepository.findByMembersUserIdOrderByUpdatedAtDesc(actorUserId);
		List<Workspace> sharedWorkspaces = memberWorkspaces.stream()
				.filter(ws -> !actorUserId.equals(ws.getOwnerId()))
				.toList();

		Instant now = dateTimeUtil.nowUtc();
		Instant recentCutoff = now.minus(Duration.ofDays(7));
		long pendingInvitationsCount = 0L;
		WorkspaceInvitationRepository invRepo = invitationRepositoryProvider != null
				? invitationRepositoryProvider.getIfAvailable()
				: null;
		if (invRepo != null) {
			pendingInvitationsCount = invRepo.countByInviteeUserIdAndStatus(
					actorUserId, WorkspaceInvitationStatus.PENDING);
		}

		if (sharedWorkspaces.isEmpty()) {
			return new SharedWorkspacesOverviewResponse(
					List.of(),
					new SummaryStats(0, 0, pendingInvitationsCount, 0, 0));
		}

		// Batched single query for file counts & detected languages across shared workspaces (zero N+1)
		List<String> sharedIds = sharedWorkspaces.stream().map(Workspace::getId).toList();
		Map<String, Integer> fileCountsByWs = new HashMap<>();
		Map<String, Set<String>> languagesByWs = new HashMap<>();
		for (WorkspaceFile item : workspaceFileRepository.findByWorkspaceIdInOrderByUpdatedAtDesc(sharedIds)) {
			if (item.getType() != WorkspaceFileType.FILE) {
				continue;
			}
			fileCountsByWs.merge(item.getWorkspaceId(), 1, Integer::sum);
			if (item.getLanguage() != null && !item.getLanguage().isBlank() && !"plaintext".equals(item.getLanguage())) {
				languagesByWs
						.computeIfAbsent(item.getWorkspaceId(), ignored -> new LinkedHashSet<>())
						.add(item.getLanguage());
			}
		}

		List<SharedWorkspaceSummaryResponse> allMapped = sharedWorkspaces.stream()
				.map(ws -> {
					WorkspaceMember currentMember = authorizationService.requireMember(ws, actorUserId);
					String ownerName = ws.findMemberByUserId(ws.getOwnerId())
							.map(WorkspaceMember::getUsername)
							.orElse("owner");
					Instant sharedAt = currentMember.getJoinedAt() != null
							? currentMember.getJoinedAt()
							: ws.getCreatedAt();
					List<String> langs = languagesByWs.getOrDefault(ws.getId(), Set.of())
							.stream()
							.limit(4)
							.toList();
					return new SharedWorkspaceSummaryResponse(
							ws.getId(),
							ws.getName(),
							ws.getDescription(),
							ws.getOwnerId(),
							ownerName,
							initials(ownerName),
							currentMember.getRole(),
							ws.getMembers().size(),
							fileCountsByWs.getOrDefault(ws.getId(), 0),
							langs,
							sharedAt,
							ws.getCreatedAt(),
							ws.getUpdatedAt());
				})
				.toList();

		int totalShared = allMapped.size();
		int recentlySharedCount = (int) allMapped.stream()
				.filter(ws -> ws.sharedAt() != null && !ws.sharedAt().isBefore(recentCutoff))
				.count();
		int viewerCount = (int) allMapped.stream()
				.filter(ws -> ws.currentUserRole() == WorkspaceRole.VIEWER)
				.count();
		int editableCount = totalShared - viewerCount;

		String normalizedSearch = rawSearch == null ? "" : rawSearch.trim().toLowerCase(Locale.ROOT);
		WorkspaceRole filterRole = parseOptionalRoleFilter(rawRoleFilter);
		Comparator<SharedWorkspaceSummaryResponse> comparator = resolveSharedComparator(rawSort);

		List<SharedWorkspaceSummaryResponse> filtered = allMapped.stream()
				.filter(ws -> filterRole == null || ws.currentUserRole() == filterRole)
				.filter(ws -> normalizedSearch.isEmpty()
						|| matchesIgnoreCase(ws.name(), normalizedSearch)
						|| matchesIgnoreCase(ws.description(), normalizedSearch)
						|| matchesIgnoreCase(ws.ownerUsername(), normalizedSearch))
				.sorted(comparator)
				.toList();

		return new SharedWorkspacesOverviewResponse(
				filtered,
				new SummaryStats(totalShared, recentlySharedCount, pendingInvitationsCount, editableCount, viewerCount));
	}

	public WorkspaceResponse getWorkspaceDetails(String workspaceId, String actorUserId) {
		Workspace workspace = findWorkspaceOrThrow(workspaceId);
		WorkspaceMember member = authorizationService.requireMember(workspace, actorUserId);
		return withMemberPrivacy(workspaceMapper.toResponse(workspace, member.getRole()), actorUserId);
	}

	public WorkspaceResponse updateWorkspace(
			String workspaceId,
			String actorUserId,
			UpdateWorkspaceRequest request) {
		Workspace workspace = findWorkspaceOrThrow(workspaceId);
		WorkspaceMember actor = authorizationService.requireAnyRole(
				workspace, actorUserId, WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

		String previousName = workspace.getName();
		workspace.setName(request.name());
		workspace.setDescription(request.description());
		workspace.setUpdatedAt(dateTimeUtil.nowUtc());

		Workspace saved = workspaceRepository.save(workspace);
		withActivity(act -> act.recordWorkspaceUpdated(saved, previousName, actorUserId, actor.getUsername()));
		List<String> recipientIds = saved.getMembers().stream()
				.map(WorkspaceMember::getUserId)
				.filter(id -> !actorUserId.equals(id))
				.toList();
		if (!recipientIds.isEmpty()) {
			Map<String, Object> payload = new LinkedHashMap<>();
			payload.put("workspaceId", saved.getId());
			payload.put("workspaceName", saved.getName());
			payload.put("actorUserId", actorUserId);
			payload.put("actorUsername", actor.getUsername());
			publishSharingEvent(
					WsMessageType.WORKSPACE_UPDATED,
					DistributedEventType.WORKSPACE_UPDATED,
					saved.getId(),
					actorUserId,
					recipientIds,
					payload);
		}
		return workspaceMapper.toResponse(saved, actor.getRole());
	}

	public WorkspaceMemberResponse addMember(
			String workspaceId,
			String actorUserId,
			AddWorkspaceMemberRequest request) {
		Workspace workspace = findWorkspaceOrThrow(workspaceId);
		WorkspaceMember actor = authorizationService.requireAnyRole(
				workspace, actorUserId, WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

		WorkspaceRole assignedRole = request.role() != null
				? authorizationService.parseAssignableRole(request.role())
				: WorkspaceRole.MEMBER;
		if (assignedRole == WorkspaceRole.ADMIN && actor.getRole() != WorkspaceRole.OWNER) {
			throw new AccessDeniedException("Only the workspace owner can assign ADMIN role");
		}

		User targetUser = resolveDirectMemberTarget(request);
		if (targetUser == null) {
			throw new ResourceNotFoundException("No registered account found. You can invite this person by email.");
		}

		if (workspace.hasMember(targetUser.getId())) {
			throw new DuplicateResourceException("User is already a member of this workspace");
		}

		Instant now = dateTimeUtil.nowUtc();
		WorkspaceMember newMember = new WorkspaceMember(
				targetUser.getId(),
				targetUser.getUsername(),
				targetUser.getEmail(),
				assignedRole,
				now);

		workspace.getMembers().add(newMember);
		workspace.setUpdatedAt(now);
		workspaceRepository.save(workspace);
		authorizationService.evictWorkspace(workspace.getId());
		withActivity(act -> act.recordMemberAdded(workspace, actor.getUserId(), actor.getUsername(), newMember));

		// Auto-resolve any pending invitation for the same workspace & user cleanly
		if (invitationRepositoryProvider != null) {
			invitationRepositoryProvider.ifAvailable(invRepo -> invRepo
					.findFirstByWorkspaceIdAndInviteeUserIdAndStatus(
							workspaceId, targetUser.getId(), WorkspaceInvitationStatus.PENDING)
					.ifPresent(inv -> {
						inv.setStatus(WorkspaceInvitationStatus.ACCEPTED);
						inv.setRespondedAt(now);
						invRepo.save(inv);
					}));
		}

		NotificationResponse notification = createNotification(
				targetUser.getId(),
				NotificationType.WORKSPACE_SHARED,
				"Workspace shared with you",
				"@" + actor.getUsername() + " shared \"" + workspace.getName() + "\" with you as " + assignedRole,
				workspace.getId(),
				workspace.getName(),
				null,
				actor.getUserId(),
				actor.getUsername(),
				assignedRole);

		Map<String, Object> sharedPayload = new LinkedHashMap<>();
		sharedPayload.put("workspaceId", workspace.getId());
		sharedPayload.put("workspaceName", workspace.getName());
		sharedPayload.put("targetUserId", targetUser.getId());
		sharedPayload.put("targetUsername", targetUser.getUsername());
		sharedPayload.put("actorUserId", actor.getUserId());
		sharedPayload.put("actorUsername", actor.getUsername());
		sharedPayload.put("role", assignedRole.name());
		if (notification != null) {
			sharedPayload.put("notification", notification);
		}
		publishSharingEvent(
				WsMessageType.WORKSPACE_SHARED,
				DistributedEventType.WORKSPACE_SHARED,
				workspace.getId(),
				actorUserId,
				List.of(targetUser.getId()),
				sharedPayload);

		List<String> memberIds = workspace.getMembers().stream().map(WorkspaceMember::getUserId).toList();
		if (notificationServiceProvider != null) {
			notificationServiceProvider.ifAvailable(notifService -> {
				for (WorkspaceMember member : workspace.getMembers()) {
					if (member.getUserId().equals(actor.getUserId())
							|| member.getUserId().equals(targetUser.getId())) {
						continue;
					}
					if (member.getRole() == WorkspaceRole.OWNER || member.getRole() == WorkspaceRole.ADMIN) {
						notifService.createAndPublishNotification(
								member.getUserId(),
								NotificationType.WORKSPACE_MEMBER_ADDED,
								"Member added",
								"@" + actor.getUsername() + " added @" + targetUser.getUsername()
										+ " to \"" + workspace.getName() + "\"",
								workspace.getId(),
								workspace.getName(),
								null,
								actor.getUserId(),
								actor.getUsername(),
								assignedRole);
					}
				}
			});
		}
		publishSharingEvent(
				WsMessageType.WORKSPACE_MEMBER_ADDED,
				DistributedEventType.WORKSPACE_MEMBER_ADDED,
				workspace.getId(),
				actorUserId,
				memberIds,
				sharedPayload);

		return workspaceMapper.toMemberResponse(newMember);
	}

	public List<WorkspaceMemberResponse> listMembers(String workspaceId, String actorUserId) {
		Workspace workspace = findWorkspaceOrThrow(workspaceId);
		authorizationService.requireMember(workspace, actorUserId);
		List<WorkspaceMemberResponse> raw = workspace.getMembers().stream()
				.map(workspaceMapper::toMemberResponse)
				.toList();
		return sanitizeMemberResponses(raw, actorUserId);
	}

	public void removeMember(String workspaceId, String actorUserId, String targetUserId) {
		Workspace workspace = findWorkspaceOrThrow(workspaceId);
		WorkspaceMember actor = authorizationService.requireAnyRole(
				workspace, actorUserId, WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

		WorkspaceMember target = workspace.findMemberByUserId(targetUserId)
				.orElseThrow(() -> new ResourceNotFoundException("Workspace member not found"));

		authorizationService.validateMemberRemoval(actor, target);

		workspace.getMembers().removeIf(member -> targetUserId.equals(member.getUserId()));
		workspace.setUpdatedAt(dateTimeUtil.nowUtc());
		workspaceRepository.save(workspace);
		authorizationService.evictWorkspace(workspace.getId());
		withActivity(act -> act.recordMemberRemoved(workspace, actor.getUserId(), actor.getUsername(), target));

		if (sharingRealtimePublisherProvider != null) {
			sharingRealtimePublisherProvider.ifAvailable(
					pub -> pub.evictLocalUserFromWorkspace(workspace.getId(), targetUserId));
		}

		NotificationResponse notification = createNotification(
				targetUserId,
				NotificationType.WORKSPACE_MEMBER_REMOVED,
				"Workspace access removed",
				"@" + actor.getUsername() + " removed your access to \"" + workspace.getName() + "\"",
				workspace.getId(),
				workspace.getName(),
				null,
				actor.getUserId(),
				actor.getUsername(),
				target.getRole());

		List<String> notifyIds = new java.util.ArrayList<>(
				workspace.getMembers().stream().map(WorkspaceMember::getUserId).toList());
		notifyIds.add(targetUserId);

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("workspaceId", workspace.getId());
		payload.put("workspaceName", workspace.getName());
		payload.put("targetUserId", targetUserId);
		payload.put("targetUsername", target.getUsername());
		payload.put("actorUserId", actor.getUserId());
		payload.put("actorUsername", actor.getUsername());
		if (notification != null) {
			payload.put("notification", notification);
		}
		publishSharingEvent(
				WsMessageType.WORKSPACE_MEMBER_REMOVED,
				DistributedEventType.WORKSPACE_MEMBER_REMOVED,
				workspace.getId(),
				actorUserId,
				notifyIds,
				payload);
	}

	public WorkspaceMemberResponse updateMemberRole(
			String workspaceId,
			String actorUserId,
			String targetUserId,
			UpdateMemberRoleRequest request) {
		Workspace workspace = findWorkspaceOrThrow(workspaceId);
		WorkspaceMember actor = authorizationService.requireOwner(workspace, actorUserId);

		WorkspaceMember target = workspace.findMemberByUserId(targetUserId)
				.orElseThrow(() -> new ResourceNotFoundException("Workspace member not found"));

		if (target.getRole() == WorkspaceRole.OWNER) {
			throw new IllegalArgumentException("The workspace owner's role cannot be changed");
		}

		WorkspaceRole newRole = authorizationService.parseAssignableRole(request.role());
		WorkspaceRole previousRole = target.getRole();
		target.setRole(newRole);
		workspace.setUpdatedAt(dateTimeUtil.nowUtc());
		workspaceRepository.save(workspace);
		authorizationService.evictWorkspace(workspace.getId());
		withActivity(act -> act.recordMemberRoleChanged(
				workspace, actor.getUserId(), actor.getUsername(), target, previousRole, newRole));

		NotificationResponse notification = createNotification(
				targetUserId,
				NotificationType.WORKSPACE_MEMBER_ROLE_CHANGED,
				"Workspace role updated",
				"@" + actor.getUsername() + " updated your role in \"" + workspace.getName() + "\" to " + newRole,
				workspace.getId(),
				workspace.getName(),
				null,
				actor.getUserId(),
				actor.getUsername(),
				newRole);

		List<String> memberIds = workspace.getMembers().stream().map(WorkspaceMember::getUserId).toList();
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("workspaceId", workspace.getId());
		payload.put("workspaceName", workspace.getName());
		payload.put("targetUserId", targetUserId);
		payload.put("targetUsername", target.getUsername());
		payload.put("actorUserId", actor.getUserId());
		payload.put("actorUsername", actor.getUsername());
		payload.put("role", newRole.name());
		if (notification != null) {
			payload.put("notification", notification);
		}
		publishSharingEvent(
				WsMessageType.WORKSPACE_MEMBER_ROLE_CHANGED,
				DistributedEventType.WORKSPACE_MEMBER_ROLE_CHANGED,
				workspace.getId(),
				actorUserId,
				memberIds,
				payload);

		return workspaceMapper.toMemberResponse(target);
	}

	public void leaveWorkspace(String workspaceId, String actorUserId) {
		Workspace workspace = findWorkspaceOrThrow(workspaceId);
		WorkspaceMember actor = authorizationService.requireMember(workspace, actorUserId);

		if (actor.getRole() == WorkspaceRole.OWNER) {
			throw new IllegalArgumentException(
					"Workspace owner cannot leave the workspace without transferring ownership");
		}

		workspace.getMembers().removeIf(member -> actorUserId.equals(member.getUserId()));
		workspace.setUpdatedAt(dateTimeUtil.nowUtc());
		workspaceRepository.save(workspace);
		authorizationService.evictWorkspace(workspace.getId());
		withActivity(act -> act.recordMemberLeft(workspace, actor));

		if (sharingRealtimePublisherProvider != null) {
			sharingRealtimePublisherProvider.ifAvailable(
					pub -> pub.evictLocalUserFromWorkspace(workspace.getId(), actorUserId));
		}

		NotificationResponse ownerNotif = createNotification(
				workspace.getOwnerId(),
				NotificationType.WORKSPACE_MEMBER_LEFT,
				"Member left workspace",
				"@" + actor.getUsername() + " left \"" + workspace.getName() + "\"",
				workspace.getId(),
				workspace.getName(),
				null,
				actor.getUserId(),
				actor.getUsername(),
				actor.getRole());

		List<String> notifyIds = new java.util.ArrayList<>(
				workspace.getMembers().stream().map(WorkspaceMember::getUserId).toList());
		notifyIds.add(actorUserId);

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("workspaceId", workspace.getId());
		payload.put("workspaceName", workspace.getName());
		payload.put("targetUserId", actorUserId);
		payload.put("actorUserId", actorUserId);
		payload.put("actorUsername", actor.getUsername());
		if (ownerNotif != null) {
			payload.put("notification", ownerNotif);
		}
		publishSharingEvent(
				WsMessageType.WORKSPACE_MEMBER_LEFT,
				DistributedEventType.WORKSPACE_MEMBER_LEFT,
				workspace.getId(),
				actorUserId,
				notifyIds,
				payload);
	}

	public void deleteWorkspace(String workspaceId, String actorUserId) {
		Workspace workspace = findWorkspaceOrThrow(workspaceId);
		WorkspaceMember owner = authorizationService.requireOwner(workspace, actorUserId);
		List<String> previousMemberIds = workspace.getMembers().stream()
				.map(WorkspaceMember::getUserId)
				.toList();

		for (String memberId : previousMemberIds) {
			if (sharingRealtimePublisherProvider != null) {
				sharingRealtimePublisherProvider.ifAvailable(
						pub -> pub.evictLocalUserFromWorkspace(workspace.getId(), memberId));
			}
			if (!actorUserId.equals(memberId)) {
				createNotification(
						memberId,
						NotificationType.WORKSPACE_DELETED,
						"Workspace deleted",
						"@" + owner.getUsername() + " deleted workspace \"" + workspace.getName() + "\"",
						workspace.getId(),
						workspace.getName(),
						null,
						owner.getUserId(),
						owner.getUsername(),
						null);
			}
		}

		crdtPersistenceService.deleteByWorkspaceId(workspace.getId());
		if (rgaPersistenceServiceProvider != null) {
			rgaPersistenceServiceProvider.ifAvailable(rga -> rga.deleteByWorkspaceId(workspace.getId()));
		}
		if (documentRevisionServiceProvider != null) {
			documentRevisionServiceProvider.ifAvailable(rev -> rev.deleteByWorkspaceId(workspace.getId()));
		}
		if (documentCollaborationManagerProvider != null) {
			documentCollaborationManagerProvider.ifAvailable(
					mgr -> mgr.evictWorkspaceSessions(workspace.getId()));
		}
		if (chatServiceProvider != null) {
			chatServiceProvider.ifAvailable(chat -> chat.deleteByWorkspaceId(workspace.getId()));
		}
		if (invitationRepositoryProvider != null) {
			invitationRepositoryProvider.ifAvailable(inv -> inv.deleteByWorkspaceId(workspace.getId()));
		}
		workspaceFileRepository.deleteByWorkspaceId(workspace.getId());
		workspaceRepository.deleteById(workspace.getId());
		authorizationService.evictWorkspace(workspace.getId());
		withActivity(act -> act.recordWorkspaceDeleted(
				workspace.getId(),
				workspace.getName(),
				owner.getUserId(),
				owner.getUsername(),
				previousMemberIds));

		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("workspaceId", workspace.getId());
		payload.put("workspaceName", workspace.getName());
		payload.put("actorUserId", owner.getUserId());
		payload.put("actorUsername", owner.getUsername());
		publishSharingEvent(
				WsMessageType.WORKSPACE_DELETED,
				DistributedEventType.WORKSPACE_DELETED,
				workspace.getId(),
				actorUserId,
				previousMemberIds,
				payload);
	}

	private void withActivity(java.util.function.Consumer<WorkspaceActivityService> consumer) {
		if (activityServiceProvider != null) {
			activityServiceProvider.ifAvailable(consumer);
		}
	}

	private Workspace findWorkspaceOrThrow(String workspaceId) {
		authorizationService.validateWorkspaceId(workspaceId);
		return workspaceRepository.findById(workspaceId)
				.orElseThrow(() -> new ResourceNotFoundException("Workspace was not found"));
	}

	private NotificationResponse createNotification(
			String recipientUserId,
			NotificationType type,
			String title,
			String message,
			String workspaceId,
			String workspaceName,
			String invitationId,
			String actorUserId,
			String actorUsername,
			WorkspaceRole role) {
		NotificationService notifService = notificationServiceProvider != null
				? notificationServiceProvider.getIfAvailable()
				: null;
		if (notifService == null || recipientUserId == null || recipientUserId.equals(actorUserId)) {
			return null;
		}
		return notifService.createNotification(
				recipientUserId,
				type,
				title,
				message,
				workspaceId,
				workspaceName,
				invitationId,
				actorUserId,
				actorUsername,
				role);
	}

	private void publishSharingEvent(
			WsMessageType wsType,
			DistributedEventType distType,
			String workspaceId,
			String actorUserId,
			List<String> recipients,
			Map<String, Object> payload) {
		SharingRealtimePublisher publisher = sharingRealtimePublisherProvider != null
				? sharingRealtimePublisherProvider.getIfAvailable()
				: null;
		if (publisher != null) {
			publisher.publishToUsers(wsType, distType, workspaceId, actorUserId, recipients, payload);
		}
	}

	private static WorkspaceRole parseOptionalRoleFilter(String rawRoleFilter) {
		if (rawRoleFilter == null || rawRoleFilter.isBlank() || "ALL".equalsIgnoreCase(rawRoleFilter.trim())) {
			return null;
		}
		String upper = rawRoleFilter.trim().toUpperCase(Locale.ROOT);
		if ("EDITOR".equals(upper)) {
			return WorkspaceRole.MEMBER;
		}
		try {
			return WorkspaceRole.valueOf(upper);
		} catch (IllegalArgumentException ex) {
			return null;
		}
	}

	private static Comparator<SharedWorkspaceSummaryResponse> resolveSharedComparator(String rawSort) {
		if (rawSort == null || rawSort.isBlank()) {
			return Comparator.comparing(
					SharedWorkspaceSummaryResponse::sharedAt,
					Comparator.nullsLast(Comparator.reverseOrder()));
		}
		return switch (rawSort.trim().toLowerCase(Locale.ROOT)) {
			case "name" -> Comparator.comparing(
					ws -> ws.name() == null ? "" : ws.name().toLowerCase(Locale.ROOT));
			case "recently_updated" -> Comparator.comparing(
					SharedWorkspaceSummaryResponse::updatedAt,
					Comparator.nullsLast(Comparator.reverseOrder()));
			default -> Comparator.comparing(
					SharedWorkspaceSummaryResponse::sharedAt,
					Comparator.nullsLast(Comparator.reverseOrder()));
		};
	}

	private static boolean matchesIgnoreCase(String value, String needleLower) {
		return value != null && value.toLowerCase(Locale.ROOT).contains(needleLower);
	}

	private static String initials(String username) {
		if (username == null || username.isBlank()) {
			return "U";
		}
		String trimmed = username.trim();
		return trimmed.substring(0, Math.min(2, trimmed.length())).toUpperCase(Locale.ROOT);
	}

	private WorkspaceResponse withMemberPrivacy(WorkspaceResponse response, String viewerUserId) {
		List<WorkspaceMemberResponse> sanitized = sanitizeMemberResponses(response.members(), viewerUserId);
		return new WorkspaceResponse(
				response.id(),
				response.name(),
				response.description(),
				response.ownerId(),
				response.currentUserRole(),
				sanitized.size(),
				sanitized,
				response.createdAt(),
				response.updatedAt());
	}

	private List<WorkspaceMemberResponse> sanitizeMemberResponses(
			List<WorkspaceMemberResponse> members,
			String viewerUserId) {
		UserPreferencesService prefs = preferencesServiceProvider != null
				? preferencesServiceProvider.getIfAvailable()
				: null;
		if (prefs == null || members == null || members.isEmpty()) {
			return members;
		}
		List<String> memberIds = members.stream().map(WorkspaceMemberResponse::userId).toList();
		Map<String, UserPreferencesEntity> prefsMap = prefs.getPreferencesMap(memberIds);
		return members.stream()
				.map(member -> {
					if (viewerUserId != null && viewerUserId.equals(member.userId())) {
						return member;
					}
					UserPreferencesEntity targetPrefs = prefsMap.get(member.userId());
					boolean emailVisible = targetPrefs == null || targetPrefs.getPrivacy().isShowEmailInMemberDirectory();
					if (emailVisible) {
						return member;
					}
					return new WorkspaceMemberResponse(
							member.userId(),
							member.username(),
							"Private",
							member.role(),
							member.joinedAt());
				})
				.toList();
	}

	private void maybeCreateStarterFile(Workspace saved, User owner) {
		UserPreferencesService prefs = preferencesServiceProvider != null
				? preferencesServiceProvider.getIfAvailable()
				: null;
		WorkspaceFileService fileService = workspaceFileServiceProvider != null
				? workspaceFileServiceProvider.getIfAvailable()
				: null;
		if (prefs == null || fileService == null) {
			return;
		}
		WorkspaceDefaultPreferences defaults = prefs.getPreferencesOrDefaultsReadOnly(owner.getId()).getWorkspace();
		if (!defaults.isDefaultStarterFileEnabled()) {
			return;
		}
		String lang = defaults.getDefaultLanguage() != null ? defaults.getDefaultLanguage() : "typescript";
		String safeName = saved.getName() != null ? saved.getName().replace("\"", "\\\"") : "Sync Engine";
		String fileName;
		String content;
		switch (lang) {
			case "java" -> {
				fileName = "Main.java";
				content = "public class Main {\n\tpublic static void main(String[] args) {\n\t\tSystem.out.println(\"Hello, " + safeName + "!\");\n\t}\n}\n";
			}
			case "python" -> {
				fileName = "main.py";
				content = "def main():\n    print(\"Hello, " + safeName + "!\")\n\nif __name__ == \"__main__\":\n    main()\n";
			}
			case "cpp" -> {
				fileName = "main.cpp";
				content = "#include <iostream>\n\nint main() {\n    std::cout << \"Hello, " + safeName + "!\" << std::endl;\n    return 0;\n}\n";
			}
			case "javascript" -> {
				fileName = "index.js";
				content = "console.log(\"Hello, " + safeName + "!\");\n";
			}
			case "plaintext" -> {
				fileName = "README.txt";
				content = saved.getName() + "\n";
			}
			default -> {
				fileName = "main.ts";
				content = "export function greet(): string {\n  return \"Hello, " + safeName + "!\";\n}\n";
			}
		}
		fileService.createFile(
				saved.getId(),
				owner.getId(),
				owner.getUsername(),
				new CreateFileRequest(fileName, null, lang, content));
	}

	private User resolveDirectMemberTarget(AddWorkspaceMemberRequest request) {
		if (request.userId() != null) {
			return userService.getActiveUserById(request.userId());
		}
		if (request.identifier() != null) {
			return userService.getActiveUserByIdentifier(request.identifier());
		}
		if (request.email() != null) {
			return userService.getActiveUserByEmail(request.email());
		}
		throw new IllegalArgumentException("User ID, username, or email is required");
	}
}
