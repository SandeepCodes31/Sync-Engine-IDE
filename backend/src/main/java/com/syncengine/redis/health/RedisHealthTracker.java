package com.syncengine.redis.health;

import com.syncengine.redis.config.RedisDistributedProperties;
import com.syncengine.redis.service.InstanceIdentityService;
import com.syncengine.util.DateTimeUtil;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Service;

/**
 * Thread-safe tracker of Redis Pub/Sub connectivity, subscriber liveness, publish health,
 * and state transitions used by health indicators, outage recovery, and WebSocket notices.
 */
@Service
public class RedisHealthTracker {

	private final boolean enabled;
	private final String instanceId;
	private final DateTimeUtil dateTimeUtil;

	private final AtomicBoolean redisConnected = new AtomicBoolean(false);
	private final AtomicBoolean publisherAvailable = new AtomicBoolean(false);
	private final AtomicBoolean subscriberActive = new AtomicBoolean(false);
	private final AtomicBoolean circuitOpen = new AtomicBoolean(false);
	private final AtomicReference<String> lastError = new AtomicReference<>(null);
	private final AtomicReference<Instant> lastStateChangeAt;
	private final AtomicReference<DistributedHealthStatus> lastObservedStatus;
	private final AtomicLong publishedCount = new AtomicLong(0);
	private final AtomicLong receivedCount = new AtomicLong(0);
	private final AtomicLong failedPublishCount = new AtomicLong(0);

	public RedisHealthTracker(
			RedisDistributedProperties properties,
			InstanceIdentityService instanceIdentityService,
			DateTimeUtil dateTimeUtil) {
		this.enabled = properties.enabled();
		this.instanceId = instanceIdentityService.getInstanceId();
		this.dateTimeUtil = dateTimeUtil;
		Instant now = dateTimeUtil.nowUtc();
		this.lastStateChangeAt = new AtomicReference<>(now);
		this.lastObservedStatus = new AtomicReference<>(
				enabled ? DistributedHealthStatus.DEGRADED : DistributedHealthStatus.DISABLED);
	}

	public boolean isEnabled() {
		return enabled;
	}

	public boolean isCircuitOpen() {
		return circuitOpen.get();
	}

	public synchronized StateTransition markOperational(boolean subscriberRunning) {
		if (!enabled) {
			return StateTransition.UNCHANGED;
		}
		DistributedHealthStatus before = getOverallStatus();
		redisConnected.set(true);
		publisherAvailable.set(true);
		subscriberActive.set(subscriberRunning);
		circuitOpen.set(false);
		lastError.set(null);
		return recordTransitionIfChanged(before);
	}

	public synchronized StateTransition markPublishSuccess() {
		publishedCount.incrementAndGet();
		if (!enabled) {
			return StateTransition.UNCHANGED;
		}
		DistributedHealthStatus before = getOverallStatus();
		redisConnected.set(true);
		publisherAvailable.set(true);
		circuitOpen.set(false);
		return recordTransitionIfChanged(before);
	}

	public synchronized void markReceiveSuccess() {
		receivedCount.incrementAndGet();
		if (enabled) {
			redisConnected.set(true);
			subscriberActive.set(true);
			circuitOpen.set(false);
		}
	}

	public synchronized StateTransition markDegraded(String reason, boolean keepSubscriberFlag) {
		if (!enabled) {
			return StateTransition.UNCHANGED;
		}
		DistributedHealthStatus before = getOverallStatus();
		redisConnected.set(false);
		publisherAvailable.set(false);
		circuitOpen.set(true);
		if (!keepSubscriberFlag) {
			subscriberActive.set(false);
		}
		lastError.set(sanitizeError(reason));
		return recordTransitionIfChanged(before);
	}

	public synchronized StateTransition markPublishFailure(String reason) {
		failedPublishCount.incrementAndGet();
		if (!enabled) {
			return StateTransition.UNCHANGED;
		}
		DistributedHealthStatus before = getOverallStatus();
		redisConnected.set(false);
		publisherAvailable.set(false);
		circuitOpen.set(true);
		lastError.set(sanitizeError(reason));
		return recordTransitionIfChanged(before);
	}

	public synchronized StateTransition markSubscriberError(String reason) {
		if (!enabled) {
			return StateTransition.UNCHANGED;
		}
		DistributedHealthStatus before = getOverallStatus();
		subscriberActive.set(false);
		redisConnected.set(false);
		circuitOpen.set(true);
		lastError.set(sanitizeError(reason));
		return recordTransitionIfChanged(before);
	}

	private static String sanitizeError(String reason) {
		return RedisDiagnosticClassifier.sanitize(reason);
	}

	public DistributedHealthStatus getOverallStatus() {
		if (!enabled) {
			return DistributedHealthStatus.DISABLED;
		}
		boolean up = redisConnected.get() && publisherAvailable.get() && subscriberActive.get();
		return up ? DistributedHealthStatus.UP : DistributedHealthStatus.DEGRADED;
	}

	public Snapshot snapshot() {
		return new Snapshot(
				enabled,
				instanceId,
				getOverallStatus(),
				redisConnected.get(),
				publisherAvailable.get(),
				subscriberActive.get(),
				lastError.get(),
				lastStateChangeAt.get(),
				publishedCount.get(),
				receivedCount.get(),
				failedPublishCount.get());
	}

	private StateTransition recordTransitionIfChanged(DistributedHealthStatus before) {
		DistributedHealthStatus after = getOverallStatus();
		if (before == after) {
			return StateTransition.UNCHANGED;
		}
		lastObservedStatus.set(after);
		lastStateChangeAt.set(dateTimeUtil.nowUtc());
		if (after == DistributedHealthStatus.UP) {
			return StateTransition.RECOVERED_TO_UP;
		}
		if (after == DistributedHealthStatus.DEGRADED) {
			return StateTransition.ENTERED_DEGRADED;
		}
		return StateTransition.UNCHANGED;
	}

	public enum StateTransition {
		UNCHANGED,
		RECOVERED_TO_UP,
		ENTERED_DEGRADED
	}

	public record Snapshot(
			boolean enabled,
			String instanceId,
			DistributedHealthStatus distributedStatus,
			boolean redisConnected,
			boolean publisherAvailable,
			boolean subscriberActive,
			String lastError,
			Instant lastStateChangeAt,
			long publishedCount,
			long receivedCount,
			long failedPublishCount) {
	}
}
