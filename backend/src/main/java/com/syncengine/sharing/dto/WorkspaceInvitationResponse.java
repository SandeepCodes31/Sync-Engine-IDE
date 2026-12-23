package com.syncengine.sharing.dto;

import com.syncengine.model.WorkspaceRole;
import com.syncengine.sharing.model.WorkspaceInvitationEntity;
import com.syncengine.sharing.model.WorkspaceInvitationStatus;
import com.syncengine.sharing.model.WorkspaceInvitationType;
import java.time.Instant;

public record WorkspaceInvitationResponse(
		String id,
		String workspaceId,
		String workspaceName,
		String inviterUserId,
		String inviterUsername,
		String inviteeUserId,
		String inviteeUsername,
		String inviteeEmail,
		WorkspaceInvitationType invitationType,
		WorkspaceRole role,
		WorkspaceInvitationStatus status,
		String personalMessage,
		boolean reusable,
		int useCount,
		boolean emailSent,
		Instant emailSentAt,
		String emailDeliveryStatus,
		String emailError,
		int resendCount,
		Instant lastSentAt,
		Instant createdAt,
		Instant expiresAt,
		Instant respondedAt) {

	public static WorkspaceInvitationResponse from(WorkspaceInvitationEntity entity) {
		return new WorkspaceInvitationResponse(
				entity.getId(),
				entity.getWorkspaceId(),
				entity.getWorkspaceName(),
				entity.getInviterUserId(),
				entity.getInviterUsername(),
				entity.getInviteeUserId(),
				entity.getInviteeUsername(),
				entity.getInviteeEmail(),
				entity.getInvitationType() != null ? entity.getInvitationType() : WorkspaceInvitationType.DIRECT_USER,
				entity.getRole(),
				entity.getStatus(),
				entity.getPersonalMessage(),
				entity.isReusable(),
				entity.getUseCount(),
				entity.isEmailSent(),
				entity.getEmailSentAt(),
				entity.getEmailDeliveryStatus() != null ? entity.getEmailDeliveryStatus() : "NOT_APPLICABLE",
				entity.getEmailError(),
				entity.getResendCount(),
				entity.getLastSentAt(),
				entity.getCreatedAt(),
				entity.getExpiresAt(),
				entity.getRespondedAt());
	}
}
