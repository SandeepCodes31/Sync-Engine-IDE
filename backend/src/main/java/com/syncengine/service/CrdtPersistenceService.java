package com.syncengine.service;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.model.CrdtDocumentMetadata;
import com.syncengine.model.CrdtSnapshot;
import com.syncengine.model.CrdtUpdateRecord;
import com.syncengine.repository.CrdtDocumentMetadataRepository;
import com.syncengine.repository.CrdtSnapshotRepository;
import com.syncengine.repository.CrdtUpdateRecordRepository;
import com.syncengine.util.DateTimeUtil;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

@Service
public class CrdtPersistenceService {

	private static final Logger log = LoggerFactory.getLogger(CrdtPersistenceService.class);
	public static final int SNAPSHOT_COMPACTION_THRESHOLD = 25;
	private static final long SEED_OWNERSHIP_LEASE_SECONDS = 5L;
	private static final int MAX_RECENT_UPDATES_PER_DOC = 256;
	private static final long RECENT_CACHE_TTL_MS = 60_000L;

	private final CrdtDocumentMetadataRepository metadataRepository;
	private final CrdtUpdateRecordRepository updateRepository;
	private final CrdtSnapshotRepository snapshotRepository;
	private final MongoTemplate mongoTemplate;
	private final DateTimeUtil dateTimeUtil;
	private ObjectProvider<SyncPerformanceMetrics> metricsProvider;
	private final ConcurrentHashMap<String, Map<String, CachedPersistedEntry>> recentPersistedByDoc =
			new ConcurrentHashMap<>();

	public CrdtPersistenceService(
			CrdtDocumentMetadataRepository metadataRepository,
			CrdtUpdateRecordRepository updateRepository,
			CrdtSnapshotRepository snapshotRepository,
			MongoTemplate mongoTemplate,
			DateTimeUtil dateTimeUtil) {
		this.metadataRepository = metadataRepository;
		this.updateRepository = updateRepository;
		this.snapshotRepository = snapshotRepository;
		this.mongoTemplate = mongoTemplate;
		this.dateTimeUtil = dateTimeUtil;
	}

	@Autowired(required = false)
	public void setMetricsProvider(ObjectProvider<SyncPerformanceMetrics> metricsProvider) {
		this.metricsProvider = metricsProvider;
	}

	public static String buildDocumentId(String workspaceId, String fileId) {
		return workspaceId + ":" + fileId;
	}

	public CrdtDocumentMetadata ensureDocumentMetadata(String workspaceId, String fileId) {
		String docId = buildDocumentId(workspaceId, fileId);
		Optional<CrdtDocumentMetadata> existing = metadataRepository.findById(docId);
		if (existing.isPresent()) {
			return existing.get();
		}
		Instant now = dateTimeUtil.nowUtc();
		CrdtDocumentMetadata created = new CrdtDocumentMetadata(docId, workspaceId, fileId, false, now, now);
		try {
			return metadataRepository.save(created);
		} catch (DuplicateKeyException ex) {
			return metadataRepository.findById(docId).orElseThrow(() -> ex);
		}
	}

	public boolean claimInitialSeedOwnership(String workspaceId, String fileId) {
		String docId = buildDocumentId(workspaceId, fileId);
		ensureDocumentMetadata(workspaceId, fileId);
		Instant now = dateTimeUtil.nowUtc();
		Instant staleLeaseCutoff = now.minusSeconds(SEED_OWNERSHIP_LEASE_SECONDS);
		Query query = Query.query(new Criteria().andOperator(
				Criteria.where("_id").is(docId),
				new Criteria().orOperator(
						Criteria.where("initialized").is(false),
						new Criteria().andOperator(
								Criteria.where("updateSequence").lte(0L),
								Criteria.where("latestSnapshotVersion").lte(0L),
								Criteria.where("updatedAt").lt(staleLeaseCutoff)))));
		Update update = new Update()
				.set("initialized", true)
				.set("updatedAt", now);
		CrdtDocumentMetadata updated = mongoTemplate.findAndModify(
				query,
				update,
				FindAndModifyOptions.options().returnNew(true),
				CrdtDocumentMetadata.class);
		return updated != null;
	}

