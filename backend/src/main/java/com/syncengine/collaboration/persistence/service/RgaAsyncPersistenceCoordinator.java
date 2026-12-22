package com.syncengine.collaboration.persistence.service;

import com.syncengine.activity.service.WorkspaceActivityService;
import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.collaboration.model.DocumentKey;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService.PersistenceOutcome;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService.SnapshotCapture;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.revision.service.DocumentRevisionService;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Per-document ordered, coalescing asynchronous persistence coordinator.
 *
 * <p>Decouples WebSocket inbound CRDT application and local/remote broadcasting from
 * synchronous MongoDB Atlas network round-trips. Concurrent and bursty edits for the same
 * document naturally coalesce while a previous MongoDB batch write is in flight, emitting
 * {@code persisted=true} acknowledgements strictly after durable storage confirmation.
 */
@Service
public class RgaAsyncPersistenceCoordinator {

	private static final Logger log = LoggerFactory.getLogger(RgaAsyncPersistenceCoordinator.class);
	private static final int MAX_COALESCED_OPS = 250;

	private final RgaPersistenceService persistenceService;
	private final ConcurrentHashMap<String, DocumentQueueState> queuesByDoc = new ConcurrentHashMap<>();
	private final ExecutorService executor;
	private final AtomicBoolean shuttingDown = new AtomicBoolean(false);
	private ObjectProvider<DocumentRevisionService> revisionServiceProvider;
	private ObjectProvider<SyncPerformanceMetrics> metricsProvider;
	private ObjectProvider<WorkspaceActivityService> activityServiceProvider;

	@Autowired
	public RgaAsyncPersistenceCoordinator(
			RgaPersistenceService persistenceService,
			@Value("${app.rga.persistence-workers:8}") int workerThreads) {
		this.persistenceService = Objects.requireNonNull(persistenceService, "persistenceService must not be null");
		int safeWorkers = Math.max(2, workerThreads);
		AtomicInteger threadSeq = new AtomicInteger(1);
		this.executor = Executors.newFixedThreadPool(safeWorkers, runnable -> {
			Thread t = new Thread(runnable, "rga-persist-worker-" + threadSeq.getAndIncrement());
			t.setDaemon(true);
			return t;
		});
	}

	@Autowired(required = false)
	public void setRevisionServiceProvider(ObjectProvider<DocumentRevisionService> provider) {
		this.revisionServiceProvider = provider;
	}

	@Autowired(required = false)
	public void setMetricsProvider(ObjectProvider<SyncPerformanceMetrics> provider) {
		this.metricsProvider = provider;
	}

	@Autowired(required = false)
	public void setActivityServiceProvider(ObjectProvider<WorkspaceActivityService> provider) {
		this.activityServiceProvider = provider;
	}

	public void enqueueBatch(
			String workspaceId,
			String fileId,
			List<CrdtOperation> operations,
			Supplier<SnapshotCapture> snapshotSupplier,
			Supplier<String> visibleTextSupplier,
			String senderUserId,
			String senderConnectionId,
			Consumer<PersistenceOutcome> onComplete) {
		if (operations == null || operations.isEmpty()) {
			if (onComplete != null) {
				onComplete.accept(PersistenceOutcome.noOp());
			}
			return;
		}
		if (shuttingDown.get()) {
			PersistenceOutcome immediate = persistenceService.persistAcceptedOperations(
					workspaceId, fileId, operations, snapshotSupplier, senderUserId, senderConnectionId);
			notifyRevisionService(workspaceId, fileId, senderUserId, immediate, visibleTextSupplier);
			if (onComplete != null) {
				onComplete.accept(immediate);
			}
			return;
		}

		String docKey = new DocumentKey(workspaceId, fileId).asKey();
		PendingPersistItem item = new PendingPersistItem(
				workspaceId,
				fileId,
				List.copyOf(operations),
				snapshotSupplier,
				visibleTextSupplier,
				senderUserId,
				senderConnectionId,
				onComplete,
				null);
		DocumentQueueState state = queuesByDoc.compute(docKey, (k, existing) -> {
			DocumentQueueState target = existing != null ? existing : new DocumentQueueState();
			target.queue.offer(item);
			return target;
		});

		SyncPerformanceMetrics metrics = resolveMetrics();
		if (metrics != null) {
			metrics.incrementQueueDepth(operations.size());
		}

		scheduleDrainIfNeeded(docKey, state);
	}

