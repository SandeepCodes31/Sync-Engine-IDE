package com.syncengine.collaboration.persistence.repository;

import com.syncengine.collaboration.persistence.model.RgaSnapshotEntity;
import java.util.Collection;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface RgaSnapshotRepository extends MongoRepository<RgaSnapshotEntity, String> {

	Optional<RgaSnapshotEntity> findTopByDocumentIdOrderBySnapshotVersionDesc(String documentId);

	void deleteByDocumentIdAndSnapshotVersionLessThan(String documentId, long minRetainedVersion);

	void deleteByWorkspaceId(String workspaceId);

	void deleteByWorkspaceIdAndFileIdIn(String workspaceId, Collection<String> fileIds);
}