	public RecoveryState loadRecoveryState(String workspaceId, String fileId) {
		String docId = buildDocumentId(workspaceId, fileId);
		CrdtDocumentMetadata metadata = ensureDocumentMetadata(workspaceId, fileId);
		Optional<CrdtSnapshot> latestSnapshot =
				snapshotRepository.findTopByDocumentIdOrderBySnapshotVersionDesc(docId);
		long afterSequence = latestSnapshot.map(CrdtSnapshot::getBaseSequence).orElse(0L);
		List<CrdtUpdateRecord> pendingUpdates =
				updateRepository.findByDocumentIdAndSequenceGreaterThanOrderBySequenceAsc(docId, afterSequence);
		return new RecoveryState(metadata, latestSnapshot.orElse(null), pendingUpdates);
	}

	public Optional<PersistedUpdateResult> lookupRecentPersisted(String docId, String updateId) {
		if (docId == null || updateId == null) {
			return Optional.empty();
		}
		Map<String, CachedPersistedEntry> docMap = recentPersistedByDoc.get(docId);
		if (docMap == null) {
			return Optional.empty();
		}
		CachedPersistedEntry entry = docMap.get(updateId);
		if (entry == null) {
			return Optional.empty();
		}
		if ((System.currentTimeMillis() - entry.cachedAtMs()) > RECENT_CACHE_TTL_MS) {
			docMap.remove(updateId);
			return Optional.empty();
		}
		return Optional.of(entry.result());
	}

