package com.syncengine.repository;

import com.syncengine.model.WorkspaceFile;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface WorkspaceFileRepository extends MongoRepository<WorkspaceFile, String> {

	List<WorkspaceFile> findByWorkspaceIdOrderByTypeAscNameAsc(String workspaceId);

	List<WorkspaceFile> findByWorkspaceIdInOrderByUpdatedAtDesc(Collection<String> workspaceIds);

	Optional<WorkspaceFile> findByIdAndWorkspaceId(String id, String workspaceId);

	List<WorkspaceFile> findByWorkspaceIdAndParentId(String workspaceId, String parentId);

	boolean existsByWorkspaceIdAndParentIdAndNameIgnoreCase(
			String workspaceId, String parentId, String name);

	boolean existsByWorkspaceIdAndParentIdAndNameIgnoreCaseAndIdNot(
			String workspaceId, String parentId, String name, String id);

	void deleteByWorkspaceId(String workspaceId);

	void deleteByWorkspaceIdAndIdIn(String workspaceId, Collection<String> ids);
}
