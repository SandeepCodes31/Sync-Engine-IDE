package com.syncengine.activity.repository;

import com.syncengine.activity.model.WorkspaceActivityEntity;
import com.syncengine.activity.model.WorkspaceActivityType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface WorkspaceActivityRepository extends MongoRepository<WorkspaceActivityEntity, String> {

	Page<WorkspaceActivityEntity> findByWorkspaceIdInOrderByCreatedAtDesc(
			Collection<String> workspaceIds, Pageable pageable);

	List<WorkspaceActivityEntity> findByWorkspaceIdOrderByCreatedAtDesc(String workspaceId);

	Optional<WorkspaceActivityEntity> findTopByWorkspaceIdAndResourceIdAndActorUserIdAndEventTypeAndCreatedAtAfterOrderByCreatedAtDesc(
			String workspaceId,
			String resourceId,
			String actorUserId,
			WorkspaceActivityType eventType,
			Instant createdAfter);

	long countByWorkspaceIdIn(Collection<String> workspaceIds);

	long countByWorkspaceIdInAndCreatedAtAfter(Collection<String> workspaceIds, Instant createdAfter);

	void deleteByWorkspaceId(String workspaceId);
}
