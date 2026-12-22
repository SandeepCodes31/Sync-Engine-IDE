package com.syncengine.settings.repository;

import com.syncengine.settings.model.UserPreferencesEntity;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface UserPreferencesRepository extends MongoRepository<UserPreferencesEntity, String> {

	Optional<UserPreferencesEntity> findByUserId(String userId);

	List<UserPreferencesEntity> findByUserIdIn(Collection<String> userIds);
}
