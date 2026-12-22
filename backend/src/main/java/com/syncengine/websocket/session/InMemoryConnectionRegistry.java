package com.syncengine.websocket.session;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.websocket.config.WebSocketProperties;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Thread-safe single-instance in-memory implementation of {@link ConnectionRegistry}.
 */
@Service
public class InMemoryConnectionRegistry implements ConnectionRegistry {

	private final Map<String, WebSocketConnectionMetadata> connectionsById = new ConcurrentHashMap<>();
	private final Map<String, Set<String>> connectionIdsByUser = new ConcurrentHashMap<>();
	private final WebSocketProperties properties;
	private ObjectProvider<SyncPerformanceMetrics> metricsProvider;

	public InMemoryConnectionRegistry(WebSocketProperties properties) {
		this.properties = properties;
	}

	@Autowired(required = false)
	public void setSyncPerformanceMetricsProvider(ObjectProvider<SyncPerformanceMetrics> provider) {
		this.metricsProvider = provider;
	}

	@Override
	public WebSocketConnectionMetadata register(
			String connectionId,
			String userId,
			String principalName,
			String username,
			Instant now) {
		WebSocketConnectionMetadata existing = connectionsById.get(connectionId);
		if (existing != null && existing.getStatus() == ConnectionStatus.CONNECTED) {
			return existing;
		}

		Set<String> userConnections = connectionIdsByUser.computeIfAbsent(
				userId, ignored -> ConcurrentHashMap.newKeySet());
		synchronized (userConnections) {
			if (userConnections.size() >= properties.maxConnectionsPerUser()
					&& !userConnections.contains(connectionId)) {
				throw new WebSocketProtocolException(
						"MAX_CONNECTIONS_EXCEEDED",
						"Maximum active WebSocket connections per user exceeded",
						false);
			}
			WebSocketConnectionMetadata metadata = new WebSocketConnectionMetadata(
					connectionId,
					userId,
					principalName,
					username,
					now,
					properties.seenMessageCacheSize());
			connectionsById.put(connectionId, metadata);
			userConnections.add(connectionId);
			SyncPerformanceMetrics m = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
			if (m != null) {
				m.setWsActiveConnections(connectionsById.size());
			}
			return metadata;
		}
	}

	@Override
	public Optional<WebSocketConnectionMetadata> findByConnectionId(String connectionId) {
		if (connectionId == null) {
			return Optional.empty();
		}
		return Optional.ofNullable(connectionsById.get(connectionId));
	}

	@Override
	public List<WebSocketConnectionMetadata> findByUserId(String userId) {
		Set<String> ids = connectionIdsByUser.get(userId);
		if (ids == null || ids.isEmpty()) {
			return List.of();
		}
		List<WebSocketConnectionMetadata> result = new ArrayList<>(ids.size());
		for (String id : ids) {
			WebSocketConnectionMetadata metadata = connectionsById.get(id);
			if (metadata != null && metadata.getStatus() == ConnectionStatus.CONNECTED) {
				result.add(metadata);
			}
		}
		return result;
	}

	@Override
	public void touchHeartbeat(String connectionId, Instant now) {
		WebSocketConnectionMetadata metadata = connectionsById.get(connectionId);
		if (metadata != null && metadata.getStatus() == ConnectionStatus.CONNECTED) {
			metadata.updateLastHeartbeatAt(now);
		}
	}

	@Override
	public List<WebSocketConnectionMetadata> findTimedOutConnections(Instant cutoff) {
		List<WebSocketConnectionMetadata> stale = new ArrayList<>();
		for (WebSocketConnectionMetadata metadata : connectionsById.values()) {
			if (metadata.getStatus() == ConnectionStatus.CONNECTED
					&& metadata.getLastHeartbeatAt().isBefore(cutoff)) {
				stale.add(metadata);
			}
		}
		return stale;
	}

	@Override
	public Optional<WebSocketConnectionMetadata> remove(String connectionId) {
		if (connectionId == null) {
			return Optional.empty();
		}
		WebSocketConnectionMetadata removed = connectionsById.remove(connectionId);
		if (removed == null) {
			return Optional.empty();
		}
		removed.markDisconnected();
		Set<String> userConnections = connectionIdsByUser.get(removed.getUserId());
		if (userConnections != null) {
			synchronized (userConnections) {
				userConnections.remove(connectionId);
				if (userConnections.isEmpty()) {
					connectionIdsByUser.remove(removed.getUserId(), userConnections);
				}
			}
		}
		SyncPerformanceMetrics m = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
		if (m != null) {
			m.setWsActiveConnections(connectionsById.size());
		}
		return Optional.of(removed);
	}

	@Override
	public Collection<WebSocketConnectionMetadata> findAllActive() {
		return List.copyOf(connectionsById.values());
	}

	@Override
	public int getActiveConnectionCount() {
		return connectionsById.size();
	}
}
