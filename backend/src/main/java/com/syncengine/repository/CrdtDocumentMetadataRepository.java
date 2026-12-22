package com.syncengine.repository;

import com.syncengine.model.CrdtDocumentMetadata;
import java.util.Collection;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface CrdtDocumentMetadataRepository extends MongoRepository<CrdtDocumentMetadata, String> {

	void deleteByWorkspaceId(String workspaceId);

	void deleteByWorkspaceIdAndFileIdIn(String workspaceId, Collection<String> fileIds);
}
