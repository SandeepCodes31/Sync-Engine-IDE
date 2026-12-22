package com.syncengine.notification.repository;

import com.syncengine.notification.model.NotificationEntity;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface NotificationRepository extends MongoRepository<NotificationEntity, String> {

	Page<NotificationEntity> findByRecipientUserIdOrderByCreatedAtDesc(
			String recipientUserId,
			Pageable pageable);

	Page<NotificationEntity> findByRecipientUserIdAndReadOrderByCreatedAtDesc(
			String recipientUserId,
			boolean read,
			Pageable pageable);

	Optional<NotificationEntity> findByIdAndRecipientUserId(String id, String recipientUserId);

	long countByRecipientUserIdAndReadFalse(String recipientUserId);

	void deleteByWorkspaceId(String workspaceId);
}
