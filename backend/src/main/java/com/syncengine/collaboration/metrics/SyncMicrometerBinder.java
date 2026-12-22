package com.syncengine.collaboration.metrics;

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.stereotype.Component;

/**
 * Exports {@link SyncPerformanceMetrics} via Micrometer / Prometheus using strictly low-cardinality
 * aggregate gauges and monotonic counters (never emitting user IDs, workspace IDs, document IDs,
 * or user content).
 */
@Component
public class SyncMicrometerBinder implements MeterBinder {

	private final SyncPerformanceMetrics metrics;

	public SyncMicrometerBinder(SyncPerformanceMetrics metrics) {
		this.metrics = metrics;
	}

	@Override
	public void bindTo(MeterRegistry registry) {
		Gauge.builder("sync_engine_ws_active_connections", metrics, m -> m.snapshot().wsActiveConnections())
				.description("Current number of active authenticated WebSocket sessions")
				.register(registry);
		FunctionCounter.builder("sync_engine_ws_messages_received_total", metrics, m -> m.snapshot().wsMessagesReceived())
				.description("Total inbound STOMP frames validated by WebSocketMessageRouter")
				.register(registry);
		FunctionCounter.builder("sync_engine_ws_broadcasts_sent_total", metrics, m -> m.snapshot().wsBroadcastsSent())
				.description("Total room broadcasts dispatched")
				.register(registry);

		FunctionCounter.builder("sync_engine_crdt_ops_applied_total", metrics, m -> m.snapshot().operationsApplied())
				.description("Total CRDT operations applied")
				.register(registry);
		FunctionCounter.builder("sync_engine_crdt_ops_persisted_total", metrics, m -> m.snapshot().operationsPersisted())
				.description("Total CRDT operations durably persisted to MongoDB")
				.register(registry);
		Gauge.builder("sync_engine_persistence_queue_depth", metrics, m -> m.snapshot().pendingQueueDepth())
				.description("Current queued operations awaiting async MongoDB flush")
				.register(registry);
		FunctionCounter.builder("sync_engine_persistence_retries_total", metrics, m -> m.snapshot().persistenceRetries())
				.description("Total MongoDB persistence retry attempts")
				.register(registry);
		FunctionCounter.builder("sync_engine_persistence_failures_total", metrics, m -> m.snapshot().failedPersistenceWrites())
				.description("Total failed MongoDB persistence writes")
				.register(registry);
		FunctionCounter.builder("sync_engine_compactions_completed_total", metrics, m -> m.snapshot().compactionsCompleted())
				.description("Total RGA snapshot compactions completed")
				.register(registry);

		FunctionCounter.builder("sync_engine_chat_messages_persisted_total", metrics, m -> m.snapshot().chatMessagesPersisted())
				.description("Total real-time chat messages persisted")
				.register(registry);
		Gauge.builder("sync_engine_execution_queue_depth", metrics, m -> m.snapshot().executionQueueDepth())
				.description("Current queued/running sandboxed code executions")
				.register(registry);
		FunctionCounter.builder("sync_engine_executions_completed_total", metrics, m -> m.snapshot().executionsCompleted())
				.description("Total completed code executions")
				.register(registry);
		FunctionCounter.builder("sync_engine_rate_limit_violations_total", metrics, m -> m.snapshot().rateLimitViolations())
				.description("Total HTTP and WebSocket rate-limit rejections")
				.register(registry);

		Gauge.builder("sync_engine_crdt_process_p95_ms", metrics, m -> m.snapshot().crdtProcessLatency().p95Ms())
				.description("CRDT in-memory apply p95 latency in milliseconds")
				.register(registry);
		Gauge.builder("sync_engine_mongo_persist_p95_ms", metrics, m -> m.snapshot().mongoPersistLatency().p95Ms())
				.description("MongoDB persistence batch p95 latency in milliseconds")
				.register(registry);
		Gauge.builder("sync_engine_ack_latency_p95_ms", metrics, m -> m.snapshot().ackLatency().p95Ms())
				.description("End-to-end durable ACK p95 latency in milliseconds")
				.register(registry);
		Gauge.builder("sync_engine_redis_publish_p95_ms", metrics, m -> m.snapshot().redisPublishLatency().p95Ms())
				.description("Redis Pub/Sub publish p95 latency in milliseconds")
				.register(registry);
		Gauge.builder("sync_engine_chat_delivery_p95_ms", metrics, m -> m.snapshot().chatDeliveryLatency().p95Ms())
				.description("Chat persistence & broadcast p95 latency in milliseconds")
				.register(registry);
		Gauge.builder("sync_engine_execution_duration_p95_ms", metrics, m -> m.snapshot().executionDuration().p95Ms())
				.description("Sandboxed execution p95 duration in milliseconds")
				.register(registry);
	}
}
