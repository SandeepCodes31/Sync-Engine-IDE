package com.syncengine.repository;

import com.syncengine.model.CrdtUpdateRecord;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface CrdtUpdateRecordRepository extends MongoRepository<CrdtUpdateRecord, String> {

	List<CrdtUpdateRecord> findByDocumentIdAndSequenceGreaterThanOrderBySequenceAsc(
			String documentId, long sequence);

	Optional<CrdtUpdateRecord> findByDocumentIdAndUpdateId(String documentId, String updateId);

	void deleteByDocumentIdAndSequenceLessThanEqual(String documentId, long sequence);

	void deleteByWorkspaceId(String workspaceId);

	void deleteByWorkspaceIdAndFileIdIn(String workspaceId, Collection<String> fileIds);
}
