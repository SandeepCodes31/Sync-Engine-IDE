package com.syncengine.dto.response;

import java.time.Instant;

/**
 * Public, credential-free status view for distributed cross-instance synchronization.
 */
public record DistributedSystemStatusResponse(
		String instanceId,
		String status,
		boolean redisConnected,
		boolean publisherAvailable,
		boolean subscriberActive,
		Instant lastStateChangeAt) {
}
