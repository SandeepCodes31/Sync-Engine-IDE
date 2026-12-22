package com.syncengine.service;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.controller.CrdtSyncController;
import com.syncengine.dto.response.CrdtProtocolMessageResponse;
import com.syncengine.model.CrdtUpdateRecord;
import com.syncengine.service.CrdtPersistenceService.BatchAppendItem;
import com.syncengine.service.CrdtPersistenceService.PersistedUpdateResult;
import com.syncengine.util.DateTimeUtil;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

/**
 * Per-document ordered, coalescing asynchronous persistence coordinator for Yjs CRDT updates
 * and snapshot compactions.
 *
 * <p>Decouples WebSocket inbound STOMP stripes from MongoDB Atlas network round-trips while
 * preserving per-document sequence ordering, immediate peer broadcast upon sequence assignment,
 * and strict post-persistence {@code DOCUMENT_SYNC_COMPLETE} acknowledgements.
 */
@Service
public class YjsAsyncPersistenceCoordinator {

	private static final Logger log = LoggerFactory.getLogger(YjsAsyncPersistenceCoordinator.class);
	private static final int MAX_COALESCED_BATCH = 32;

	private final CrdtPersistenceService persistenceService;
	private final SimpMessagingTemplate messagingTemplate;
	private final DateTimeUtil dateTimeUtil;
	private final ConcurrentHashMap<String, DocumentLane> lanesByDoc = new ConcurrentHashMap<>();
	private final ExecutorService persistExecutor;
	private final ExecutorService compactExecutor;
	private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

	private ObjectProvider<YjsDistributedRelayService> distributedRelayProvider;
	private ObjectProvider<SyncPerformanceMetrics> metricsProvider;

	@Autowired
	public YjsAsyncPersistenceCoordinator(
			CrdtPersistenceService persistenceService,
			SimpMessagingTemplate messagingTemplate,
			DateTimeUtil dateTimeUtil,
			@Value("${app.rga.persistence-workers:8}") int workerThreads) {
		this.persistenceService = persistenceService;
		this.messagingTemplate = messagingTemplate;
		this.dateTimeUtil = dateTimeUtil;
		int safeWorkers = Math.max(4, workerThreads);
		AtomicInteger persistSeq = new AtomicInteger(1);
		this.persistExecutor = Executors.newFixedThreadPool(safeWorkers, r -> {
			Thread t = new Thread(r, "yjs-persist-worker-" + persistSeq.getAndIncrement());
			t.setDaemon(true);
			return t;
		});
		AtomicInteger compactSeq = new AtomicInteger(1);
		this.compactExecutor = Executors.newFixedThreadPool(2, r -> {
			Thread t = new Thread(r, "yjs-compact-worker-" + compactSeq.getAndIncrement());
			t.setDaemon(true);
			return t;
		});
	}

	@Autowired(required = false)
	public void setDistributedRelayProvider(ObjectProvider<YjsDistributedRelayService> provider) {
		this.distributedRelayProvider = provider;
	}

	@Autowired(required = false)
	public void setMetricsProvider(ObjectProvider<SyncPerformanceMetrics> provider) {
		this.metricsProvider = provider;
	}

	public void enqueueUpdate(PendingYjsUpdate item) {
		if (shuttingDown.get()) {
			processUpdateBatch(List.of(item));
			return;
		}
		String docId = CrdtPersistenceService.buildDocumentId(item.workspaceId(), item.fileId());
		DocumentLane lane = lanesByDoc.computeIfAbsent(docId, ignored -> new DocumentLane());

		// Fast duplicate guard against already-persisted updates or in-flight duplicates
		Optional<PersistedUpdateResult> cached = persistenceService.lookupRecentPersisted(docId, item.updateId());
		if (cached.isPresent()) {
			emitAckOnly(item, cached.get(), dateTimeUtil.nowUtc());
			return;
		}
		if (!lane.inFlightUpdateIds.add(item.updateId())) {
			return;
		}

		lane.queue.add(item);
		SyncPerformanceMetrics metrics = resolveMetrics();
		if (metrics != null) {
			metrics.incrementQueueDepth(1);
		}
		scheduleDrain(docId, lane);
	}

