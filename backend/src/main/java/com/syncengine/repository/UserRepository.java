package com.syncengine.repository;

import com.syncengine.model.User;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;

public interface UserRepository extends MongoRepository<User, String> {

	Optional<User> findByEmail(String email);

	Optional<User> findByUsername(String username);

	boolean existsByEmail(String email);

	boolean existsByUsername(String username);

	boolean existsByProfilePhotoFileIdAndIdNot(String profilePhotoFileId, String id);

	@Query("{ 'enabled': true, '$or': [ { 'username': { '$regex': ?0, '$options': 'i' } }, { 'email': { '$regex': ?0, '$options': 'i' } } ] }")
	List<User> searchActiveUsers(String escapedRegex, Pageable pageable);
}
