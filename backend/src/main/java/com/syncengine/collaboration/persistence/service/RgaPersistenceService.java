package com.syncengine.collaboration.persistence.service;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.collaboration.persistence.model.RgaDocumentEntity;
import com.syncengine.collaboration.persistence.model.RgaOperationEntity;
import com.syncengine.collaboration.persistence.model.RgaSnapshotEntity;
import com.syncengine.collaboration.persistence.repository.RgaDocumentRepository;
import com.syncengine.collaboration.persistence.repository.RgaOperationRepository;
import com.syncengine.collaboration.persistence.repository.RgaSnapshotRepository;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.serializer.DocumentSerializer;
import com.syncengine.crdt.service.CrdtDocumentSession;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.redis.service.InstanceIdentityService;
import com.syncengine.util.DateTimeUtil;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

/**
 * Durable MongoDB persistence service for Sync Engine's Phase 8–13 custom RGA CRDT engine.
 *
 * <p>Persists every accepted CRDT operation idempotently to {@code rga_operations}, periodically
 * compacts operations into {@link DocumentSerializer} JSON snapshots in {@code rga_snapshots},
 * coordinates sequence allocation and snapshot versions atomically via {@code rga_documents},
 * and recovers exact {@link CrdtDocumentSession} instances across backend restarts and multiple
 * instances without consulting ephemeral Redis state for source-of-truth content.
 */
@Service
public class RgaPersistenceService {

	private static final Logger log = LoggerFactory.getLogger(RgaPersistenceService.class);

	public static final int DEFAULT_SNAPSHOT_COMPACTION_THRESHOLD = 25;
	public static final int RETAINED_SNAPSHOT_VERSIONS = 3;
	private static final int MAX_TRANSIENT_ATTEMPTS = 2;
	private static final long RETRY_BACKOFF_MS = 35L;

	private final RgaDocumentRepository documentRepository;
	private final RgaSnapshotRepository snapshotRepository;
	private final RgaOperationRepository operationRepository;
	private final MongoTemplate mongoTemplate;
	private final DocumentSerializer documentSerializer;
	private final DateTimeUtil dateTimeUtil;
	private final int compactionThreshold;
	private ObjectProvider<InstanceIdentityService> instanceIdentityProvider;
	private ObjectProvider<SyncPerformanceMetrics> syncPerformanceMetricsProvider;

	@Autowired
	public RgaPersistenceService(
			RgaDocumentRepository documentRepository,
			RgaSnapshotRepository snapshotRepository,
			RgaOperationRepository operationRepository,
			MongoTemplate mongoTemplate,
			DocumentSerializer documentSerializer,
			DateTimeUtil dateTimeUtil,
			@Value("${app.rga.snapshot-compaction-threshold:25}") int compactionThreshold) {
		this.documentRepository = documentRepository;
		this.snapshotRepository = snapshotRepository;
		this.operationRepository = operationRepository;
		this.mongoTemplate = mongoTemplate;
		this.documentSerializer = documentSerializer;
		this.dateTimeUtil = dateTimeUtil;
		this.compactionThreshold = Math.max(1, compactionThreshold);
	}

	@Autowired(required = false)
	public void setInstanceIdentityProvider(ObjectProvider<InstanceIdentityService> instanceIdentityProvider) {
		this.instanceIdentityProvider = instanceIdentityProvider;
	}

	@Autowired(required = false)
	public void setSyncPerformanceMetricsProvider(ObjectProvider<SyncPerformanceMetrics> provider) {
		this.syncPerformanceMetricsProvider = provider;
	}

	private SyncPerformanceMetrics resolveMetrics() {
		return syncPerformanceMetricsProvider != null ? syncPerformanceMetricsProvider.getIfAvailable() : null;
	}

	public static String buildDocumentId(String workspaceId, String fileId) {
		return workspaceId + ":" + fileId;
	}

	/**
	 * Initializes durable RGA metadata (and baseline snapshot when initial content is non-empty)
	 * right after a workspace file is created via REST.
	 */
	public void initializeFileBaseline(WorkspaceFile file, String actorUserId) {
		if (file == null) {
			return;
		}
		try {
			RgaDocumentEntity meta = ensureDocumentMetadata(file);
			String initialContent = file.getContent();
			if (meta.getLatestSnapshotVersion() == 0L
					&& initialContent != null
					&& !initialContent.isEmpty()) {
				CrdtDocumentSession seeded = seedSessionFromText(file.getId(), initialContent);
				persistInitialBaselineSnapshotIfAbsent(file, seeded, actorUserId);
			}
		} catch (Exception ex) {
			log.warn("Non-fatal RGA baseline initialization failure for file {}: {}",
					file.getId(), sanitizeError(ex));
		}
	}

