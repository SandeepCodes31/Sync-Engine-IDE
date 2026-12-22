package com.syncengine.websocket.session;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Connection metadata storage boundary designed to allow drop-in distributed
 * synchronization (e.g. Redis-backed registries in Phase 12).
 */
public interface ConnectionRegistry {

	WebSocketConnectionMetadata register(
			String connectionId,
			String userId,
			String principalName,
			String username,
			Instant now);

	Optional<WebSocketConnectionMetadata> findByConnectionId(String connectionId);

	List<WebSocketConnectionMetadata> findByUserId(String userId);

	void touchHeartbeat(String connectionId, Instant now);

	List<WebSocketConnectionMetadata> findTimedOutConnections(Instant cutoff);

	Optional<WebSocketConnectionMetadata> remove(String connectionId);

	Collection<WebSocketConnectionMetadata> findAllActive();

	int getActiveConnectionCount();
}
