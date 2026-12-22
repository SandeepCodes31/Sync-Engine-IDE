package com.syncengine.collaboration.metrics;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.stereotype.Service;

/**
 * Lock-free / low-overhead synchronization and persistence latency & queue telemetry.
 */
@Service
public class SyncPerformanceMetrics {

	private final LatencyWindow crdtProcessMs = new LatencyWindow(512);
	private final LatencyWindow mongoPersistMs = new LatencyWindow(512);
	private final LatencyWindow ackLatencyMs = new LatencyWindow(512);
	private final LatencyWindow redisPublishMs = new LatencyWindow(512);
	private final LatencyWindow compactionMs = new LatencyWindow(128);
	private final LatencyWindow chatDeliveryMs = new LatencyWindow(256);
	private final LatencyWindow executionDurationMs = new LatencyWindow(128);

	private final LongAdder operationsApplied = new LongAdder();
	private final LongAdder operationsPersisted = new LongAdder();
	private final LongAdder persistedBatches = new LongAdder();
	private final LongAdder batchAcksSent = new LongAdder();
	private final LongAdder singleAcksSent = new LongAdder();
	private final LongAdder persistenceRetries = new LongAdder();
	private final LongAdder failedPersistenceWrites = new LongAdder();
	private final LongAdder compactionsCompleted = new LongAdder();
	private final LongAdder wsMessagesReceived = new LongAdder();
	private final LongAdder wsBroadcastsSent = new LongAdder();
	private final LongAdder chatMessagesPersisted = new LongAdder();
	private final LongAdder executionsCompleted = new LongAdder();
	private final LongAdder rateLimitViolations = new LongAdder();
	private final AtomicInteger pendingQueueDepth = new AtomicInteger(0);
	private final AtomicInteger maxBatchSizeObserved = new AtomicInteger(0);
	private final AtomicInteger wsActiveConnections = new AtomicInteger(0);
	private final AtomicInteger executionQueueDepth = new AtomicInteger(0);

	public void recordCrdtProcessNanos(long nanos, int opCount) {
		crdtProcessMs.recordNanos(nanos);
		operationsApplied.add(Math.max(0, opCount));
	}

	public void recordMongoPersistNanos(long nanos, int newlyPersistedCount, int batchSize) {
		mongoPersistMs.recordNanos(nanos);
		persistedBatches.increment();
		operationsPersisted.add(Math.max(0, newlyPersistedCount));
		maxBatchSizeObserved.accumulateAndGet(Math.max(0, batchSize), Math::max);
	}

	public void recordCompactionNanos(long nanos) {
		compactionMs.recordNanos(nanos);
		compactionsCompleted.increment();
	}

	public void recordAckLatencyMillis(long millis, int opCount, boolean isBatch) {
		ackLatencyMs.recordMillis(millis);
		if (isBatch) {
			batchAcksSent.increment();
		} else {
			singleAcksSent.increment();
		}
	}

	public void recordRedisPublishNanos(long nanos) {
		redisPublishMs.recordNanos(nanos);
	}

	public void recordPersistenceRetry() {
		persistenceRetries.increment();
	}

	public void recordPersistenceFailure() {
		failedPersistenceWrites.increment();
	}

	public void incrementQueueDepth(int delta) {
		pendingQueueDepth.addAndGet(delta);
	}

	public void decrementQueueDepth(int delta) {
		pendingQueueDepth.accumulateAndGet(delta, (cur, d) -> Math.max(0, cur - d));
	}

	public void setWsActiveConnections(int count) {
		wsActiveConnections.set(Math.max(0, count));
	}

	public void recordWsMessageReceived() {
		wsMessagesReceived.increment();
	}

	public void recordWsBroadcastSent() {
		wsBroadcastsSent.increment();
	}

	public void recordChatMessagePersisted(long latencyNanos) {
		chatMessagesPersisted.increment();
		if (latencyNanos >= 0L) {
			chatDeliveryMs.recordNanos(latencyNanos);
		}
	}

	public void incrementExecutionQueueDepth() {
		executionQueueDepth.incrementAndGet();
	}

	public void decrementExecutionQueueDepth() {
		executionQueueDepth.accumulateAndGet(1, (cur, d) -> Math.max(0, cur - d));
	}

	public void recordExecutionCompleted(long durationMs) {
		executionsCompleted.increment();
		if (durationMs >= 0L) {
			executionDurationMs.recordMillis(durationMs);
		}
	}

	public void recordRateLimitViolation() {
		rateLimitViolations.increment();
	}