	/**
	 * Recovers authoritative RGA CRDT state for a workspace file from MongoDB
	 * ({@code rga_snapshots} + ordered tail {@code rga_operations}). Falls back to seeding
	 * from {@code WorkspaceFile.content} only when no RGA snapshot or operation history exists.
	 */
	public RecoveredDocumentState recoverDocumentSession(WorkspaceFile file) {
		RgaDocumentEntity meta = ensureDocumentMetadata(file);
		String docId = buildDocumentId(file.getWorkspaceId(), file.getId());

		Optional<RgaSnapshotEntity> latestSnapshotOpt =
				snapshotRepository.findTopByDocumentIdOrderBySnapshotVersionDesc(docId);

		long baseSequence = latestSnapshotOpt.map(RgaSnapshotEntity::getBaseSequence).orElse(0L);
		List<RgaOperationEntity> tailOps =
				operationRepository.findByDocumentIdAndSequenceGreaterThanOrderBySequenceAsc(docId, baseSequence);

		if (latestSnapshotOpt.isEmpty() && tailOps.isEmpty()) {
			CrdtDocumentSession seeded = seedSessionFromText(file.getId(), file.getContent());
			if (file.getContent() != null && !file.getContent().isEmpty()) {
				persistInitialBaselineSnapshotIfAbsent(file, seeded, file.getLastModifiedBy());
			}
			return new RecoveredDocumentState(
					seeded,
					seeded.getTotalElementCount(),
					0L,
					file.getRevision(),
					false);
		}

		CrdtDocumentSession recovered;
		long snapshotVersion = 0L;
		if (latestSnapshotOpt.isPresent()) {
			RgaSnapshotEntity snapshot = latestSnapshotOpt.get();
			snapshotVersion = snapshot.getSnapshotVersion();
			recovered = documentSerializer.importJson(snapshot.getSnapshotJson());
		} else {
			recovered = CrdtDocumentSession.create(file.getId(), serverReplicaId(file.getId()));
		}

		long maxReplayedSequence = baseSequence;
		for (RgaOperationEntity opEntity : tailOps) {
			if (opEntity.getOperation() != null) {
				recovered.processor().process(opEntity.getOperation());
			}
			if (opEntity.getSequence() > maxReplayedSequence) {
				maxReplayedSequence = opEntity.getSequence();
			}
		}

		long recoveredSequence = Math.max(meta.getOpSequenceCounter(), maxReplayedSequence);
		if (recoveredSequence == 0L && recovered.getTotalElementCount() > 0) {
			recoveredSequence = recovered.getTotalElementCount();
		}

		return new RecoveredDocumentState(
				recovered,
				recoveredSequence,
				snapshotVersion,
				file.getRevision(),
				true);
	}

	/**
	 * Resolves authoritative visible text for REST {@code GET /files/{id}} if persisted RGA
	 * snapshots or operations exist for this file, avoiding stale content after pure-WebSocket
	 * edits or backend restarts before manual save.
	 */
	public Optional<String> resolvePersistedVisibleText(WorkspaceFile file) {
		if (file == null) {
			return Optional.empty();
		}
		String docId = buildDocumentId(file.getWorkspaceId(), file.getId());
		Optional<RgaDocumentEntity> metaOpt = documentRepository.findById(docId);
		if (metaOpt.isEmpty()) {
			return Optional.empty();
		}
		RgaDocumentEntity meta = metaOpt.get();
		if (meta.getLatestSnapshotVersion() == 0L && meta.getOpSequenceCounter() == 0L) {
			return Optional.empty();
		}
		RecoveredDocumentState recovered = recoverDocumentSession(file);
		if (!recovered.recoveredFromRgaStore()) {
			return Optional.empty();
		}
		return Optional.of(recovered.crdtSession().getVisibleText());
	}

