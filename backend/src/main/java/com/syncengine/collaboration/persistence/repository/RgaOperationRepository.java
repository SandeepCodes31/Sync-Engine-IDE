package com.syncengine.collaboration.persistence.repository;

import com.syncengine.collaboration.persistence.model.RgaOperationEntity;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface RgaOperationRepository extends MongoRepository<RgaOperationEntity, String> {

	Optional<RgaOperationEntity> findByDocumentIdAndOperationId(String documentId, String operationId);

	List<RgaOperationEntity> findByDocumentIdAndOperationIdIn(String documentId, Collection<String> operationIds);

	List<RgaOperationEntity> findByDocumentIdAndSequenceGreaterThanOrderBySequenceAsc(
			String documentId, long baseSequence);

	List<RgaOperationEntity> findByDocumentIdOrderBySequenceAsc(String documentId);

	long countByDocumentIdAndSequenceGreaterThan(String documentId, long baseSequence);

	void deleteByDocumentIdAndSequenceLessThanEqual(String documentId, long maxSequence);

	void deleteByWorkspaceId(String workspaceId);

	void deleteByWorkspaceIdAndFileIdIn(String workspaceId, Collection<String> fileIds);
}
