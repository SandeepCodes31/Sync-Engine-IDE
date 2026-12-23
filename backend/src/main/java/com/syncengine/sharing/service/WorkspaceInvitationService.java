package com.syncengine.sharing.service;

import com.syncengine.activity.service.WorkspaceActivityService;
import com.syncengine.email.BrevoDiagnosticResult;
import com.syncengine.email.EmailSendResult;
import com.syncengine.email.WorkspaceInvitationEmailService;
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
import com.syncengine.security.SecurityRateLimitService;
import com.syncengine.service.UserService;
import com.syncengine.service.WorkspaceAuthorizationService;
import com.syncengine.settings.service.UserPreferencesService;
import com.syncengine.sharing.dto.AcceptInvitationTokenResponse;
import com.syncengine.sharing.dto.CreateInvitationLinkRequest;
import com.syncengine.sharing.dto.CreateInvitationRequest;
import com.syncengine.sharing.dto.ResolvedInvitationResponse;
import com.syncengine.sharing.dto.WorkspaceInvitationLinkResponse;
import com.syncengine.sharing.dto.WorkspaceInvitationResponse;
import com.syncengine.sharing.model.WorkspaceInvitationEntity;
import com.syncengine.sharing.model.WorkspaceInvitationStatus;
import com.syncengine.sharing.model.WorkspaceInvitationType;
import com.syncengine.sharing.repository.WorkspaceInvitationRepository;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.protocol.WsMessageType;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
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
	private static final Duration EMAIL_INVITATION_TTL = Duration.ofDays(7);
	private static final Pattern EMAIL_PATTERN =
			Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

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
	private ObjectProvider<WorkspaceInvitationEmailService> emailServiceProvider;
	private ObjectProvider<SecurityRateLimitService> rateLimitServiceProvider;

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

	@Autowired(required = false)
	public void setEmailServiceProvider(ObjectProvider<WorkspaceInvitationEmailService> provider) {
		this.emailServiceProvider = provider;
	}

	@Autowired(required = false)
	public void setRateLimitServiceProvider(ObjectProvider<SecurityRateLimitService> provider) {
		this.rateLimitServiceProvider = provider;
	}

	public WorkspaceInvitationResponse createInvitation(
			String workspaceId,
			String actorUserId,
			CreateInvitationRequest request) {
		checkCreateRateLimit(actorUserId);
		Workspace workspace = authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		WorkspaceMember actor = authorizationService.requireAnyRole(
				workspace, actorUserId, WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

		WorkspaceRole role = authorizationService.parseAssignableRole(request.role());
		if (role == WorkspaceRole.ADMIN && actor.getRole() != WorkspaceRole.OWNER) {
			throw new AccessDeniedException("Only the workspace owner can invite users with ADMIN role");
		}

		// Email invitations work for both registered and unregistered recipient email addresses.
		if (request.email() != null && request.userId() == null) {
			return createEmailInvitation(workspace, actor, request.email(), role, request.personalMessage());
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

		WorkspaceInvitationEntity entity = new WorkspaceInvitationEntity(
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
				now.plus(INVITATION_TTL));
		entity.setInvitationType(WorkspaceInvitationType.DIRECT_USER);
		entity.setPersonalMessage(request.personalMessage());
		entity.setEmailDeliveryStatus("NOT_APPLICABLE");
		WorkspaceInvitationEntity saved = invitationRepository.save(entity);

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

	private WorkspaceInvitationResponse createEmailInvitation(
			Workspace workspace,
			WorkspaceMember actor,
			String rawEmail,
			WorkspaceRole role,
			String personalMessage) {
		String normalizedEmail = userService.normalizeEmail(rawEmail);
		if (!EMAIL_PATTERN.matcher(normalizedEmail).matches()) {
			throw new IllegalArgumentException("Please enter a valid email address");
		}
		if (actor.getEmail() != null && normalizedEmail.equalsIgnoreCase(actor.getEmail())) {
			throw new DuplicateResourceException("You cannot send an invitation to your own email address");
		}

		User targetUser = userService.getActiveUserByEmail(normalizedEmail);
		if (targetUser != null) {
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
		}

		Instant now = dateTimeUtil.nowUtc();
		if (targetUser != null) {
			var pendingByUser = invitationRepository.findFirstByWorkspaceIdAndInviteeUserIdAndStatus(
					workspace.getId(), targetUser.getId(), WorkspaceInvitationStatus.PENDING);
			if (pendingByUser.isPresent()) {
				WorkspaceInvitationEntity existing = pendingByUser.get();
				if (existing.getExpiresAt() != null && existing.getExpiresAt().isBefore(now)) {
					existing.setStatus(WorkspaceInvitationStatus.EXPIRED);
					existing.setRespondedAt(now);
					invitationRepository.save(existing);
				} else {
					throw new DuplicateResourceException("A pending invitation already exists for this user");
				}
			}
		}
		var pendingByEmail = invitationRepository
				.findFirstByWorkspaceIdAndInviteeEmailAndInvitationTypeAndStatus(
						workspace.getId(),
						normalizedEmail,
						WorkspaceInvitationType.EMAIL,
						WorkspaceInvitationStatus.PENDING);
		if (pendingByEmail.isPresent()) {
			WorkspaceInvitationEntity existing = pendingByEmail.get();
			if (existing.getExpiresAt() != null && existing.getExpiresAt().isBefore(now)) {
				existing.setStatus(WorkspaceInvitationStatus.EXPIRED);
				existing.setRespondedAt(now);
				invitationRepository.save(existing);
			} else {
				throw new DuplicateResourceException(
						"An active email invitation is already pending for " + normalizedEmail);
			}
		}

		String rawToken = InvitationTokenHelper.generateRawToken();
		Instant expiresAt = now.plus(EMAIL_INVITATION_TTL);

		WorkspaceInvitationEntity entity = new WorkspaceInvitationEntity(
				workspace.getId(),
				workspace.getName(),
				actor.getUserId(),
				actor.getUsername(),
				targetUser != null ? targetUser.getId() : null,
				targetUser != null ? targetUser.getUsername() : null,
				normalizedEmail,
				role,
				WorkspaceInvitationStatus.PENDING,
				now,
				expiresAt);
		entity.setInvitationType(WorkspaceInvitationType.EMAIL);
		entity.setPersonalMessage(personalMessage);
		entity.setTokenHash(InvitationTokenHelper.sha256Hex(rawToken));
		entity.setReusable(false);
		entity.setLastSentAt(now);

		applyEmailDispatchResult(
				entity,
				dispatchInvitationEmail(
						normalizedEmail,
						targetUser != null ? targetUser.getUsername() : null,
						actor.getUsername(),
						workspace.getName(),
						role,
						personalMessage,
						rawToken,
						expiresAt),
				now);

		WorkspaceInvitationEntity saved = invitationRepository.save(entity);
		WorkspaceInvitationResponse response = WorkspaceInvitationResponse.from(saved);

		if (targetUser != null) {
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
					actor.getUserId(),
					List.of(targetUser.getId()),
					payloadForInvitation(response, notification));
		}

		String activityTargetLabel = targetUser != null ? targetUser.getUsername() : maskEmailAddress(normalizedEmail);
		withActivity(act -> act.recordInvitationSent(
				workspace,
				saved.getId(),
				actor.getUserId(),
				actor.getUsername(),
				targetUser != null ? targetUser.getId() : null,
				activityTargetLabel,
				role));

		return response;
	}

	public WorkspaceInvitationResponse resendInvitation(
			String workspaceId,
			String invitationId,
			String actorUserId) {
		checkCreateRateLimit(actorUserId);
		Workspace workspace = authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		WorkspaceMember actor = authorizationService.requireAnyRole(
				workspace, actorUserId, WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

		authorizationService.validateObjectId(invitationId, "Invalid invitation ID format");
		WorkspaceInvitationEntity invitation = invitationRepository.findById(invitationId)
				.orElseThrow(() -> new ResourceNotFoundException("Workspace invitation was not found"));
		if (!workspace.getId().equals(invitation.getWorkspaceId())) {
			throw new ResourceNotFoundException("Workspace invitation was not found in this workspace");
		}
		if (invitation.getInvitationType() == WorkspaceInvitationType.LINK) {
			throw new IllegalArgumentException("Shareable links should be regenerated instead of resent");
		}
		if (invitation.getStatus() != WorkspaceInvitationStatus.PENDING) {
			throw new IllegalArgumentException(
					"Only pending invitations can be resent (current status: " + invitation.getStatus() + ")");
		}
		if (invitation.getInviteeEmail() == null || invitation.getInviteeEmail().isBlank()) {
			throw new IllegalArgumentException("Invitation does not have a recipient email address");
		}

		Instant now = dateTimeUtil.nowUtc();
		Instant nextExpiry = now.plus(EMAIL_INVITATION_TTL);
		String rawToken = InvitationTokenHelper.generateRawToken();

		invitation.setTokenHash(InvitationTokenHelper.sha256Hex(rawToken));
		invitation.setExpiresAt(nextExpiry);
		invitation.setResendCount(invitation.getResendCount() + 1);
		invitation.setLastSentAt(now);

		EmailSendResult sendResult = dispatchInvitationEmail(
				invitation.getInviteeEmail(),
				invitation.getInviteeUsername(),
				actor.getUsername(),
				workspace.getName(),
				invitation.getRole(),
				invitation.getPersonalMessage(),
				rawToken,
				nextExpiry);
		applyEmailDispatchResult(invitation, sendResult, now);

		WorkspaceInvitationEntity saved = invitationRepository.save(invitation);
		return WorkspaceInvitationResponse.from(saved);
	}

	public BrevoDiagnosticResult verifyEmailServiceDiagnostics(String workspaceId, String actorUserId) {
		Workspace workspace = authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		authorizationService.requireAnyRole(workspace, actorUserId, WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

		WorkspaceInvitationEmailService svc = emailServiceProvider != null
				? emailServiceProvider.getIfAvailable()
				: null;
		if (svc == null) {
			return new BrevoDiagnosticResult(
					false,
					false,
					false,
					false,
					"UNAVAILABLE",
					null,
					"UNKNOWN",
					"/v3/smtp/templates?limit=1&offset=0",
					null,
					null,
					null,
					"Email delivery service bean is not configured.");
		}
		return svc.verifyEmailServiceConnectivity();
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
				.filter(inv -> inv.getInvitationType() != WorkspaceInvitationType.LINK)
				.map(WorkspaceInvitationResponse::from)
				.toList();
	}

	public List<WorkspaceInvitationResponse> listMyPendingInvitations(String actorUserId) {
		Instant now = dateTimeUtil.nowUtc();
		User currentUser = userService.getActiveUserById(actorUserId);
		String normalizedEmail = userService.normalizeEmail(currentUser.getEmail());

		Map<String, WorkspaceInvitationEntity> deduped = new LinkedHashMap<>();
		for (WorkspaceInvitationEntity inv : invitationRepository
				.findByInviteeUserIdAndStatusOrderByCreatedAtDesc(actorUserId, WorkspaceInvitationStatus.PENDING)) {
			deduped.put(inv.getId(), inv);
		}
		if (!normalizedEmail.isBlank()) {
			for (WorkspaceInvitationEntity inv : invitationRepository
					.findByInviteeEmailAndStatusOrderByCreatedAtDesc(normalizedEmail, WorkspaceInvitationStatus.PENDING)) {
				deduped.putIfAbsent(inv.getId(), inv);
			}
		}

		List<WorkspaceInvitationEntity> invites = new ArrayList<>(deduped.values());
		expireOverdue(invites, now);
		return invites.stream()
				.filter(inv -> inv.getStatus() == WorkspaceInvitationStatus.PENDING)
				.filter(inv -> inv.getInvitationType() != WorkspaceInvitationType.LINK)
				.map(WorkspaceInvitationResponse::from)
				.toList();
	}

	public WorkspaceInvitationResponse acceptInvitation(String invitationId, String actorUserId) {
		authorizationService.validateObjectId(invitationId, "Invalid invitation ID format");
		WorkspaceInvitationEntity invitation = invitationRepository.findById(invitationId)
				.orElseThrow(() -> new ResourceNotFoundException("Workspace invitation was not found"));
		if (invitation.getInvitationType() == WorkspaceInvitationType.LINK) {
			throw new IllegalArgumentException("Shareable invitation links must be accepted via invitation token");
		}

		User invitee = userService.getActiveUserById(actorUserId);
		if (!isIntendedRecipient(invitation, invitee)) {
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
				.and("status").is(WorkspaceInvitationStatus.PENDING));
		Update update = new Update()
				.set("status", WorkspaceInvitationStatus.ACCEPTED)
				.set("respondedAt", now)
				.set("inviteeUserId", invitee.getId())
				.set("inviteeUsername", invitee.getUsername())
				.inc("useCount", 1);
		WorkspaceInvitationEntity updated = mongoTemplate.findAndModify(
				query,
				update,
				FindAndModifyOptions.options().returnNew(true),
				WorkspaceInvitationEntity.class);
		if (updated == null) {
			throw new DuplicateResourceException("Invitation has already been processed");
		}

		return finalizeAcceptedMember(workspace, updated, invitee, now);
	}

	public WorkspaceInvitationResponse rejectInvitation(String invitationId, String actorUserId) {
		authorizationService.validateObjectId(invitationId, "Invalid invitation ID format");
		WorkspaceInvitationEntity invitation = invitationRepository.findById(invitationId)
				.orElseThrow(() -> new ResourceNotFoundException("Workspace invitation was not found"));
		if (invitation.getInvitationType() == WorkspaceInvitationType.LINK) {
			throw new IllegalArgumentException("Shareable invitation links cannot be rejected");
		}

		User invitee = userService.getActiveUserById(actorUserId);
		if (!isIntendedRecipient(invitation, invitee)) {
			throw new AccessDeniedException("You are not the intended recipient of this invitation");
		}
		if (invitation.getStatus() != WorkspaceInvitationStatus.PENDING) {
			throw new IllegalArgumentException(
					"Invitation cannot be rejected because its status is " + invitation.getStatus());
		}

		Instant now = dateTimeUtil.nowUtc();
		Query query = new Query(Criteria.where("_id").is(invitation.getId())
				.and("status").is(WorkspaceInvitationStatus.PENDING));
		Update update = new Update()
				.set("status", WorkspaceInvitationStatus.REJECTED)
				.set("respondedAt", now)
				.set("inviteeUserId", invitee.getId())
				.set("inviteeUsername", invitee.getUsername());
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
				"@" + invitee.getUsername() + " declined your invitation to \"" + updated.getWorkspaceName() + "\"",
				updated.getWorkspaceId(),
				updated.getWorkspaceName(),
				updated.getId(),
				invitee.getId(),
				invitee.getUsername(),
				updated.getRole());

		publishEvent(
				WsMessageType.WORKSPACE_INVITATION_REJECTED,
				DistributedEventType.WORKSPACE_INVITATION_REJECTED,
				updated.getWorkspaceId(),
				actorUserId,
				nonNullIds(updated.getInviterUserId(), invitee.getId()),
				payloadForInvitation(response, inviterNotif));
		withActivity(act -> act.recordInvitationRejected(
				updated.getWorkspaceId(), updated.getWorkspaceName(), updated.getId(),
				invitee.getId(), invitee.getUsername(), updated.getRole()));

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
		NotificationResponse inviteeNotif = updated.getInviteeUserId() != null
				? createNotification(
						updated.getInviteeUserId(),
						NotificationType.WORKSPACE_INVITATION_REVOKED,
						"Invitation revoked",
						"@" + actor.getUsername() + " revoked your invitation to \"" + workspace.getName() + "\"",
						workspace.getId(),
						workspace.getName(),
						updated.getId(),
						actor.getUserId(),
						actor.getUsername(),
						updated.getRole())
				: null;

		publishEvent(
				WsMessageType.WORKSPACE_INVITATION_REVOKED,
				DistributedEventType.WORKSPACE_INVITATION_REVOKED,
				workspace.getId(),
				actorUserId,
				nonNullIds(updated.getInviteeUserId(), actorUserId),
				payloadForInvitation(response, inviteeNotif));
		String targetLabel = updated.getInviteeUsername() != null
				? updated.getInviteeUsername()
				: (updated.getInvitationType() == WorkspaceInvitationType.LINK
						? "shareable link"
						: maskEmailAddress(updated.getInviteeEmail()));
		withActivity(act -> act.recordInvitationRevoked(
				workspace, updated.getId(), actor.getUserId(), actor.getUsername(),
				updated.getInviteeUserId(), targetLabel));

		return response;
	}

	public WorkspaceInvitationLinkResponse createInvitationLink(
			String workspaceId,
			String actorUserId,
			CreateInvitationLinkRequest request) {
		checkCreateRateLimit(actorUserId);
		Workspace workspace = authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		WorkspaceMember actor = authorizationService.requireAnyRole(
				workspace, actorUserId, WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

		WorkspaceRole role = authorizationService.parseAssignableRole(request.role());
		if (role == WorkspaceRole.ADMIN && actor.getRole() != WorkspaceRole.OWNER) {
			throw new AccessDeniedException("Only the workspace owner can create ADMIN invitation links");
		}

		Instant now = dateTimeUtil.nowUtc();
		// Revoke previous active shareable links on this workspace so a clean active link stays in force.
		List<WorkspaceInvitationEntity> activeLinks = invitationRepository
				.findByWorkspaceIdAndInvitationTypeAndStatusOrderByCreatedAtDesc(
						workspace.getId(), WorkspaceInvitationType.LINK, WorkspaceInvitationStatus.PENDING);
		for (WorkspaceInvitationEntity oldLink : activeLinks) {
			oldLink.setStatus(WorkspaceInvitationStatus.REVOKED);
			oldLink.setRespondedAt(now);
			invitationRepository.save(oldLink);
		}

		String rawToken = InvitationTokenHelper.generateRawToken();
		Instant expiresAt = now.plus(Duration.ofHours(request.expiresInHours()));

		WorkspaceInvitationEntity entity = new WorkspaceInvitationEntity(
				workspace.getId(),
				workspace.getName(),
				actor.getUserId(),
				actor.getUsername(),
				null,
				null,
				null,
				role,
				WorkspaceInvitationStatus.PENDING,
				now,
				expiresAt);
		entity.setInvitationType(WorkspaceInvitationType.LINK);
		entity.setTokenHash(InvitationTokenHelper.sha256Hex(rawToken));
		entity.setReusable(true);
		entity.setEmailDeliveryStatus("NOT_APPLICABLE");

		WorkspaceInvitationEntity saved = invitationRepository.save(entity);
		String acceptUrl = buildAcceptUrl(rawToken);
		withActivity(act -> act.recordInvitationSent(
				workspace, saved.getId(), actor.getUserId(), actor.getUsername(),
				null, "shareable link", role));

		return new WorkspaceInvitationLinkResponse(WorkspaceInvitationResponse.from(saved), acceptUrl);
	}

	public List<WorkspaceInvitationResponse> listInvitationLinks(String workspaceId, String actorUserId) {
		Workspace workspace = authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		authorizationService.requireAnyRole(workspace, actorUserId, WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

		Instant now = dateTimeUtil.nowUtc();
		List<WorkspaceInvitationEntity> links = invitationRepository
				.findByWorkspaceIdAndInvitationTypeAndStatusOrderByCreatedAtDesc(
						workspaceId, WorkspaceInvitationType.LINK, WorkspaceInvitationStatus.PENDING);
		expireOverdue(links, now);
		return links.stream()
				.filter(inv -> inv.getStatus() == WorkspaceInvitationStatus.PENDING)
				.map(WorkspaceInvitationResponse::from)
				.toList();
	}

	public WorkspaceInvitationLinkResponse regenerateInvitationLink(
			String workspaceId,
			String invitationId,
			String actorUserId,
			CreateInvitationLinkRequest request) {
		checkCreateRateLimit(actorUserId);
		Workspace workspace = authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		WorkspaceMember actor = authorizationService.requireAnyRole(
				workspace, actorUserId, WorkspaceRole.OWNER, WorkspaceRole.ADMIN);

		authorizationService.validateObjectId(invitationId, "Invalid invitation link ID format");
		WorkspaceInvitationEntity existing = invitationRepository.findById(invitationId)
				.orElseThrow(() -> new ResourceNotFoundException("Invitation link was not found"));
		if (!workspace.getId().equals(existing.getWorkspaceId())
				|| existing.getInvitationType() != WorkspaceInvitationType.LINK) {
			throw new ResourceNotFoundException("Invitation link was not found in this workspace");
		}

		WorkspaceRole nextRole = request != null && request.role() != null
				? authorizationService.parseAssignableRole(request.role())
				: existing.getRole();
		if (nextRole == WorkspaceRole.ADMIN && actor.getRole() != WorkspaceRole.OWNER) {
			throw new AccessDeniedException("Only the workspace owner can create ADMIN invitation links");
		}
		int expiryHours = request != null && request.expiresInHours() != null ? request.expiresInHours() : 168;

		return createInvitationLink(
				workspaceId,
				actorUserId,
				new CreateInvitationLinkRequest(nextRole.name(), expiryHours));
	}

	public WorkspaceInvitationResponse revokeInvitationLink(
			String workspaceId,
			String invitationId,
			String actorUserId) {
		return revokeInvitation(workspaceId, invitationId, actorUserId);
	}

	public ResolvedInvitationResponse resolveInvitationToken(
			String rawToken,
			HttpServletRequest httpRequest) {
		checkTokenRateLimit(httpRequest, "preview");
		if (rawToken == null || rawToken.isBlank()) {
			throw new IllegalArgumentException("Invitation token is required");
		}
		String tokenHash = InvitationTokenHelper.sha256Hex(rawToken);
		WorkspaceInvitationEntity invitation = invitationRepository.findByTokenHash(tokenHash)
				.orElseThrow(() -> new ResourceNotFoundException("Invitation link is invalid or does not exist"));

		Instant now = dateTimeUtil.nowUtc();
		if (invitation.getStatus() == WorkspaceInvitationStatus.PENDING
				&& invitation.getExpiresAt() != null
				&& invitation.getExpiresAt().isBefore(now)) {
			invitation.setStatus(WorkspaceInvitationStatus.EXPIRED);
			invitation.setRespondedAt(now);
			invitationRepository.save(invitation);
		}

		boolean valid = invitation.getStatus() == WorkspaceInvitationStatus.PENDING;
		String reason = switch (invitation.getStatus()) {
			case PENDING -> null;
			case ACCEPTED -> "This invitation has already been used.";
			case REVOKED -> "This invitation link was revoked by a workspace administrator.";
			case REJECTED -> "This invitation was declined.";
			case EXPIRED -> "This invitation link has expired.";
		};

		WorkspaceInvitationType type = invitation.getInvitationType() != null
				? invitation.getInvitationType()
				: WorkspaceInvitationType.EMAIL;
		boolean requiresEmailMatch = !invitation.isReusable() && invitation.getInviteeEmail() != null;
		String maskedEmail = requiresEmailMatch ? maskEmailAddress(invitation.getInviteeEmail()) : null;

		return new ResolvedInvitationResponse(
				invitation.getId(),
				type,
				invitation.getWorkspaceId(),
				invitation.getWorkspaceName(),
				invitation.getInviterUsername(),
				invitation.getRole(),
				invitation.getStatus(),
				invitation.getExpiresAt(),
				valid,
				requiresEmailMatch,
				maskedEmail,
				reason);
	}

	public AcceptInvitationTokenResponse acceptInvitationToken(
			String rawToken,
			String actorUserId,
			HttpServletRequest httpRequest) {
		checkTokenRateLimit(httpRequest, actorUserId);
		if (rawToken == null || rawToken.isBlank()) {
			throw new IllegalArgumentException("Invitation token is required");
		}
		String tokenHash = InvitationTokenHelper.sha256Hex(rawToken);
		WorkspaceInvitationEntity invitation = invitationRepository.findByTokenHash(tokenHash)
				.orElseThrow(() -> new ResourceNotFoundException("Invitation link is invalid or does not exist"));

		Instant now = dateTimeUtil.nowUtc();
		if (invitation.getExpiresAt() != null && invitation.getExpiresAt().isBefore(now)) {
			if (invitation.getStatus() == WorkspaceInvitationStatus.PENDING) {
				invitation.setStatus(WorkspaceInvitationStatus.EXPIRED);
				invitation.setRespondedAt(now);
				invitationRepository.save(invitation);
			}
			throw new IllegalArgumentException("This invitation link has expired");
		}
		if (invitation.getStatus() != WorkspaceInvitationStatus.PENDING) {
			if (invitation.getStatus() == WorkspaceInvitationStatus.ACCEPTED && !invitation.isReusable()) {
				throw new DuplicateResourceException("This invitation has already been used");
			}
			throw new IllegalArgumentException(
					"Invitation cannot be accepted because its status is " + invitation.getStatus());
		}

		Workspace workspace = workspaceRepository.findById(invitation.getWorkspaceId())
				.orElseThrow(() -> new ResourceNotFoundException("Workspace no longer exists"));
		User actorUser = userService.getActiveUserById(actorUserId);

		if (invitation.isReusable()) {
			if (workspace.hasMember(actorUser.getId())) {
				WorkspaceRole currentRole = workspace.findMemberByUserId(actorUser.getId())
						.map(WorkspaceMember::getRole)
						.orElse(invitation.getRole());
				return new AcceptInvitationTokenResponse(
						workspace.getId(),
						workspace.getName(),
						currentRole,
						true,
						WorkspaceInvitationResponse.from(invitation));
			}

			Query query = new Query(Criteria.where("_id").is(invitation.getId())
					.and("status").is(WorkspaceInvitationStatus.PENDING)
					.and("reusable").is(true));
			Update update = new Update().inc("useCount", 1);
			WorkspaceInvitationEntity updated = mongoTemplate.findAndModify(
					query,
					update,
					FindAndModifyOptions.options().returnNew(true),
					WorkspaceInvitationEntity.class);
			if (updated == null) {
				throw new IllegalArgumentException("Invitation link is no longer active");
			}

			WorkspaceInvitationResponse response = finalizeAcceptedMember(workspace, updated, actorUser, now);
			WorkspaceRole assignedRole = updated.getRole() == WorkspaceRole.OWNER
					? WorkspaceRole.MEMBER
					: updated.getRole();
			return new AcceptInvitationTokenResponse(
					workspace.getId(),
					workspace.getName(),
					assignedRole,
					false,
					response);
		}

		if (!isIntendedRecipient(invitation, actorUser)) {
			throw new AccessDeniedException(
					"This invitation was sent to a different email address. Please sign in with that invited email.");
		}

		Query query = new Query(Criteria.where("_id").is(invitation.getId())
				.and("status").is(WorkspaceInvitationStatus.PENDING));
		Update update = new Update()
				.set("status", WorkspaceInvitationStatus.ACCEPTED)
				.set("respondedAt", now)
				.set("inviteeUserId", actorUser.getId())
				.set("inviteeUsername", actorUser.getUsername())
				.inc("useCount", 1);
		WorkspaceInvitationEntity updated = mongoTemplate.findAndModify(
				query,
				update,
				FindAndModifyOptions.options().returnNew(true),
				WorkspaceInvitationEntity.class);
		if (updated == null) {
			throw new DuplicateResourceException("This invitation has already been used");
		}

		boolean wasAlreadyMember = workspace.hasMember(actorUser.getId());
		WorkspaceInvitationResponse response = finalizeAcceptedMember(workspace, updated, actorUser, now);
		WorkspaceRole assignedRole = updated.getRole() == WorkspaceRole.OWNER
				? WorkspaceRole.MEMBER
				: updated.getRole();
		return new AcceptInvitationTokenResponse(
				workspace.getId(),
				workspace.getName(),
				assignedRole,
				wasAlreadyMember,
				response);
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

	private WorkspaceInvitationResponse finalizeAcceptedMember(
			Workspace workspace,
			WorkspaceInvitationEntity updated,
			User invitee,
			Instant now) {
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
				invitee.getId(),
				recipientUsers,
				payloadForInvitation(response, inviterNotif));
		publishEvent(
				WsMessageType.WORKSPACE_SHARED,
				DistributedEventType.WORKSPACE_SHARED,
				workspace.getId(),
				invitee.getId(),
				List.of(invitee.getId()),
				payloadForInvitation(response, null));
		withActivity(act -> act.recordInvitationAccepted(
				workspace, updated.getId(), invitee.getId(), invitee.getUsername(), updated.getRole()));

		return response;
	}

	private boolean isIntendedRecipient(WorkspaceInvitationEntity invitation, User user) {
		if (invitation.getInviteeUserId() != null && invitation.getInviteeUserId().equals(user.getId())) {
			return true;
		}
		if (invitation.getInviteeEmail() != null && user.getEmail() != null) {
			return invitation.getInviteeEmail().equalsIgnoreCase(user.getEmail().trim());
		}
		return false;
	}

	private EmailSendResult dispatchInvitationEmail(
			String recipientEmail,
			String recipientName,
			String inviterUsername,
			String workspaceName,
			WorkspaceRole role,
			String personalMessage,
			String rawToken,
			Instant expiresAt) {
		WorkspaceInvitationEmailService svc = emailServiceProvider != null
				? emailServiceProvider.getIfAvailable()
				: null;
		if (svc == null) {
			return EmailSendResult.failed("FAILED", "Email delivery service is not configured.", false);
		}
		return svc.sendWorkspaceInvitationEmail(
				recipientEmail,
				recipientName,
				inviterUsername,
				workspaceName,
				role,
				personalMessage,
				rawToken,
				expiresAt);
	}

	private void applyEmailDispatchResult(
			WorkspaceInvitationEntity entity,
			EmailSendResult result,
			Instant now) {
		if (result != null && result.sent()) {
			entity.setEmailSent(true);
			entity.setEmailSentAt(now);
			entity.setEmailDeliveryStatus("SENT");
			entity.setEmailError(null);
		} else {
			entity.setEmailSent(false);
			entity.setEmailDeliveryStatus(result != null ? result.deliveryStatus() : "FAILED");
			entity.setEmailError(result != null ? result.errorMessage() : "Email delivery failed");
		}
	}

	private String buildAcceptUrl(String rawToken) {
		WorkspaceInvitationEmailService svc = emailServiceProvider != null
				? emailServiceProvider.getIfAvailable()
				: null;
		if (svc != null) {
			return svc.buildAcceptUrl(rawToken);
		}
		return "/invitations/accept?token=" + rawToken;
	}

	private void checkCreateRateLimit(String actorUserId) {
		SecurityRateLimitService rateLimiter = rateLimitServiceProvider != null
				? rateLimitServiceProvider.getIfAvailable()
				: null;
		if (rateLimiter != null) {
			rateLimiter.checkInvitationCreateAllowed(actorUserId);
		}
	}

	private void checkTokenRateLimit(HttpServletRequest request, String actorKey) {
		SecurityRateLimitService rateLimiter = rateLimitServiceProvider != null
				? rateLimitServiceProvider.getIfAvailable()
				: null;
		if (rateLimiter != null) {
			rateLimiter.checkInvitationTokenAllowed(request, actorKey);
		}
	}

	private static List<String> nonNullIds(String... ids) {
		List<String> result = new ArrayList<>();
		if (ids == null) {
			return result;
		}
		for (String id : ids) {
			if (id != null && !id.isBlank()) {
				result.add(id);
			}
		}
		return result;
	}

	private static String maskEmailAddress(String email) {
		if (email == null || email.isBlank()) {
			return null;
		}
		String trimmed = email.trim();
		int atIdx = trimmed.indexOf('@');
		if (atIdx <= 1) {
			return atIdx < 0 ? "***" : "***" + trimmed.substring(atIdx);
		}
		String local = trimmed.substring(0, atIdx);
		return local.substring(0, Math.min(2, local.length())) + "***" + trimmed.substring(atIdx);
	}
}