	/**
	 * Persists a batch of newly accepted CRDT operations idempotently to {@code rga_operations},
	 * retrying transient MongoDB failures within bounded limits, and triggers snapshot compaction
	 * when uncompacted operation count crosses the configured threshold.
	 */
	public PersistenceOutcome persistAcceptedOperations(
			String workspaceId,
			String fileId,
			List<CrdtOperation> operations,
			Supplier<SnapshotCapture> snapshotSupplier,
			String senderUserId,
			String senderConnectionId) {
		if (operations == null || operations.isEmpty()) {
			return PersistenceOutcome.noOp();
		}

		String sourceInstanceId = resolveInstanceId();
		Exception lastFailure = null;
		SyncPerformanceMetrics metrics = resolveMetrics();
		long startedNanos = System.nanoTime();

		for (int attempt = 1; attempt <= MAX_TRANSIENT_ATTEMPTS; attempt++) {
			try {
				PersistenceOutcome outcome = doPersistOperationsAttempt(
						workspaceId,
						fileId,
						operations,
						snapshotSupplier,
						senderUserId,
						senderConnectionId,
						sourceInstanceId);
				if (metrics != null) {
					metrics.recordMongoPersistNanos(
							System.nanoTime() - startedNanos,
							outcome.newlyPersistedCount(),
							operations.size());
				}
				return outcome;
			} catch (DataAccessException ex) {
				lastFailure = ex;
				if (metrics != null) {
					metrics.recordPersistenceRetry();
				}
				log.warn(
						"MongoDB persistence attempt {}/{} failed for doc {}:{}: {}",
						attempt, MAX_TRANSIENT_ATTEMPTS, workspaceId, fileId, sanitizeError(ex));
				if (attempt < MAX_TRANSIENT_ATTEMPTS) {
					sleepQuietly(RETRY_BACKOFF_MS);
				}
			} catch (Exception ex) {
				lastFailure = ex;
				log.error(
						"Non-retryable persistence error for doc {}:{}: {}",
						workspaceId, fileId, sanitizeError(ex));
				break;
			}
		}

		if (metrics != null) {
			metrics.recordPersistenceFailure();
		}
		markPersistenceFailureBestEffort(workspaceId, fileId);
		String reason = lastFailure != null ? sanitizeError(lastFailure) : "MongoDB write failure";
		return PersistenceOutcome.failed(reason);
	}

	/**
	 * Persists a compacted RGA snapshot only if {@code baseSequence} advances past the latest
	 * committed snapshot sequence in MongoDB, preventing stale instances from overwriting newer
	 * snapshots.
	 */
	public Optional<RgaSnapshotEntity> saveSnapshotCompaction(
			String workspaceId,
			String fileId,
			long baseSequence,
			SnapshotCapture snapshotCapture,
			String createdBy) {
		if (snapshotCapture == null || snapshotCapture.snapshotJson() == null) {
			return Optional.empty();
		}
		String docId = buildDocumentId(workspaceId, fileId);
		RgaDocumentEntity meta = documentRepository.findById(docId).orElse(null);
		if (meta == null) {
			return Optional.empty();
		}

		if (baseSequence <= meta.getLatestSnapshotSequence() || baseSequence > meta.getOpSequenceCounter()) {
			return Optional.empty();
		}

		Instant now = dateTimeUtil.nowUtc();
		Query claimQuery = Query.query(
				Criteria.where("_id").is(docId).and("latestSnapshotSequence").lt(baseSequence));
		Update claimUpdate = new Update()
				.inc("latestSnapshotVersion", 1L)
				.set("latestSnapshotSequence", baseSequence)
				.set("lastVisibleLength", snapshotCapture.visibleLength())
				.set("updatedAt", now);

		RgaDocumentEntity claimed = mongoTemplate.findAndModify(
				claimQuery,
				claimUpdate,
				FindAndModifyOptions.options().returnNew(true),
				RgaDocumentEntity.class);
		if (claimed == null) {
			return Optional.empty();
		}

		RgaSnapshotEntity snapshot = new RgaSnapshotEntity(
				docId,
				workspaceId,
				fileId,
				claimed.getLatestSnapshotVersion(),
				baseSequence,
				snapshotCapture.snapshotJson(),
				snapshotCapture.elementCount(),
				snapshotCapture.visibleLength(),
				createdBy,
				now);
		RgaSnapshotEntity savedSnapshot = saveSnapshotIdempotently(docId, snapshot);

		operationRepository.deleteByDocumentIdAndSequenceLessThanEqual(docId, baseSequence);
		long minRetainedVersion = claimed.getLatestSnapshotVersion() - RETAINED_SNAPSHOT_VERSIONS + 1L;
		if (minRetainedVersion > 1L) {
			snapshotRepository.deleteByDocumentIdAndSnapshotVersionLessThan(docId, minRetainedVersion);
		}

		int remaining = (int) Math.max(0L, claimed.getOpSequenceCounter() - baseSequence);
		mongoTemplate.updateFirst(
				Query.query(Criteria.where("_id").is(docId).and("latestSnapshotSequence").is(baseSequence)),
				new Update().set("uncompactedOpCount", remaining).set("updatedAt", now),
				RgaDocumentEntity.class);

		return Optional.of(savedSnapshot);
	}