	public int getActiveDocumentQueueCount() {
		return queuesByDoc.size();
	}

	public boolean flushDocument(String workspaceId, String fileId, long timeoutMs) {
		String docKey = new DocumentKey(workspaceId, fileId).asKey();
		DocumentQueueState state = queuesByDoc.get(docKey);
		if (state == null || (state.queue.isEmpty() && !state.running.get())) {
			return true;
		}
		CompletableFuture<Void> barrier = new CompletableFuture<>();
		state.queue.offer(new PendingPersistItem(
				workspaceId,
				fileId,
				List.of(),
				null,
				null,
				null,
				null,
				null,
				barrier));
		scheduleDrainIfNeeded(docKey, state);
		try {
			barrier.get(Math.max(100L, timeoutMs), TimeUnit.MILLISECONDS);
			return true;
		} catch (Exception ex) {
			return false;
		}
	}

	public boolean flushAll(long timeoutMs) {
		if (queuesByDoc.isEmpty()) {
			return true;
		}
		long deadline = System.currentTimeMillis() + Math.max(100L, timeoutMs);
		List<CompletableFuture<Void>> barriers = new ArrayList<>();
		for (var entry : queuesByDoc.entrySet()) {
			DocumentQueueState state = entry.getValue();
			if (!state.queue.isEmpty() || state.running.get()) {
				String[] parts = entry.getKey().split(":", 2);
				if (parts.length == 2) {
					CompletableFuture<Void> barrier = new CompletableFuture<>();
					state.queue.offer(new PendingPersistItem(
							parts[0], parts[1], List.of(), null, null, null, null, null, barrier));
					scheduleDrainIfNeeded(entry.getKey(), state);
					barriers.add(barrier);
				}
			}
		}
		boolean allDone = true;
		for (CompletableFuture<Void> barrier : barriers) {
			long remaining = Math.max(50L, deadline - System.currentTimeMillis());
			try {
				barrier.get(remaining, TimeUnit.MILLISECONDS);
			} catch (Exception ex) {
				allDone = false;
			}
		}
		return allDone;
	}

	@PreDestroy
	public void shutdown() {
		shuttingDown.set(true);
		flushAll(5_000L);
		executor.shutdown();
		try {
			if (!executor.awaitTermination(2_000L, TimeUnit.MILLISECONDS)) {
				executor.shutdownNow();
			}
		} catch (InterruptedException ie) {
			Thread.currentThread().interrupt();
			executor.shutdownNow();
		}
	}

	private void scheduleDrainIfNeeded(String docKey, DocumentQueueState state) {
		if (state.scheduled.compareAndSet(false, true)) {
			executor.execute(() -> drainLoop(docKey, state));
		}
	}