	public void enqueueSnapshotSave(
			String workspaceId,
			String fileId,
			long baseSequence,
			byte[] snapshotPayload,
			byte[] stateVector,
			String actorUserId,
			String actorUsername,
			String clientSessionId) {
		Runnable task = () -> {
			String docId = CrdtPersistenceService.buildDocumentId(workspaceId, fileId);
			String topic = CrdtSyncController.documentTopic(workspaceId, fileId);
			try {
				persistenceService.saveSnapshotAndCompact(
								workspaceId,
								fileId,
								baseSequence,
								snapshotPayload,
								stateVector,
								actorUserId)
						.map(saved -> CrdtProtocolMessageResponse.snapshotSaved(
								docId,
								workspaceId,
								fileId,
								actorUserId,
								actorUsername,
								clientSessionId,
								saved.getSnapshotVersion(),
								saved.getBaseSequence(),
								dateTimeUtil.nowUtc()))
						.ifPresent(msg -> {
							messagingTemplate.convertAndSend(topic, msg);
							recordWsBroadcast();
							relayDistributed(msg, actorUserId, clientSessionId);
						});
			} catch (DataAccessException ex) {
				SyncPerformanceMetrics metrics = resolveMetrics();
				if (metrics != null) {
					metrics.recordPersistenceFailure();
				}
				log.error("Failed async CRDT snapshot compaction for document {}", docId, ex);
				CrdtProtocolMessageResponse err = CrdtProtocolMessageResponse.error(
						docId,
						workspaceId,
						fileId,
						clientSessionId,
						null,
						"SNAPSHOT_FAILED",
						"Failed to persist CRDT snapshot.",
						dateTimeUtil.nowUtc());
				messagingTemplate.convertAndSend(topic, err);
				recordWsBroadcast();
			}
		};

		if (shuttingDown.get()) {
			task.run();
			return;
		}
		compactExecutor.execute(task);
	}

	private void scheduleDrain(String docId, DocumentLane lane) {
		if (lane.draining.compareAndSet(false, true)) {
			persistExecutor.execute(() -> drainLane(docId, lane));
		}
	}

	private void drainLane(String docId, DocumentLane lane) {
		try {
			while (true) {
				List<PendingYjsUpdate> batch = new ArrayList<>(MAX_COALESCED_BATCH);
				while (batch.size() < MAX_COALESCED_BATCH) {
					PendingYjsUpdate next = lane.queue.poll();
					if (next == null) {
						break;
					}
					batch.add(next);
				}
				if (batch.isEmpty()) {
					lane.draining.set(false);
					if (!lane.queue.isEmpty() && lane.draining.compareAndSet(false, true)) {
						continue;
					}
					if (lane.queue.isEmpty() && lane.inFlightUpdateIds.isEmpty()) {
						lanesByDoc.remove(docId, lane);
					}
					return;
				}

				SyncPerformanceMetrics metrics = resolveMetrics();
				if (metrics != null) {
					metrics.decrementQueueDepth(batch.size());
				}
				try {
					processUpdateBatch(batch);
				} finally {
					for (PendingYjsUpdate item : batch) {
						lane.inFlightUpdateIds.remove(item.updateId());
					}
				}
			}
		} catch (Throwable unexpected) {
			lane.draining.set(false);
			log.error("Unexpected failure in Yjs persistence drain loop for doc={}", docId, unexpected);
		}
	}

