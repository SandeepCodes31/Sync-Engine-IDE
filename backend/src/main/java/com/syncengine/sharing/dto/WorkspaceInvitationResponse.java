package com.syncengine.sharing.dto;

import com.syncengine.model.WorkspaceRole;
import com.syncengine.sharing.model.WorkspaceInvitationEntity;
import com.syncengine.sharing.model.WorkspaceInvitationStatus;
import java.time.Instant;

public record WorkspaceInvitationResponse(
		String id,
		String workspaceId,
		String workspaceName,
		String inviterUserId,
		String inviterUsername,
		String inviteeUserId,
		String inviteeUsername,
		WorkspaceRole role,
		WorkspaceInvitationStatus status,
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
				entity.getRole(),
				entity.getStatus(),
				entity.getCreatedAt(),
				entity.getExpiresAt(),
				entity.getRespondedAt());
	}
}
