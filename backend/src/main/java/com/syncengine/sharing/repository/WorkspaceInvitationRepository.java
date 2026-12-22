package com.syncengine.sharing.repository;

import com.syncengine.sharing.model.WorkspaceInvitationEntity;
import com.syncengine.sharing.model.WorkspaceInvitationStatus;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface WorkspaceInvitationRepository extends MongoRepository<WorkspaceInvitationEntity, String> {

	List<WorkspaceInvitationEntity> findByInviteeUserIdAndStatusOrderByCreatedAtDesc(
			String inviteeUserId,
			WorkspaceInvitationStatus status);

	List<WorkspaceInvitationEntity> findByWorkspaceIdOrderByCreatedAtDesc(String workspaceId);

	List<WorkspaceInvitationEntity> findByWorkspaceIdAndStatusOrderByCreatedAtDesc(
			String workspaceId,
			WorkspaceInvitationStatus status);

	Optional<WorkspaceInvitationEntity> findFirstByWorkspaceIdAndInviteeUserIdAndStatus(
			String workspaceId,
			String inviteeUserId,
			WorkspaceInvitationStatus status);

	long countByInviteeUserIdAndStatus(String inviteeUserId, WorkspaceInvitationStatus status);

	void deleteByWorkspaceId(String workspaceId);
}