	/**
	 * Synchronizes durable RGA metadata/snapshot after REST {@code saveFileContent} or
	 * {@code materializeFileContent}. Preserves existing RGA structure and ElementIds when visible
	 * text matches; records a new baseline snapshot if an external REST write overrode content.
	 */
	public void synchronizeFromRestSave(WorkspaceFile savedFile, String actorUserId, boolean forceBaselineReset) {
		if (savedFile == null) {
			return;
		}
		RgaDocumentEntity meta = ensureDocumentMetadata(savedFile);
		String docId = buildDocumentId(savedFile.getWorkspaceId(), savedFile.getId());
		Instant now = dateTimeUtil.nowUtc();

		boolean matchesCurrentRga = false;
		if (!forceBaselineReset && (meta.getLatestSnapshotVersion() > 0L || meta.getOpSequenceCounter() > 0L)) {
			RecoveredDocumentState current = recoverDocumentSession(savedFile);
			String currentVisible = current.crdtSession().getVisibleText();
			String targetContent = savedFile.getContent() != null ? savedFile.getContent() : "";
			matchesCurrentRga = currentVisible.equals(targetContent);
		}

		if (matchesCurrentRga) {
			mongoTemplate.updateFirst(
					Query.query(Criteria.where("_id").is(docId)),
					new Update()
							.set("documentName", savedFile.getName())
							.set("language", savedFile.getLanguage())
							.set("lastMaterializedRevision", savedFile.getRevision())
							.set("lastPersistenceStatus", "PERSISTED")
							.set("updatedAt", now),
					RgaDocumentEntity.class);
			return;
		}

		// External REST content update or materialize override: advance snapshot atomically
		CrdtDocumentSession replacement = seedSessionFromText(savedFile.getId(), savedFile.getContent());
		String snapshotJson = documentSerializer.exportJson(replacement);

		Query claimQuery = Query.query(Criteria.where("_id").is(docId));
		Update claimUpdate = new Update()
				.inc("latestSnapshotVersion", 1L)
				.inc("opSequenceCounter", 1L)
				.set("documentName", savedFile.getName())
				.set("language", savedFile.getLanguage())
				.set("lastMaterializedRevision", savedFile.getRevision())
				.set("lastVisibleLength", replacement.getVisibleLength())
				.set("uncompactedOpCount", 0)
				.set("lastPersistenceStatus", "PERSISTED")
				.set("updatedAt", now);

		RgaDocumentEntity updated = mongoTemplate.findAndModify(
				claimQuery,
				claimUpdate,
				FindAndModifyOptions.options().returnNew(true),
				RgaDocumentEntity.class);
		if (updated == null) {
			return;
		}

		long baseSeq = updated.getOpSequenceCounter();
		mongoTemplate.updateFirst(
				Query.query(Criteria.where("_id").is(docId)
						.and("latestSnapshotVersion").is(updated.getLatestSnapshotVersion())),
				new Update().set("latestSnapshotSequence", baseSeq),
				RgaDocumentEntity.class);

		RgaSnapshotEntity snapshot = new RgaSnapshotEntity(
				docId,
				savedFile.getWorkspaceId(),
				savedFile.getId(),
				updated.getLatestSnapshotVersion(),
				baseSeq,
				snapshotJson,
				replacement.getTotalElementCount(),
				replacement.getVisibleLength(),
				actorUserId,
				now);
		saveSnapshotIdempotently(docId, snapshot);
		operationRepository.deleteByDocumentIdAndSequenceLessThanEqual(docId, baseSeq);
	}