	private void drainLoop(String docKey, DocumentQueueState state) {
		state.running.set(true);
		try {
			while (true) {
				List<PendingPersistItem> batchItems = new ArrayList<>();
				List<CrdtOperation> mergedOps = new ArrayList<>();
				String batchAuthor = null;

				while (true) {
					PendingPersistItem head = state.queue.peek();
					if (head == null) {
						break;
					}
					if (head.barrier != null && !mergedOps.isEmpty()) {
						break;
					}
					if (head.barrier != null) {
						state.queue.poll();
						head.barrier.complete(null);
						continue;
					}
					if (!batchItems.isEmpty() && !Objects.equals(batchAuthor, head.senderUserId)) {
						break;
					}
					if (!mergedOps.isEmpty() && mergedOps.size() + head.operations.size() > MAX_COALESCED_OPS) {
						break;
					}
					state.queue.poll();
					batchAuthor = head.senderUserId;
					batchItems.add(head);
					mergedOps.addAll(head.operations);
				}

				if (batchItems.isEmpty()) {
					boolean removed = queuesByDoc.computeIfPresent(docKey, (k, cur) -> {
						if (cur == state && cur.queue.isEmpty()) {
							cur.scheduled.set(false);
							cur.running.set(false);
							return null;
						}
						return cur;
					}) == null;
					if (removed) {
						return;
					}
					state.scheduled.set(false);
					if (state.queue.isEmpty()) {
						break;
					}
					if (!state.scheduled.compareAndSet(false, true)) {
						break;
					}
					continue;
				}

				PendingPersistItem lead = batchItems.get(batchItems.size() - 1);
				PersistenceOutcome outcome;
				try {
					outcome = persistenceService.persistAcceptedOperations(
							lead.workspaceId,
							lead.fileId,
							mergedOps,
							lead.snapshotSupplier,
							lead.senderUserId,
							lead.senderConnectionId);
				} catch (Exception ex) {
					log.error("Async persistence failed unexpectedly for {}: {}", docKey, ex.getMessage(), ex);
					outcome = PersistenceOutcome.failed(ex.getMessage());
				} finally {
					SyncPerformanceMetrics metrics = resolveMetrics();
					if (metrics != null) {
						metrics.decrementQueueDepth(mergedOps.size());
					}
				}

				if (outcome.durable() && outcome.newlyPersistedCount() > 0) {
					notifyRevisionService(
							lead.workspaceId,
							lead.fileId,
							lead.senderUserId,
							outcome,
							lead.visibleTextSupplier);
				}

				for (PendingPersistItem item : batchItems) {
					if (item.onComplete != null) {
						try {
							item.onComplete.accept(outcome);
						} catch (Exception cbEx) {
							log.warn("Persistence completion callback failed for {}: {}", docKey, cbEx.getMessage());
						}
					}
				}
			}
		} finally {
			state.running.set(false);
			if (!state.queue.isEmpty() && state.scheduled.compareAndSet(false, true)) {
				executor.execute(() -> drainLoop(docKey, state));
			}
		}
	}

	private void notifyRevisionService(
			String workspaceId,
			String fileId,
			String actorUserId,
			PersistenceOutcome persisted,
			Supplier<String> visibleTextSupplier) {
		if (persisted == null || !persisted.durable() || persisted.newlyPersistedCount() <= 0) {
			return;
		}
		if (revisionServiceProvider != null) {
			revisionServiceProvider.ifAvailable(rev -> rev.onPersistedOperations(
					workspaceId,
					fileId,
					actorUserId,
					persisted.newlyPersistedCount(),
					persisted.latestPersistedSequence(),
					persisted.snapshotVersion(),
					visibleTextSupplier));
		}
		if (activityServiceProvider != null) {
			activityServiceProvider.ifAvailable(act -> act.recordPersistedDocumentEdits(
					workspaceId,
					fileId,
					actorUserId,
					persisted.newlyPersistedCount()));
		}
	}

	private SyncPerformanceMetrics resolveMetrics() {
		return metricsProvider != null ? metricsProvider.getIfAvailable() : null;
	}

	private static final class DocumentQueueState {
		final ConcurrentLinkedQueue<PendingPersistItem> queue = new ConcurrentLinkedQueue<>();
		final AtomicBoolean scheduled = new AtomicBoolean(false);
		final AtomicBoolean running = new AtomicBoolean(false);
	}

	private record PendingPersistItem(
			String workspaceId,
			String fileId,
			List<CrdtOperation> operations,
			Supplier<SnapshotCapture> snapshotSupplier,
			Supplier<String> visibleTextSupplier,
			String senderUserId,
			String senderConnectionId,
			Consumer<PersistenceOutcome> onComplete,
			CompletableFuture<Void> barrier) {
	}
}
