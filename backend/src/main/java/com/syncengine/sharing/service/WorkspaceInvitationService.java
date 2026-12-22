package com.syncengine.sharing.service;

import com.syncengine.activity.service.WorkspaceActivityService;
import com.syncengine.exception.DuplicateResourceException;
import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.notification.dto.NotificationResponse;
import com.syncengine.notification.model.NotificationType;
import com.syncengine.notification.service.NotificationService;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.service.UserService;
import com.syncengine.service.WorkspaceAuthorizationService;
import com.syncengine.settings.service.UserPreferencesService;
import com.syncengine.sharing.dto.CreateInvitationRequest;
import com.syncengine.sharing.dto.WorkspaceInvitationResponse;
import com.syncengine.sharing.model.WorkspaceInvitationEntity;
import com.syncengine.sharing.model.WorkspaceInvitationStatus;
import com.syncengine.sharing.repository.WorkspaceInvitationRepository;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.protocol.WsMessageType;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Manages workspace collaboration invitations with strict authorization, idempotent
 * acceptance/rejection transitions, expiration checks, and real-time event fan-out.
 */
@Service
public class WorkspaceInvitationService {

	private static final Duration INVITATION_TTL = Duration.ofDays(14);

	private final WorkspaceInvitationRepository invitationRepository;
	private final WorkspaceRepository workspaceRepository;
	private final UserService userService;
	private final WorkspaceAuthorizationService authorizationService;
	private final MongoTemplate mongoTemplate;
	private final DateTimeUtil dateTimeUtil;
	private ObjectProvider<NotificationService> notificationServiceProvider;
	private ObjectProvider<SharingRealtimePublisher> realtimePublisherProvider;
	private ObjectProvider<WorkspaceActivityService> activityServiceProvider;
	private ObjectProvider<UserPreferencesService> preferencesServiceProvider;

	public WorkspaceInvitationService(
			WorkspaceInvitationRepository invitationRepository,
			WorkspaceRepository workspaceRepository,
			UserService userService,
			WorkspaceAuthorizationService authorizationService,
			MongoTemplate mongoTemplate,
			DateTimeUtil dateTimeUtil) {
		this.invitationRepository = invitationRepository;
		this.workspaceRepository = workspaceRepository;
		this.userService = userService;
		this.authorizationService = authorizationService;
		this.mongoTemplate = mongoTemplate;
		this.dateTimeUtil = dateTimeUtil;
	}

	@Autowired(required = false)
	public void setNotificationServiceProvider(ObjectProvider<NotificationService> provider) {
		this.notificationServiceProvider = provider;
	}

	@Autowired(required = false)
	public void setRealtimePublisherProvider(ObjectProvider<SharingRealtimePublisher> provider) {
		this.realtimePublisherProvider = provider;
	}

	@Autowired(required = false)
	public void setActivityServiceProvider(ObjectProvider<WorkspaceActivityService> provider) {
		this.activityServiceProvider = provider;
	}

	@Autowired(required = false)
	public void setPreferencesServiceProvider(ObjectProvider<UserPreferencesService> provider) {
		this.preferencesServiceProvider = provider;
	}

