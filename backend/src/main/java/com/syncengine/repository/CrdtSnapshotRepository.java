package com.syncengine.repository;

import com.syncengine.model.CrdtSnapshot;
import java.util.Collection;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface CrdtSnapshotRepository extends MongoRepository<CrdtSnapshot, String> {

	Optional<CrdtSnapshot> findTopByDocumentIdOrderBySnapshotVersionDesc(String documentId);

	void deleteByWorkspaceId(String workspaceId);

	void deleteByWorkspaceIdAndFileIdIn(String workspaceId, Collection<String> fileIds);
}