	public void renameDocumentMetadata(WorkspaceFile renamedFile) {
		if (renamedFile == null) {
			return;
		}
		String docId = buildDocumentId(renamedFile.getWorkspaceId(), renamedFile.getId());
		mongoTemplate.updateFirst(
				Query.query(Criteria.where("_id").is(docId)),
				new Update()
						.set("documentName", renamedFile.getName())
						.set("language", renamedFile.getLanguage())
						.set("updatedAt", dateTimeUtil.nowUtc()),
				RgaDocumentEntity.class);
	}

	public void deleteByWorkspaceId(String workspaceId) {
		operationRepository.deleteByWorkspaceId(workspaceId);
		snapshotRepository.deleteByWorkspaceId(workspaceId);
		documentRepository.deleteByWorkspaceId(workspaceId);
	}

	public void deleteByWorkspaceIdAndFileIds(String workspaceId, Collection<String> fileIds) {
		if (fileIds == null || fileIds.isEmpty()) {
			return;
		}
		operationRepository.deleteByWorkspaceIdAndFileIdIn(workspaceId, fileIds);
		snapshotRepository.deleteByWorkspaceIdAndFileIdIn(workspaceId, fileIds);
		documentRepository.deleteByWorkspaceIdAndFileIdIn(workspaceId, fileIds);
	}

	public int getCompactionThreshold() {
		return compactionThreshold;
	}

	private PersistenceOutcome doPersistOperationsAttempt(
			String workspaceId,
			String fileId,
			List<CrdtOperation> operations,
			Supplier<SnapshotCapture> snapshotSupplier,
			String senderUserId,
			String senderConnectionId,
			String sourceInstanceId) {
		String docId = buildDocumentId(workspaceId, fileId);
		RgaDocumentEntity latestMeta = ensureMinimalDocumentMetadata(workspaceId, fileId);
		long lastSequence = latestMeta.getOpSequenceCounter();
		int duplicateCount = 0;
		int newlyPersistedCount = 0;

		// 1. Batched idempotency lookup for >1 ops; single lookup keeps 1-op path direct
		Map<String, RgaOperationEntity> existingById = new HashMap<>();
		if (operations.size() == 1) {
			CrdtOperation singleOp = operations.get(0);
			operationRepository.findByDocumentIdAndOperationId(docId, singleOp.operationId())
					.ifPresent(found -> existingById.put(found.getOperationId(), found));
		} else {
			List<String> requestedOpIds = new ArrayList<>(operations.size());
			for (CrdtOperation op : operations) {
				requestedOpIds.add(op.operationId());
			}
			for (RgaOperationEntity existing : operationRepository.findByDocumentIdAndOperationIdIn(docId, requestedOpIds)) {
				existingById.put(existing.getOperationId(), existing);
			}
		}
		for (RgaOperationEntity existing : existingById.values()) {
			lastSequence = Math.max(lastSequence, existing.getSequence());
		}

		List<CrdtOperation> newOps = new ArrayList<>(operations.size());
		Set<String> seenInBatch = new HashSet<>(operations.size());
		for (CrdtOperation op : operations) {
			if (existingById.containsKey(op.operationId()) || !seenInBatch.add(op.operationId())) {
				duplicateCount++;
			} else {
				newOps.add(op);
			}
		}

		if (!newOps.isEmpty()) {
			Instant now = dateTimeUtil.nowUtc();
			int batchSize = newOps.size();
			// 2. Single atomic sequence block reservation for the entire batch
			RgaDocumentEntity allocated = mongoTemplate.findAndModify(
					Query.query(Criteria.where("_id").is(docId)),
					new Update()
							.inc("opSequenceCounter", (long) batchSize)
							.inc("uncompactedOpCount", batchSize)
							.set("lastPersistenceStatus", "PERSISTED")
							.set("updatedAt", now),
					FindAndModifyOptions.options().returnNew(true),
					RgaDocumentEntity.class);

			if (allocated == null) {
				throw new IllegalStateException("RGA document metadata could not be allocated for " + docId);
			}
			latestMeta = allocated;
			long startSequence = allocated.getOpSequenceCounter() - batchSize + 1L;
			List<RgaOperationEntity> entities = new ArrayList<>(batchSize);
			for (int i = 0; i < batchSize; i++) {
				CrdtOperation op = newOps.get(i);
				entities.add(new RgaOperationEntity(
						docId,
						workspaceId,
						fileId,
						startSequence + i,
						op.operationId(),
						op,
						senderUserId,
						senderConnectionId,
						sourceInstanceId,
						now));
			}

			// 3. Single batched insert into rga_operations (1 MongoDB RTT instead of N RTTs)
			try {
				if (entities.size() == 1) {
					operationRepository.save(entities.get(0));
				} else {
					mongoTemplate.insert(entities, RgaOperationEntity.class);
				}
				newlyPersistedCount += entities.size();
				lastSequence = Math.max(lastSequence, allocated.getOpSequenceCounter());
			} catch (DuplicateKeyException bulkRaceEx) {
				// Concurrent instance race: fall back safely to per-item idempotent save
				for (RgaOperationEntity entity : entities) {
					try {
						operationRepository.save(entity);
						newlyPersistedCount++;
						lastSequence = Math.max(lastSequence, entity.getSequence());
					} catch (DuplicateKeyException dupEx) {
						Optional<RgaOperationEntity> concurrentExisting =
								operationRepository.findByDocumentIdAndOperationId(docId, entity.getOperationId());
						if (concurrentExisting.isPresent()) {
							duplicateCount++;
							lastSequence = Math.max(lastSequence, concurrentExisting.get().getSequence());
						} else {
							throw dupEx;
						}
					}
				}
			}
		}

		long snapshotVersion = latestMeta.getLatestSnapshotVersion();
		boolean compacted = false;
		if (newlyPersistedCount > 0
				&& latestMeta.getUncompactedOpCount() >= compactionThreshold
				&& snapshotSupplier != null) {
			SnapshotCapture capture = snapshotSupplier.get();
			if (capture != null) {
				long compactionStart = System.nanoTime();
				Optional<RgaSnapshotEntity> compactedSnap = saveSnapshotCompaction(
						workspaceId,
						fileId,
						lastSequence,
						capture,
						senderUserId != null ? senderUserId : sourceInstanceId);
				if (compactedSnap.isPresent()) {
					snapshotVersion = compactedSnap.get().getSnapshotVersion();
					compacted = true;
					SyncPerformanceMetrics metrics = resolveMetrics();
					if (metrics != null) {
						metrics.recordCompactionNanos(System.nanoTime() - compactionStart);
					}
				}
			}
		}

		return new PersistenceOutcome(
				true,
				newlyPersistedCount,
				duplicateCount,
				lastSequence,
				snapshotVersion,
				compacted,
				null);
	}

