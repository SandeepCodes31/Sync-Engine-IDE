package com.syncengine.chat.repository;

import com.syncengine.chat.model.ChatReadPositionEntity;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface ChatReadPositionRepository extends MongoRepository<ChatReadPositionEntity, String> {

	Optional<ChatReadPositionEntity> findByWorkspaceIdAndUserId(String workspaceId, String userId);

	void deleteByWorkspaceId(String workspaceId);
}
