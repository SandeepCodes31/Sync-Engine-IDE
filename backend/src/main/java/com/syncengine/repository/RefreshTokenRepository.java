package com.syncengine.repository;

import com.syncengine.model.RefreshToken;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface RefreshTokenRepository extends MongoRepository<RefreshToken, String> {

	Optional<RefreshToken> findByTokenHash(String tokenHash);

	List<RefreshToken> findAllByUserIdAndRevokedFalse(String userId);

	List<RefreshToken> findAllByUserIdAndSessionIdAndRevokedFalse(String userId, String sessionId);
}
