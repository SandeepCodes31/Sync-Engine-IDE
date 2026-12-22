package com.syncengine.redis.presence;

import com.syncengine.presence.model.PresenceStatus;
import java.time.Instant;

/**
 * Ephemeral connection presence record stored under TTL in Redis to synchronize user/tab
 * presence across independent backend instances without storing WebSocket session objects.
 */
public record DistributedPresenceRecord(
		String connectionId,
		String instanceId,
		String userId,
		String displayName,
		String workspaceId,
		String activeDocumentId,
		String cursorColor,
		PresenceStatus status,
		Instant lastActivityAt) {
}
