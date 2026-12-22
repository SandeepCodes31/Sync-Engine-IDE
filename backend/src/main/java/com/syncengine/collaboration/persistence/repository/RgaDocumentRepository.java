package com.syncengine.collaboration.persistence.repository;

import com.syncengine.collaboration.persistence.model.RgaDocumentEntity;
import java.util.Collection;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface RgaDocumentRepository extends MongoRepository<RgaDocumentEntity, String> {

	Optional<RgaDocumentEntity> findByWorkspaceIdAndFileId(String workspaceId, String fileId);

	void deleteByWorkspaceId(String workspaceId);

	void deleteByWorkspaceIdAndFileIdIn(String workspaceId, Collection<String> fileIds);
}
