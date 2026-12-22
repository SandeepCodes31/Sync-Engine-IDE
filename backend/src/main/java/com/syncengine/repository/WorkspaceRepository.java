package com.syncengine.repository;

import com.syncengine.model.Workspace;
import java.util.List;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface WorkspaceRepository extends MongoRepository<Workspace, String> {

	List<Workspace> findByMembersUserIdOrderByUpdatedAtDesc(String userId);
}