	private void persistInitialBaselineSnapshotIfAbsent(
			WorkspaceFile file,
			CrdtDocumentSession seededSession,
			String actorUserId) {
		String docId = buildDocumentId(file.getWorkspaceId(), file.getId());
		Instant now = dateTimeUtil.nowUtc();
		RgaDocumentEntity claimed = mongoTemplate.findAndModify(
				Query.query(Criteria.where("_id").is(docId).and("latestSnapshotVersion").is(0L)),
				new Update()
						.set("latestSnapshotVersion", 1L)
						.set("latestSnapshotSequence", 0L)
						.set("lastVisibleLength", seededSession.getVisibleLength())
						.set("lastPersistenceStatus", "SEEDED")
						.set("updatedAt", now),
				FindAndModifyOptions.options().returnNew(true),
				RgaDocumentEntity.class);
		if (claimed == null) {
			return;
		}
		RgaSnapshotEntity baseline = new RgaSnapshotEntity(
				docId,
				file.getWorkspaceId(),
				file.getId(),
				1L,
				0L,
				documentSerializer.exportJson(seededSession),
				seededSession.getTotalElementCount(),
				seededSession.getVisibleLength(),
				actorUserId != null ? actorUserId : "system",
				now);
		saveSnapshotIdempotently(docId, baseline);
	}

	private RgaSnapshotEntity saveSnapshotIdempotently(String docId, RgaSnapshotEntity candidate) {
		try {
			return snapshotRepository.save(candidate);
		} catch (DuplicateKeyException dup) {
			return snapshotRepository.findTopByDocumentIdOrderBySnapshotVersionDesc(docId)
					.orElseThrow(() -> dup);
		}
	}