	private void processUpdateBatch(List<PendingYjsUpdate> batch) {
		if (batch.isEmpty()) {
			return;
		}
		PendingYjsUpdate first = batch.get(0);
		String workspaceId = first.workspaceId();
		String fileId = first.fileId();
		String docId = CrdtPersistenceService.buildDocumentId(workspaceId, fileId);
		String topic = CrdtSyncController.documentTopic(workspaceId, fileId);

		List<BatchAppendItem> persistenceItems = batch.stream()
				.map(item -> new BatchAppendItem(
						item.updateId(),
						item.decodedBytes(),
						item.senderId(),
						item.clientSessionId()))
				.toList();

		try {
			List<PersistedUpdateResult> results = persistenceService.appendUpdatesBatch(
					workspaceId,
					fileId,
					persistenceItems,
					assigned -> {
						Instant relayNow = dateTimeUtil.nowUtc();
						for (int i = 0; i < batch.size(); i++) {
							CrdtPersistenceService.AssignedSequenceInfo info = assigned.get(i);
							if (info.duplicate()) {
								continue;
							}
							PendingYjsUpdate src = batch.get(i);
							CrdtProtocolMessageResponse relay = CrdtProtocolMessageResponse.documentUpdate(
									docId,
									workspaceId,
									fileId,
									src.senderId(),
									src.senderUsername(),
									src.clientSessionId(),
									null,
									src.updateId(),
									info.sequence(),
									src.updatePayloadBase64(),
									relayNow);
							messagingTemplate.convertAndSend(topic, relay);
							recordWsBroadcast();
							relayDistributed(relay, src.senderId(), src.clientSessionId());
						}
					});

			Instant ackNow = dateTimeUtil.nowUtc();
			for (int i = 0; i < batch.size(); i++) {
				PendingYjsUpdate src = batch.get(i);
				PersistedUpdateResult persisted = results.get(i);
				SyncPerformanceMetrics metrics = resolveMetrics();
				if (metrics != null) {
					metrics.recordCrdtProcessNanos(
							Math.max(0L, System.nanoTime() - src.enqueuedNanos()), 1);
					metrics.recordAckLatencyMillis(
							Math.max(0L, (System.nanoTime() - src.enqueuedNanos()) / 1_000_000L),
							1,
							batch.size() > 1);
				}
				emitAckOnly(src, persisted, ackNow);
			}
		} catch (DataAccessException ex) {
			SyncPerformanceMetrics metrics = resolveMetrics();
			if (metrics != null) {
				metrics.recordPersistenceFailure();
			}
			log.error("Failed async CRDT persistence batch for document {}", docId, ex);
			Instant errNow = dateTimeUtil.nowUtc();
			for (PendingYjsUpdate src : batch) {
				CrdtProtocolMessageResponse err = CrdtProtocolMessageResponse.error(
						docId,
						workspaceId,
						fileId,
						src.clientSessionId(),
						src.updateId(),
						"PERSISTENCE_FAILED",
						"Failed to persist CRDT update. Local state retained for retry.",
						errNow);
				messagingTemplate.convertAndSend(topic, err);
				recordWsBroadcast();
			}
		}
	}

	private void emitAckOnly(PendingYjsUpdate src, PersistedUpdateResult persisted, Instant now) {
		CrdtUpdateRecord record = persisted.record();
		String docId = CrdtPersistenceService.buildDocumentId(src.workspaceId(), src.fileId());
		String topic = CrdtSyncController.documentTopic(src.workspaceId(), src.fileId());
		CrdtProtocolMessageResponse ack = CrdtProtocolMessageResponse.syncComplete(
				docId,
				src.workspaceId(),
				src.fileId(),
				src.clientSessionId(),
				record.getUpdateId(),
				record.getSequence(),
				persisted.latestSnapshotVersion(),
				persisted.snapshotRecommended(),
				now);
		messagingTemplate.convertAndSend(topic, ack);
		recordWsBroadcast();
	}

	private void relayDistributed(
			CrdtProtocolMessageResponse message,
			String actorUserId,
			String clientSessionId) {
		if (distributedRelayProvider != null) {
			distributedRelayProvider.ifAvailable(
					relay -> relay.publishDistributedOnly(message, actorUserId, clientSessionId));
		}
	}

	private void recordWsBroadcast() {
		SyncPerformanceMetrics metrics = resolveMetrics();
		if (metrics != null) {
			metrics.recordWsBroadcastSent();
		}
	}

	private SyncPerformanceMetrics resolveMetrics() {
		return metricsProvider != null ? metricsProvider.getIfAvailable() : null;
	}

	@PreDestroy
	public void shutdown() {
		shuttingDown.set(true);
		persistExecutor.shutdown();
		compactExecutor.shutdown();
		try {
			persistExecutor.awaitTermination(3, TimeUnit.SECONDS);
			compactExecutor.awaitTermination(3, TimeUnit.SECONDS);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	public record PendingYjsUpdate(
			String workspaceId,
			String fileId,
			String senderId,
			String senderUsername,
			String clientSessionId,
			String updateId,
			String updatePayloadBase64,
			byte[] decodedBytes,
			long enqueuedNanos) {
	}

	private static final class DocumentLane {
		private final ConcurrentLinkedQueue<PendingYjsUpdate> queue = new ConcurrentLinkedQueue<>();
		private final Set<String> inFlightUpdateIds = ConcurrentHashMap.newKeySet();
		private final AtomicBoolean draining = new AtomicBoolean(false);
	}
}
