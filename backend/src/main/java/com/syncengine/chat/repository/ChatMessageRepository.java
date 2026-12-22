package com.syncengine.chat.repository;

import com.syncengine.chat.model.ChatMessageEntity;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface ChatMessageRepository extends MongoRepository<ChatMessageEntity, String> {

	Optional<ChatMessageEntity> findByIdAndWorkspaceId(String id, String workspaceId);

	Optional<ChatMessageEntity> findByWorkspaceIdAndSenderIdAndClientMessageId(
			String workspaceId,
			String senderId,
			String clientMessageId);

	List<ChatMessageEntity> findByWorkspaceIdOrderByCreatedAtDescIdDesc(String workspaceId, Pageable pageable);

	List<ChatMessageEntity> findByWorkspaceIdAndCreatedAtGreaterThanOrderByCreatedAtAscIdAsc(
			String workspaceId,
			Instant afterCreatedAt,
			Pageable pageable);

	long countByWorkspaceIdAndSenderIdNotAndDeletedFalse(String workspaceId, String senderId);

	long countByWorkspaceIdAndCreatedAtGreaterThanAndSenderIdNotAndDeletedFalse(
			String workspaceId,
			Instant afterCreatedAt,
			String senderId);

	void deleteByWorkspaceId(String workspaceId);
}