	private RgaDocumentEntity ensureDocumentMetadata(WorkspaceFile file) {
		String docId = buildDocumentId(file.getWorkspaceId(), file.getId());
		Optional<RgaDocumentEntity> existing = documentRepository.findById(docId);
		if (existing.isPresent()) {
			return existing.get();
		}
		Instant now = dateTimeUtil.nowUtc();
		long visibleLen = file.getContent() != null ? file.getContent().length() : 0L;
		RgaDocumentEntity created = new RgaDocumentEntity(
				docId,
				file.getWorkspaceId(),
				file.getId(),
				file.getName(),
				file.getLanguage(),
				0L,
				0L,
				0L,
				0,
				visibleLen,
				file.getRevision(),
				"SEEDED",
				now,
				now);
		try {
			return documentRepository.save(created);
		} catch (DuplicateKeyException dup) {
			return documentRepository.findById(docId)
					.orElseThrow(() -> new IllegalStateException("Concurrent RGA document creation failed for " + docId));
		}
	}

	private RgaDocumentEntity ensureMinimalDocumentMetadata(String workspaceId, String fileId) {
		String docId = buildDocumentId(workspaceId, fileId);
		Optional<RgaDocumentEntity> existing = documentRepository.findById(docId);
		if (existing.isPresent()) {
			return existing.get();
		}
		Instant now = dateTimeUtil.nowUtc();
		RgaDocumentEntity created = new RgaDocumentEntity(
				docId,
				workspaceId,
				fileId,
				fileId,
				null,
				0L,
				0L,
				0L,
				0,
				0L,
				0L,
				"SEEDED",
				now,
				now);
		try {
			return documentRepository.save(created);
		} catch (DuplicateKeyException dup) {
			return documentRepository.findById(docId)
					.orElseThrow(() -> new IllegalStateException("Concurrent RGA metadata init failed for " + docId));
		}
	}

	private void markPersistenceFailureBestEffort(String workspaceId, String fileId) {
		try {
			String docId = buildDocumentId(workspaceId, fileId);
			mongoTemplate.updateFirst(
					Query.query(Criteria.where("_id").is(docId)),
					new Update()
							.set("lastPersistenceStatus", "PERSISTENCE_FAILED")
							.set("updatedAt", dateTimeUtil.nowUtc()),
					RgaDocumentEntity.class);
		} catch (Exception ignored) {
			// Ignore secondary error while reporting MongoDB unavailability
		}
	}

	private CrdtDocumentSession seedSessionFromText(String fileId, String initialContent) {
		CrdtDocumentSession session = CrdtDocumentSession.create(fileId, serverReplicaId(fileId));
		if (initialContent != null && !initialContent.isEmpty()) {
			session.insert(0, initialContent);
		}
		return session;
	}

	private String serverReplicaId(String fileId) {
		return "server-" + fileId;
	}

	private String resolveInstanceId() {
		InstanceIdentityService identityService =
				instanceIdentityProvider != null ? instanceIdentityProvider.getIfAvailable() : null;
		return identityService != null ? identityService.getInstanceId() : "local-instance";
	}

	private static String sanitizeError(Exception ex) {
		String msg = ex.getMessage();
		if (msg == null || msg.isBlank()) {
			return ex.getClass().getSimpleName();
		}
		// Never expose connection URIs or credentials in logs or acks
		String stripped = msg.replaceAll("mongodb(\\+srv)?://[^\\s]+", "[mongodb-uri]");
		return stripped.length() > 180 ? stripped.substring(0, 180) + "..." : stripped;
	}

	private static void sleepQuietly(long millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
		}
	}

	public record RecoveredDocumentState(
			CrdtDocumentSession crdtSession,
			long serverSequence,
			long snapshotVersion,
			long fileRevision,
			boolean recoveredFromRgaStore) {
	}

	public record SnapshotCapture(
			String snapshotJson,
			int elementCount,
			int visibleLength) {
	}

	public record PersistenceOutcome(
			boolean durable,
			int newlyPersistedCount,
			int duplicateCount,
			long latestPersistedSequence,
			long snapshotVersion,
			boolean compacted,
			String errorMessage) {

		public static PersistenceOutcome noOp() {
			return new PersistenceOutcome(true, 0, 0, 0L, 0L, false, null);
		}

		public static PersistenceOutcome failed(String errorMessage) {
			return new PersistenceOutcome(false, 0, 0, 0L, 0L, false, errorMessage);
		}
	}
}