	public void reset() {
		crdtProcessMs.reset();
		mongoPersistMs.reset();
		ackLatencyMs.reset();
		redisPublishMs.reset();
		compactionMs.reset();
		chatDeliveryMs.reset();
		executionDurationMs.reset();
		operationsApplied.reset();
		operationsPersisted.reset();
		persistedBatches.reset();
		batchAcksSent.reset();
		singleAcksSent.reset();
		persistenceRetries.reset();
		failedPersistenceWrites.reset();
		compactionsCompleted.reset();
		wsMessagesReceived.reset();
		wsBroadcastsSent.reset();
		chatMessagesPersisted.reset();
		executionsCompleted.reset();
		rateLimitViolations.reset();
		pendingQueueDepth.set(0);
		maxBatchSizeObserved.set(0);
		executionQueueDepth.set(0);
	}

	public Snapshot snapshot() {
		return new Snapshot(
				operationsApplied.sum(),
				operationsPersisted.sum(),
				persistedBatches.sum(),
				batchAcksSent.sum(),
				singleAcksSent.sum(),
				persistenceRetries.sum(),
				failedPersistenceWrites.sum(),
				compactionsCompleted.sum(),
				Math.max(0, pendingQueueDepth.get()),
				maxBatchSizeObserved.get(),
				crdtProcessMs.snapshot(),
				mongoPersistMs.snapshot(),
				ackLatencyMs.snapshot(),
				redisPublishMs.snapshot(),
				compactionMs.snapshot(),
				Math.max(0, wsActiveConnections.get()),
				wsMessagesReceived.sum(),
				wsBroadcastsSent.sum(),
				chatMessagesPersisted.sum(),
				chatDeliveryMs.snapshot(),
				Math.max(0, executionQueueDepth.get()),
				executionsCompleted.sum(),
				executionDurationMs.snapshot(),
				rateLimitViolations.sum());
	}

	public record LatencyPercentiles(long sampleCount, double p50Ms, double p95Ms, double maxMs) {
	}

	public record Snapshot(
			long operationsApplied,
			long operationsPersisted,
			long persistedBatches,
			long batchAcksSent,
			long singleAcksSent,
			long persistenceRetries,
			long failedPersistenceWrites,
			long compactionsCompleted,
			int pendingQueueDepth,
			int maxBatchSizeObserved,
			LatencyPercentiles crdtProcessLatency,
			LatencyPercentiles mongoPersistLatency,
			LatencyPercentiles ackLatency,
			LatencyPercentiles redisPublishLatency,
			LatencyPercentiles compactionLatency,
			int wsActiveConnections,
			long wsMessagesReceived,
			long wsBroadcastsSent,
			long chatMessagesPersisted,
			LatencyPercentiles chatDeliveryLatency,
			int executionQueueDepth,
			long executionsCompleted,
			LatencyPercentiles executionDuration,
			long rateLimitViolations) {
	}

	private static final class LatencyWindow {
		private final long[] samplesMicros;
		private final AtomicLong writeIndex = new AtomicLong(0);
		private final AtomicLong totalSamples = new AtomicLong(0);

		LatencyWindow(int capacity) {
			this.samplesMicros = new long[capacity];
		}

		void recordNanos(long nanos) {
			long micros = Math.max(0L, nanos / 1_000L);
			recordMicros(micros);
		}

		void recordMillis(long millis) {
			recordMicros(Math.max(0L, millis * 1_000L));
		}

		private void recordMicros(long micros) {
			long idx = writeIndex.getAndIncrement();
			samplesMicros[(int) (idx % samplesMicros.length)] = micros;
			totalSamples.incrementAndGet();
		}

		void reset() {
			Arrays.fill(samplesMicros, 0L);
			writeIndex.set(0);
			totalSamples.set(0);
		}

		LatencyPercentiles snapshot() {
			long total = totalSamples.get();
			if (total <= 0L) {
				return new LatencyPercentiles(0L, 0.0, 0.0, 0.0);
			}
			int count = (int) Math.min(total, samplesMicros.length);
			long[] copy = new long[count];
			System.arraycopy(samplesMicros, 0, copy, 0, count);
			Arrays.sort(copy);
			double p50 = copy[(int) ((count - 1) * 0.50)] / 1000.0;
			double p95 = copy[(int) ((count - 1) * 0.95)] / 1000.0;
			double max = copy[count - 1] / 1000.0;
			return new LatencyPercentiles(total, round2(p50), round2(p95), round2(max));
		}

		private static double round2(double value) {
			return Math.round(value * 100.0) / 100.0;
		}
	}
}
