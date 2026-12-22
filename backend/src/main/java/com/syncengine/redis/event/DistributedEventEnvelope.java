package com.syncengine.redis.event;

import java.time.Instant;
import java.util.Collections;
import java.util.Map;

/**
 * Common validated envelope serialized over Redis Pub/Sub channels between Sync Engine
 * backend instances. Never embeds JWTs, refresh tokens, passwords, or secrets.
 */
public record DistributedEventEnvelope(
		String eventId,
		DistributedEventType eventType,
		int protocolVersion,
		String sourceInstanceId,
		String workspaceId,
		String roomId,
		String documentId,
		String userId,
		String connectionId,
		Instant timestamp,
		Map<String, Object> payload) {

	public static final int CURRENT_PROTOCOL_VERSION = 1;

	public DistributedEventEnvelope {
		payload = payload == null ? Map.of() : Collections.unmodifiableMap(payload);
	}
}
