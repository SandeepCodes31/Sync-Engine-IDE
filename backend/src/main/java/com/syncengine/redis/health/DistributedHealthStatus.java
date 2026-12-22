package com.syncengine.redis.health;

/**
 * Operational state of cross-instance Redis Pub/Sub & ephemeral presence communication.
 */
public enum DistributedHealthStatus {
	UP,
	DEGRADED,
	DISABLED
}
