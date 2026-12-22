package com.syncengine.redis.health;

import com.syncengine.redis.health.RedisHealthTracker.Snapshot;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.stereotype.Component;

/**
 * Spring Boot Actuator {@link HealthIndicator} exposing non-sensitive distributed
 * Redis Pub/Sub & multi-instance synchronization health.
 */
@Component("distributedCommunication")
public class DistributedCommunicationHealthIndicator implements HealthIndicator {

	private final RedisHealthTracker healthTracker;

	public DistributedCommunicationHealthIndicator(RedisHealthTracker healthTracker) {
		this.healthTracker = healthTracker;
	}

	@Override
	public Health health() {
		Snapshot snap = healthTracker.snapshot();
		Health.Builder builder = switch (snap.distributedStatus()) {
			case UP -> Health.up();
			case DEGRADED -> Health.status(new Status("DEGRADED"));
			case DISABLED -> Health.up();
		};
		Health.Builder builderWithDetails = builder
				.withDetail("instanceId", snap.instanceId())
				.withDetail("distributedStatus", snap.distributedStatus().name())
				.withDetail("redisConnected", snap.redisConnected())
				.withDetail("publisherAvailable", snap.publisherAvailable())
				.withDetail("subscriberActive", snap.subscriberActive())
				.withDetail("lastStateChangeAt", snap.lastStateChangeAt());
		if (snap.lastError() != null) {
			builderWithDetails.withDetail("lastError", snap.lastError());
		}
		return builderWithDetails.build();
	}
}