	private void cacheRecentPersisted(String docId, PersistedUpdateResult result) {
		if (docId == null || result == null || result.record() == null) {
			return;
		}
		Map<String, CachedPersistedEntry> docMap = recentPersistedByDoc.computeIfAbsent(
				docId,
				ignored -> Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
					@Override
					protected boolean removeEldestEntry(Map.Entry<String, CachedPersistedEntry> eldest) {
						return size() > MAX_RECENT_UPDATES_PER_DOC;
					}
				}));
		docMap.put(
				result.record().getUpdateId(),
				new CachedPersistedEntry(
						new PersistedUpdateResult(
								result.record(),
								result.latestSnapshotVersion(),
								result.snapshotRecommended(),
								true),
						System.currentTimeMillis()));
	}

	private CrdtDocumentMetadata allocateSequenceBatchAtomic(
			String workspaceId,
			String fileId,
			int count,
			Instant now) {
		String docId = buildDocumentId(workspaceId, fileId);
		Query seqQuery = Query.query(Criteria.where("_id").is(docId));
		Update seqUpdate = new Update()
				.inc("updateSequence", (long) count)
				.inc("uncompactedUpdateCount", count)
				.set("initialized", true)
				.set("updatedAt", now)
				.setOnInsert("workspaceId", workspaceId)
				.setOnInsert("fileId", fileId)
				.setOnInsert("latestSnapshotVersion", 0L)
				.setOnInsert("latestSnapshotSequence", 0L)
				.setOnInsert("materializedSequence", 0L)
				.setOnInsert("createdAt", now);
		FindAndModifyOptions opts = FindAndModifyOptions.options().returnNew(true).upsert(true);
		try {
			CrdtDocumentMetadata meta = mongoTemplate.findAndModify(
					seqQuery, seqUpdate, opts, CrdtDocumentMetadata.class);
			if (meta == null) {
				throw new IllegalStateException("CRDT document metadata could not be allocated");
			}
			return meta;
		} catch (DuplicateKeyException ex) {
			CrdtDocumentMetadata retryMeta = mongoTemplate.findAndModify(
					seqQuery,
					new Update()
							.inc("updateSequence", (long) count)
							.inc("uncompactedUpdateCount", count)
							.set("initialized", true)
							.set("updatedAt", now),
					FindAndModifyOptions.options().returnNew(true),
					CrdtDocumentMetadata.class);
			if (retryMeta == null) {
				throw new IllegalStateException("CRDT document metadata could not be allocated", ex);
			}
			return retryMeta;
		}
	}

	public PersistedUpdateResult appendUpdate(
			String workspaceId,
			String fileId,
			String updateId,
			byte[] updatePayload,
			String senderId,
			String clientSessionId) {
		long startedNanos = System.nanoTime();
		String docId = buildDocumentId(workspaceId, fileId);

		Optional<CrdtUpdateRecord> existingDuplicate =
				updateRepository.findByDocumentIdAndUpdateId(docId, updateId);
		if (existingDuplicate.isPresent()) {
			CrdtDocumentMetadata meta = metadataRepository.findById(docId)
					.orElseGet(() -> ensureDocumentMetadata(workspaceId, fileId));
			if (metricsProvider != null) {
				metricsProvider.ifAvailable(
						m -> m.recordMongoPersistNanos(System.nanoTime() - startedNanos, 0, 1));
			}
			PersistedUpdateResult dupResult = new PersistedUpdateResult(
					existingDuplicate.get(),
					meta.getLatestSnapshotVersion(),
					meta.getUncompactedUpdateCount() >= SNAPSHOT_COMPACTION_THRESHOLD,
					true);
			cacheRecentPersisted(docId, dupResult);
			return dupResult;
		}

		Instant now = dateTimeUtil.nowUtc();
		CrdtDocumentMetadata updatedMeta = allocateSequenceBatchAtomic(workspaceId, fileId, 1, now);

		long assignedSequence = updatedMeta.getUpdateSequence();
		CrdtUpdateRecord record = new CrdtUpdateRecord(
				docId,
				workspaceId,
				fileId,
				assignedSequence,
				updateId,
				updatePayload,
				senderId,
				clientSessionId,
				now);

		try {
			CrdtUpdateRecord saved = updateRepository.save(record);
			long elapsedNanos = System.nanoTime() - startedNanos;
			if (metricsProvider != null) {
				metricsProvider.ifAvailable(m -> m.recordMongoPersistNanos(elapsedNanos, 1, 1));
			}
			if (log.isDebugEnabled()) {
				log.debug(
						"Persisted Yjs update doc={} updateId={} seq={} bytes={} mongoMs={}",
						docId,
						updateId,
						assignedSequence,
						updatePayload != null ? updatePayload.length : 0,
						elapsedNanos / 1_000_000.0);
			}
			boolean snapshotRecommended =
					updatedMeta.getUncompactedUpdateCount() >= SNAPSHOT_COMPACTION_THRESHOLD;
			PersistedUpdateResult fresh = new PersistedUpdateResult(
					saved,
					updatedMeta.getLatestSnapshotVersion(),
					snapshotRecommended,
					false);
			cacheRecentPersisted(docId, fresh);
			return fresh;
		} catch (DuplicateKeyException ex) {
			Optional<CrdtUpdateRecord> concurrentDuplicate =
					updateRepository.findByDocumentIdAndUpdateId(docId, updateId);
			if (concurrentDuplicate.isPresent()) {
				if (metricsProvider != null) {
					metricsProvider.ifAvailable(
							m -> m.recordMongoPersistNanos(System.nanoTime() - startedNanos, 0, 1));
				}
				PersistedUpdateResult dupResult = new PersistedUpdateResult(
						concurrentDuplicate.get(),
						updatedMeta.getLatestSnapshotVersion(),
						updatedMeta.getUncompactedUpdateCount() >= SNAPSHOT_COMPACTION_THRESHOLD,
						true);
				cacheRecentPersisted(docId, dupResult);
				return dupResult;
			}
			if (metricsProvider != null) {
				metricsProvider.ifAvailable(SyncPerformanceMetrics::recordPersistenceFailure);
			}
			throw ex;
		}
	}

	/**
	 * Coalescing, ordered persistence path for live WebSocket edits:
	 * allocates monotonic sequences in 1 atomic MongoDB round-trip, invokes {@code onSequencesAssigned}
	 * immediately so peers receive {@code DOCUMENT_UPDATE} without waiting for record insertion,
	 * then durably persists all records in 1 bulk insert before returning.
	 */
	public List<PersistedUpdateResult> appendUpdatesBatch(
			String workspaceId,
			String fileId,
			List<BatchAppendItem> items,
			Consumer<List<AssignedSequenceInfo>> onSequencesAssigned) {
		if (items == null || items.isEmpty()) {
			return List.of();
		}
		long startedNanos = System.nanoTime();
		String docId = buildDocumentId(workspaceId, fileId);
		Instant now = dateTimeUtil.nowUtc();

		List<PersistedUpdateResult> preCached = new ArrayList<>(items.size());
		List<Integer> freshIndexes = new ArrayList<>(items.size());
		for (int i = 0; i < items.size(); i++) {
			Optional<PersistedUpdateResult> cached = lookupRecentPersisted(docId, items.get(i).updateId());
			if (cached.isPresent()) {
				preCached.add(cached.get());
			} else {
				preCached.add(null);
				freshIndexes.add(i);
			}
		}

		if (freshIndexes.isEmpty()) {
			if (onSequencesAssigned != null) {
				List<AssignedSequenceInfo> dupInfos = preCached.stream()
						.map(res -> new AssignedSequenceInfo(res.record().getSequence(), true))
						.toList();
				onSequencesAssigned.accept(dupInfos);
			}
			if (metricsProvider != null) {
				metricsProvider.ifAvailable(
						m -> m.recordMongoPersistNanos(System.nanoTime() - startedNanos, 0, items.size()));
			}
			return preCached;
		}

		CrdtDocumentMetadata updatedMeta =
				allocateSequenceBatchAtomic(workspaceId, fileId, freshIndexes.size(), now);
		long endSeq = updatedMeta.getUpdateSequence();
		long firstSeq = endSeq - freshIndexes.size() + 1L;
		long snapshotVersion = updatedMeta.getLatestSnapshotVersion();
		boolean snapshotRecommended =
				updatedMeta.getUncompactedUpdateCount() >= SNAPSHOT_COMPACTION_THRESHOLD;

		List<AssignedSequenceInfo> assignedInfos = new ArrayList<>(items.size());
		List<CrdtUpdateRecord> toInsert = new ArrayList<>(freshIndexes.size());
		int freshOrdinal = 0;
		for (int i = 0; i < items.size(); i++) {
			PersistedUpdateResult existing = preCached.get(i);
			if (existing != null) {
				assignedInfos.add(new AssignedSequenceInfo(existing.record().getSequence(), true));
			} else {
				BatchAppendItem item = items.get(i);
				long seq = firstSeq + freshOrdinal++;
				assignedInfos.add(new AssignedSequenceInfo(seq, false));
				toInsert.add(new CrdtUpdateRecord(
						docId,
						workspaceId,
						fileId,
						seq,
						item.updateId(),
						item.updatePayload(),
						item.senderId(),
						item.clientSessionId(),
						now));
			}
		}

		if (onSequencesAssigned != null) {
			onSequencesAssigned.accept(assignedInfos);
		}

		List<CrdtUpdateRecord> insertedRecords;
		try {
			if (toInsert.size() == 1) {
				insertedRecords = List.of(updateRepository.save(toInsert.get(0)));
			} else {
				insertedRecords = new ArrayList<>(mongoTemplate.insertAll(toInsert));
			}
		} catch (DuplicateKeyException dupEx) {
			// Safe per-item fallback if an old updateId outside the 60s cache was replayed
			insertedRecords = new ArrayList<>(toInsert.size());
			for (CrdtUpdateRecord candidate : toInsert) {
				Optional<CrdtUpdateRecord> existingDup =
						updateRepository.findByDocumentIdAndUpdateId(docId, candidate.getUpdateId());
				if (existingDup.isPresent()) {
					insertedRecords.add(existingDup.get());
				} else {
					try {
						insertedRecords.add(updateRepository.save(candidate));
					} catch (DuplicateKeyException raceEx) {
						insertedRecords.add(updateRepository
								.findByDocumentIdAndUpdateId(docId, candidate.getUpdateId())
								.orElseThrow(() -> raceEx));
					}
				}
			}
		}

		long elapsedNanos = System.nanoTime() - startedNanos;
		if (metricsProvider != null) {
			int newlyPersisted = toInsert.size();
			metricsProvider.ifAvailable(
					m -> m.recordMongoPersistNanos(elapsedNanos, newlyPersisted, items.size()));
		}

		List<PersistedUpdateResult> finalResults = new ArrayList<>(items.size());
		int insertIdx = 0;
		for (int i = 0; i < items.size(); i++) {
			PersistedUpdateResult cached = preCached.get(i);
			if (cached != null) {
				finalResults.add(cached);
			} else {
				CrdtUpdateRecord saved = insertedRecords.get(insertIdx++);
				boolean isLastInBatch = (i == items.size() - 1);
				PersistedUpdateResult res = new PersistedUpdateResult(
						saved,
						snapshotVersion,
						snapshotRecommended && isLastInBatch,
						false);
				cacheRecentPersisted(docId, res);
				finalResults.add(res);
			}
		}
		return finalResults;
	}

	public Optional<CrdtSnapshot> saveSnapshotAndCompact(
			String workspaceId,
			String fileId,
			long baseSequence,
			byte[] snapshotPayload,
			byte[] stateVector,
			String createdBy) {
		String docId = buildDocumentId(workspaceId, fileId);
		CrdtDocumentMetadata meta = ensureDocumentMetadata(workspaceId, fileId);

		if (baseSequence <= meta.getLatestSnapshotSequence() || baseSequence > meta.getUpdateSequence()) {
			return Optional.empty();
		}

		Instant now = dateTimeUtil.nowUtc();
		Query versionQuery = Query.query(
				Criteria.where("_id").is(docId).and("latestSnapshotSequence").lt(baseSequence));
		Update versionUpdate = new Update()
				.inc("latestSnapshotVersion", 1L)
				.set("latestSnapshotSequence", baseSequence)
				.set("updatedAt", now);
		CrdtDocumentMetadata claimedMeta = mongoTemplate.findAndModify(
				versionQuery,
				versionUpdate,
				FindAndModifyOptions.options().returnNew(true),
				CrdtDocumentMetadata.class);

		if (claimedMeta == null) {
			return Optional.empty();
		}

		long startedNanos = System.nanoTime();
		CrdtSnapshot snapshot = new CrdtSnapshot(
				docId,
				workspaceId,
				fileId,
				claimedMeta.getLatestSnapshotVersion(),
				baseSequence,
				snapshotPayload,
				stateVector,
				createdBy,
				now);
		CrdtSnapshot savedSnapshot = snapshotRepository.save(snapshot);

		// Compact only updates safely covered by this persisted snapshot
		updateRepository.deleteByDocumentIdAndSequenceLessThanEqual(docId, baseSequence);
		int remainingUpdates = (int) Math.max(0L, claimedMeta.getUpdateSequence() - baseSequence);
		mongoTemplate.updateFirst(
				Query.query(Criteria.where("_id").is(docId)),
				new Update().set("uncompactedUpdateCount", remainingUpdates).set("updatedAt", now),
				CrdtDocumentMetadata.class);
		if (metricsProvider != null) {
			long elapsedNanos = System.nanoTime() - startedNanos;
			metricsProvider.ifAvailable(m -> m.recordCompactionNanos(elapsedNanos));
		}

		return Optional.of(savedSnapshot);
	}

	public boolean recordMaterializedSequence(String workspaceId, String fileId, Long crdtSequence) {
		if (crdtSequence == null) {
			return true;
		}
		String docId = buildDocumentId(workspaceId, fileId);
		CrdtDocumentMetadata meta = ensureDocumentMetadata(workspaceId, fileId);
		if (crdtSequence < meta.getMaterializedSequence()) {
			return false;
		}
		mongoTemplate.updateFirst(
				Query.query(Criteria.where("_id").is(docId).and("materializedSequence").lte(crdtSequence)),
				new Update().set("materializedSequence", crdtSequence).set("updatedAt", dateTimeUtil.nowUtc()),
				CrdtDocumentMetadata.class);
		return true;
	}

	public void deleteByWorkspaceId(String workspaceId) {
		updateRepository.deleteByWorkspaceId(workspaceId);
		snapshotRepository.deleteByWorkspaceId(workspaceId);
		metadataRepository.deleteByWorkspaceId(workspaceId);
		if (workspaceId != null) {
			String prefix = workspaceId + ":";
			recentPersistedByDoc.keySet().removeIf(k -> k.startsWith(prefix));
		}
	}

	public void deleteByWorkspaceIdAndFileIds(String workspaceId, Collection<String> fileIds) {
		if (fileIds == null || fileIds.isEmpty()) {
			return;
		}
		updateRepository.deleteByWorkspaceIdAndFileIdIn(workspaceId, fileIds);
		snapshotRepository.deleteByWorkspaceIdAndFileIdIn(workspaceId, fileIds);
		metadataRepository.deleteByWorkspaceIdAndFileIdIn(workspaceId, fileIds);
		for (String fid : fileIds) {
			recentPersistedByDoc.remove(buildDocumentId(workspaceId, fid));
		}
	}

	/**
	 * Resets persisted Yjs snapshots/update log when a document is restored to an authoritative
	 * revision so active and late-joining clients re-seed cleanly from the restored content.
	 */
	public CrdtDocumentMetadata resetForRestoredContent(String workspaceId, String fileId) {
		String docId = buildDocumentId(workspaceId, fileId);
		recentPersistedByDoc.remove(docId);
		CrdtDocumentMetadata meta = ensureDocumentMetadata(workspaceId, fileId);
		updateRepository.deleteByWorkspaceIdAndFileIdIn(workspaceId, List.of(fileId));
		snapshotRepository.deleteByWorkspaceIdAndFileIdIn(workspaceId, List.of(fileId));

		Instant now = dateTimeUtil.nowUtc();
		CrdtDocumentMetadata updated = mongoTemplate.findAndModify(
				Query.query(Criteria.where("_id").is(docId)),
				new Update()
						.set("initialized", false)
						.set("uncompactedUpdateCount", 0)
						.inc("latestSnapshotVersion", 1L)
						.set("latestSnapshotSequence", meta.getUpdateSequence())
						.set("updatedAt", now),
				FindAndModifyOptions.options().returnNew(true),
				CrdtDocumentMetadata.class);
		return updated != null ? updated : ensureDocumentMetadata(workspaceId, fileId);
	}

	public record RecoveryState(
			CrdtDocumentMetadata metadata,
			CrdtSnapshot latestSnapshot,
			List<CrdtUpdateRecord> pendingUpdates) {
	}

	public record PersistedUpdateResult(
			CrdtUpdateRecord record,
			long latestSnapshotVersion,
			boolean snapshotRecommended,
			boolean duplicate) {
	}

	public record BatchAppendItem(
			String updateId,
			byte[] updatePayload,
			String senderId,
			String clientSessionId) {
	}

	public record AssignedSequenceInfo(long sequence, boolean duplicate) {
	}

	private record CachedPersistedEntry(PersistedUpdateResult result, long cachedAtMs) {
	}
}
