package com.syncengine.collaboration.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.syncengine.collaboration.persistence.model.RgaDocumentEntity;
import com.syncengine.collaboration.persistence.model.RgaOperationEntity;
import com.syncengine.collaboration.persistence.repository.RgaDocumentRepository;
import com.syncengine.collaboration.persistence.repository.RgaOperationRepository;
import com.syncengine.collaboration.persistence.repository.RgaSnapshotRepository;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService.PersistenceOutcome;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService.SnapshotCapture;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.ElementId;
import com.syncengine.crdt.serializer.DocumentSerializer;
import com.syncengine.util.DateTimeUtil;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import tools.jackson.databind.ObjectMapper;

class RgaPersistenceUnitTest {

	private RgaDocumentRepository documentRepository;
	private RgaSnapshotRepository snapshotRepository;
	private RgaOperationRepository operationRepository;
	private MongoTemplate mongoTemplate;
	private DocumentSerializer serializer;
	private DateTimeUtil dateTimeUtil;
	private RgaPersistenceService service;

	@BeforeEach
	void setUp() {
		documentRepository = mock(RgaDocumentRepository.class);
		snapshotRepository = mock(RgaSnapshotRepository.class);
		operationRepository = mock(RgaOperationRepository.class);
		mongoTemplate = mock(MongoTemplate.class);
		serializer = new DocumentSerializer(new ObjectMapper());
		dateTimeUtil = new DateTimeUtil(Clock.systemUTC());
		service = new RgaPersistenceService(
				documentRepository,
				snapshotRepository,
				operationRepository,
				mongoTemplate,
				serializer,
				dateTimeUtil,
				25);
	}

	@Test
	void persistAcceptedOperationsTreatsDuplicateOperationIdIdempotently() {
		String docId = "ws-1:file-1";
		RgaDocumentEntity meta = new RgaDocumentEntity(
				docId, "ws-1", "file-1", "main.ts", "typescript",
				1L, 0L, 4L, 4, 4L, 0L, "PERSISTED", Instant.now(), Instant.now());
		CrdtOperation op = CrdtOperation.insert(
				"c1:1", "file-1", new ElementId(1, "c1"), null, "A");
		RgaOperationEntity existing = new RgaOperationEntity(
				docId, "ws-1", "file-1", 4L, "c1:1", op, "u1", "c1", "inst-1", Instant.now());

		when(documentRepository.findById(docId)).thenReturn(Optional.of(meta));
		when(operationRepository.findByDocumentIdAndOperationId(docId, "c1:1"))
				.thenReturn(Optional.of(existing));

		PersistenceOutcome outcome = service.persistAcceptedOperations(
				"ws-1", "file-1", List.of(op), null, "u1", "c1");

		assertThat(outcome.durable()).isTrue();
		assertThat(outcome.newlyPersistedCount()).isZero();
		assertThat(outcome.duplicateCount()).isEqualTo(1);
		assertThat(outcome.latestPersistedSequence()).isEqualTo(4L);
		verify(operationRepository, never()).save(any());
	}

	@Test
	void persistAcceptedOperationsHandlesConcurrentDuplicateKeyOnSave() {
		String docId = "ws-1:file-1";
		RgaDocumentEntity meta = new RgaDocumentEntity(
				docId, "ws-1", "file-1", "main.ts", "typescript",
				1L, 0L, 1L, 1, 1L, 0L, "PERSISTED", Instant.now(), Instant.now());
		RgaDocumentEntity bumpedMeta = new RgaDocumentEntity(
				docId, "ws-1", "file-1", "main.ts", "typescript",
				1L, 0L, 2L, 2, 1L, 0L, "PERSISTED", Instant.now(), Instant.now());
		CrdtOperation op = CrdtOperation.insert(
				"c1:2", "file-1", new ElementId(2, "c1"), null, "B");
		RgaOperationEntity raceWinner = new RgaOperationEntity(
				docId, "ws-1", "file-1", 2L, "c1:2", op, "u1", "c1", "inst-2", Instant.now());

		when(documentRepository.findById(docId)).thenReturn(Optional.of(meta));
		when(operationRepository.findByDocumentIdAndOperationId(docId, "c1:2"))
				.thenReturn(Optional.empty())
				.thenReturn(Optional.of(raceWinner));
		when(mongoTemplate.findAndModify(
				any(Query.class), any(Update.class), any(FindAndModifyOptions.class), eq(RgaDocumentEntity.class)))
				.thenReturn(bumpedMeta);
		when(operationRepository.save(any(RgaOperationEntity.class)))
				.thenThrow(new DuplicateKeyException("duplicate key (documentId, operationId)"));

		PersistenceOutcome outcome = service.persistAcceptedOperations(
				"ws-1", "file-1", List.of(op), null, "u1", "c1");

		assertThat(outcome.durable()).isTrue();
		assertThat(outcome.duplicateCount()).isEqualTo(1);
		assertThat(outcome.latestPersistedSequence()).isEqualTo(2L);
	}

	@Test
	void saveSnapshotCompactionRejectsStaleBaseSequenceWithoutOverwritingNewerSnapshot() {
		String docId = "ws-1:file-1";
		RgaDocumentEntity meta = new RgaDocumentEntity(
				docId, "ws-1", "file-1", "main.ts", "typescript",
				3L, 50L, 60L, 10, 60L, 0L, "PERSISTED", Instant.now(), Instant.now());
		when(documentRepository.findById(docId)).thenReturn(Optional.of(meta));

		Optional<?> result = service.saveSnapshotCompaction(
				"ws-1", "file-1", 40L, new SnapshotCapture("{}", 40, 40), "u1");

		assertThat(result).isEmpty();
		verify(snapshotRepository, never()).save(any());
		verify(operationRepository, never()).deleteByDocumentIdAndSequenceLessThanEqual(anyString(), eq(40L));
	}

	@Test
	void persistAcceptedOperationsRetriesAndSanitizesCredentialsOnMongoFailure() {
		String docId = "ws-1:file-1";
		when(documentRepository.findById(docId))
				.thenThrow(new DataAccessResourceFailureException(
						"Connection refused to mongodb+srv://admin:SuperSecretPass@cluster0.mongodb.net/sync"));

		CrdtOperation op = CrdtOperation.insert(
				"c1:1", "file-1", new ElementId(1, "c1"), null, "X");

		PersistenceOutcome outcome = service.persistAcceptedOperations(
				"ws-1", "file-1", List.of(op), null, "u1", "c1");

		assertThat(outcome.durable()).isFalse();
		assertThat(outcome.errorMessage()).isNotNull();
		assertThat(outcome.errorMessage()).doesNotContain("SuperSecretPass");
		assertThat(outcome.errorMessage()).doesNotContain("admin:");
		verify(documentRepository, times(2)).findById(docId);
	}
}