	public WorkspaceInvitationResponse createInvitation(
			String workspaceId,
			String actorUserId,
			CreateInvitationRequest request) {
		Workspace workspace = authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		WorkspaceMember actor = authorizationService.requireAnyRole(
				workspace, actorUserId, WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

		WorkspaceRole role = authorizationService.parseAssignableRole(request.role());
		if (role == WorkspaceRole.ADMIN && actor.getRole() != WorkspaceRole.OWNER) {
			throw new AccessDeniedException("Only the workspace owner can invite users with ADMIN role");
		}

		User targetUser = resolveTargetUser(request);
		if (targetUser == null) {
			throw new ResourceNotFoundException("No active registered user found matching that email or username");
		}
		if (targetUser.getId().equals(workspace.getOwnerId())) {
			throw new DuplicateResourceException("Cannot invite the workspace owner");
		}
		if (workspace.hasMember(targetUser.getId())) {
			throw new DuplicateResourceException("User is already a member of this workspace");
		}
		UserPreferencesService prefs = preferencesServiceProvider != null
				? preferencesServiceProvider.getIfAvailable()
				: null;
		if (prefs != null && !prefs.isInvitationAllowed(targetUser.getId())) {
			throw new AccessDeniedException("This developer is not accepting new workspace invitations");
		}

		Instant now = dateTimeUtil.nowUtc();
		var existingPendingOpt = invitationRepository.findFirstByWorkspaceIdAndInviteeUserIdAndStatus(
				workspaceId, targetUser.getId(), WorkspaceInvitationStatus.PENDING);
		if (existingPendingOpt.isPresent()) {
			WorkspaceInvitationEntity existing = existingPendingOpt.get();
			if (existing.getExpiresAt() != null && existing.getExpiresAt().isBefore(now)) {
				existing.setStatus(WorkspaceInvitationStatus.EXPIRED);
				existing.setRespondedAt(now);
				invitationRepository.save(existing);
			} else {
				throw new DuplicateResourceException("A pending invitation already exists for this user");
			}
		}

		WorkspaceInvitationEntity saved = invitationRepository.save(new WorkspaceInvitationEntity(
				workspace.getId(),
				workspace.getName(),
				actor.getUserId(),
				actor.getUsername(),
				targetUser.getId(),
				targetUser.getUsername(),
				targetUser.getEmail(),
				role,
				WorkspaceInvitationStatus.PENDING,
				now,
				now.plus(INVITATION_TTL)));

		WorkspaceInvitationResponse response = WorkspaceInvitationResponse.from(saved);
		NotificationResponse notification = createNotification(
				targetUser.getId(),
				NotificationType.WORKSPACE_INVITATION_RECEIVED,
				"Workspace invitation",
				"@" + actor.getUsername() + " invited you to join \"" + workspace.getName() + "\" as " + role,
				workspace.getId(),
				workspace.getName(),
				saved.getId(),
				actor.getUserId(),
				actor.getUsername(),
				role);

		publishEvent(
				WsMessageType.WORKSPACE_INVITATION_RECEIVED,
				DistributedEventType.WORKSPACE_INVITATION_RECEIVED,
				workspace.getId(),
				actorUserId,
				List.of(targetUser.getId()),
				payloadForInvitation(response, notification));
		withActivity(act -> act.recordInvitationSent(
				workspace, saved.getId(), actor.getUserId(), actor.getUsername(),
				targetUser.getId(), targetUser.getUsername(), role));

		return response;
	}

	public List<WorkspaceInvitationResponse> listWorkspaceInvitations(
			String workspaceId,
			String actorUserId) {
		Workspace workspace = authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		authorizationService.requireAnyRole(workspace, actorUserId, WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

		Instant now = dateTimeUtil.nowUtc();
		List<WorkspaceInvitationEntity> invites =
				invitationRepository.findByWorkspaceIdOrderByCreatedAtDesc(workspaceId);
		expireOverdue(invites, now);
		return invites.stream()
				.filter(inv -> inv.getStatus() == WorkspaceInvitationStatus.PENDING)
				.map(WorkspaceInvitationResponse::from)
				.toList();
	}

	public List<WorkspaceInvitationResponse> listMyPendingInvitations(String actorUserId) {
		Instant now = dateTimeUtil.nowUtc();
		List<WorkspaceInvitationEntity> invites =
				invitationRepository.findByInviteeUserIdAndStatusOrderByCreatedAtDesc(
						actorUserId, WorkspaceInvitationStatus.PENDING);
		expireOverdue(invites, now);
		return invites.stream()
				.filter(inv -> inv.getStatus() == WorkspaceInvitationStatus.PENDING)
				.map(WorkspaceInvitationResponse::from)
				.toList();
	}

	public WorkspaceInvitationResponse acceptInvitation(String invitationId, String actorUserId) {
		authorizationService.validateObjectId(invitationId, "Invalid invitation ID format");
		WorkspaceInvitationEntity invitation = invitationRepository.findById(invitationId)
				.orElseThrow(() -> new ResourceNotFoundException("Workspace invitation was not found"));

		if (!actorUserId.equals(invitation.getInviteeUserId())) {
			throw new AccessDeniedException("You are not the intended recipient of this invitation");
		}

		Instant now = dateTimeUtil.nowUtc();
		if (invitation.getStatus() != WorkspaceInvitationStatus.PENDING) {
			throw new IllegalArgumentException(
					"Invitation cannot be accepted because its status is " + invitation.getStatus());
		}
		if (invitation.getExpiresAt() != null && invitation.getExpiresAt().isBefore(now)) {
			invitation.setStatus(WorkspaceInvitationStatus.EXPIRED);
			invitation.setRespondedAt(now);
			invitationRepository.save(invitation);
			throw new IllegalArgumentException("This workspace invitation has expired");
		}

		Workspace workspace = workspaceRepository.findById(invitation.getWorkspaceId())
				.orElseThrow(() -> new ResourceNotFoundException("Workspace no longer exists"));

		Query query = new Query(Criteria.where("_id").is(invitation.getId())
				.and("inviteeUserId").is(actorUserId)
				.and("status").is(WorkspaceInvitationStatus.PENDING));
		Update update = new Update()
				.set("status", WorkspaceInvitationStatus.ACCEPTED)
				.set("respondedAt", now);
		WorkspaceInvitationEntity updated = mongoTemplate.findAndModify(
				query,
				update,
				FindAndModifyOptions.options().returnNew(true),
				WorkspaceInvitationEntity.class);
		if (updated == null) {
			throw new DuplicateResourceException("Invitation has already been processed");
		}

		User invitee = userService.getActiveUserById(actorUserId);
		if (!workspace.hasMember(invitee.getId())) {
			WorkspaceRole assignedRole = updated.getRole() == WorkspaceRole.OWNER
					? WorkspaceRole.MEMBER
					: updated.getRole();
			workspace.getMembers().add(new WorkspaceMember(
					invitee.getId(),
					invitee.getUsername(),
					invitee.getEmail(),
					assignedRole,
					now));
			workspace.setUpdatedAt(now);
			workspaceRepository.save(workspace);
			authorizationService.evictWorkspace(workspace.getId());
		}

		WorkspaceInvitationResponse response = WorkspaceInvitationResponse.from(updated);
		NotificationResponse inviterNotif = createNotification(
				updated.getInviterUserId(),
				NotificationType.WORKSPACE_INVITATION_ACCEPTED,
				"Invitation accepted",
				"@" + invitee.getUsername() + " accepted your invitation to \"" + workspace.getName() + "\"",
				workspace.getId(),
				workspace.getName(),
				updated.getId(),
				invitee.getId(),
				invitee.getUsername(),
				updated.getRole());

		List<String> recipientUsers = workspace.getMembers().stream()
				.map(WorkspaceMember::getUserId)
				.toList();
		publishEvent(
				WsMessageType.WORKSPACE_INVITATION_ACCEPTED,
				DistributedEventType.WORKSPACE_INVITATION_ACCEPTED,
				workspace.getId(),
				actorUserId,
				recipientUsers,
				payloadForInvitation(response, inviterNotif));
		publishEvent(
				WsMessageType.WORKSPACE_SHARED,
				DistributedEventType.WORKSPACE_SHARED,
				workspace.getId(),
				actorUserId,
				List.of(invitee.getId()),
				payloadForInvitation(response, null));
		withActivity(act -> act.recordInvitationAccepted(
				workspace, updated.getId(), invitee.getId(), invitee.getUsername(), updated.getRole()));

		return response;
	}

	public WorkspaceInvitationResponse rejectInvitation(String invitationId, String actorUserId) {
		authorizationService.validateObjectId(invitationId, "Invalid invitation ID format");
		WorkspaceInvitationEntity invitation = invitationRepository.findById(invitationId)
				.orElseThrow(() -> new ResourceNotFoundException("Workspace invitation was not found"));

		if (!actorUserId.equals(invitation.getInviteeUserId())) {
			throw new AccessDeniedException("You are not the intended recipient of this invitation");
		}
		if (invitation.getStatus() != WorkspaceInvitationStatus.PENDING) {
			throw new IllegalArgumentException(
					"Invitation cannot be rejected because its status is " + invitation.getStatus());
		}

		Instant now = dateTimeUtil.nowUtc();
		Query query = new Query(Criteria.where("_id").is(invitation.getId())
				.and("inviteeUserId").is(actorUserId)
				.and("status").is(WorkspaceInvitationStatus.PENDING));
		Update update = new Update()
				.set("status", WorkspaceInvitationStatus.REJECTED)
				.set("respondedAt", now);
		WorkspaceInvitationEntity updated = mongoTemplate.findAndModify(
				query,
				update,
				FindAndModifyOptions.options().returnNew(true),
				WorkspaceInvitationEntity.class);
		if (updated == null) {
			throw new DuplicateResourceException("Invitation has already been processed");
		}

		WorkspaceInvitationResponse response = WorkspaceInvitationResponse.from(updated);
		NotificationResponse inviterNotif = createNotification(
				updated.getInviterUserId(),
				NotificationType.WORKSPACE_INVITATION_REJECTED,
				"Invitation declined",
				"@" + updated.getInviteeUsername() + " declined your invitation to \"" + updated.getWorkspaceName() + "\"",
				updated.getWorkspaceId(),
				updated.getWorkspaceName(),
				updated.getId(),
				updated.getInviteeUserId(),
				updated.getInviteeUsername(),
				updated.getRole());

		publishEvent(
				WsMessageType.WORKSPACE_INVITATION_REJECTED,
				DistributedEventType.WORKSPACE_INVITATION_REJECTED,
				updated.getWorkspaceId(),
				actorUserId,
				List.of(updated.getInviterUserId(), updated.getInviteeUserId()),
				payloadForInvitation(response, inviterNotif));
		withActivity(act -> act.recordInvitationRejected(
				updated.getWorkspaceId(), updated.getWorkspaceName(), updated.getId(),
				updated.getInviteeUserId(), updated.getInviteeUsername(), updated.getRole()));

		return response;
	}

	public WorkspaceInvitationResponse revokeInvitation(
			String workspaceId,
			String invitationId,
			String actorUserId) {
		Workspace workspace = authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		WorkspaceMember actor = authorizationService.requireAnyRole(
				workspace, actorUserId, WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

		authorizationService.validateObjectId(invitationId, "Invalid invitation ID format");
		WorkspaceInvitationEntity invitation = invitationRepository.findById(invitationId)
				.orElseThrow(() -> new ResourceNotFoundException("Workspace invitation was not found"));
		if (!workspace.getId().equals(invitation.getWorkspaceId())) {
			throw new ResourceNotFoundException("Workspace invitation was not found in this workspace");
		}
		if (invitation.getStatus() != WorkspaceInvitationStatus.PENDING) {
			throw new IllegalArgumentException(
					"Only pending invitations can be revoked (current status: " + invitation.getStatus() + ")");
		}

		Instant now = dateTimeUtil.nowUtc();
		Query query = new Query(Criteria.where("_id").is(invitation.getId())
				.and("workspaceId").is(workspaceId)
				.and("status").is(WorkspaceInvitationStatus.PENDING));
		Update update = new Update()
				.set("status", WorkspaceInvitationStatus.REVOKED)
				.set("respondedAt", now);
		WorkspaceInvitationEntity updated = mongoTemplate.findAndModify(
				query,
				update,
				FindAndModifyOptions.options().returnNew(true),
				WorkspaceInvitationEntity.class);
		if (updated == null) {
			throw new DuplicateResourceException("Invitation has already been processed");
		}

		WorkspaceInvitationResponse response = WorkspaceInvitationResponse.from(updated);
		NotificationResponse inviteeNotif = createNotification(
				updated.getInviteeUserId(),
				NotificationType.WORKSPACE_INVITATION_REVOKED,
				"Invitation revoked",
				"@" + actor.getUsername() + " revoked your invitation to \"" + workspace.getName() + "\"",
				workspace.getId(),
				workspace.getName(),
				updated.getId(),
				actor.getUserId(),
				actor.getUsername(),
				updated.getRole());

		publishEvent(
				WsMessageType.WORKSPACE_INVITATION_REVOKED,
				DistributedEventType.WORKSPACE_INVITATION_REVOKED,
				workspace.getId(),
				actorUserId,
				List.of(updated.getInviteeUserId(), actorUserId),
				payloadForInvitation(response, inviteeNotif));
		withActivity(act -> act.recordInvitationRevoked(
				workspace, updated.getId(), actor.getUserId(), actor.getUsername(),
				updated.getInviteeUserId(), updated.getInviteeUsername()));

		return response;
	}

	private void withActivity(java.util.function.Consumer<WorkspaceActivityService> consumer) {
		if (activityServiceProvider != null) {
			activityServiceProvider.ifAvailable(consumer);
		}
	}

	private User resolveTargetUser(CreateInvitationRequest request) {
		if (request.userId() != null) {
			authorizationService.validateObjectId(request.userId(), "Invalid target user ID");
			try {
				return userService.getActiveUserById(request.userId());
			} catch (ResourceNotFoundException ex) {
				return null;
			}
		}
		if (request.email() != null) {
			return userService.getActiveUserByEmail(request.email());
		}
		if (request.identifier() != null) {
			return userService.getActiveUserByIdentifier(request.identifier());
		}
		throw new IllegalArgumentException("Either userId, email, or username identifier is required");
	}

	private void expireOverdue(List<WorkspaceInvitationEntity> invites, Instant now) {
		for (WorkspaceInvitationEntity invite : invites) {
			if (invite.getStatus() == WorkspaceInvitationStatus.PENDING
					&& invite.getExpiresAt() != null
					&& invite.getExpiresAt().isBefore(now)) {
				invite.setStatus(WorkspaceInvitationStatus.EXPIRED);
				invite.setRespondedAt(now);
				invitationRepository.save(invite);
			}
		}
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

	private void publishEvent(
			WsMessageType wsType,
			DistributedEventType distType,
			String workspaceId,
			String actorUserId,
			List<String> targetUsers,
			Map<String, Object> payload) {
		SharingRealtimePublisher pub = realtimePublisherProvider != null
				? realtimePublisherProvider.getIfAvailable()
				: null;
		if (pub != null) {
			pub.publishToUsers(wsType, distType, workspaceId, actorUserId, targetUsers, payload);
		}
	}

	private static Map<String, Object> payloadForInvitation(
			WorkspaceInvitationResponse invitation,
			NotificationResponse notification) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("invitationId", invitation.id());
		payload.put("workspaceId", invitation.workspaceId());
		payload.put("workspaceName", invitation.workspaceName());
		payload.put("inviterUserId", invitation.inviterUserId());
		payload.put("inviterUsername", invitation.inviterUsername());
		payload.put("inviteeUserId", invitation.inviteeUserId());
		payload.put("inviteeUsername", invitation.inviteeUsername());
		payload.put("role", invitation.role().name());
		payload.put("status", invitation.status().name());
		if (notification != null) {
			payload.put("notification", notification);
		}
		return payload;
	}
}
