package com.syncengine.redis.presence;

import com.syncengine.presence.model.PresenceConnectionRecord;
import com.syncengine.presence.model.RemoteCursorState;
import com.syncengine.presence.model.RemoteSelectionState;
import com.syncengine.redis.channel.RedisChannelRegistry;
import com.syncengine.redis.config.RedisDistributedProperties;
import com.syncengine.redis.health.RedisDiagnosticClassifier;
import com.syncengine.redis.health.RedisHealthTracker;
import com.syncengine.redis.service.InstanceIdentityService;
import com.syncengine.util.DateTimeUtil;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Coordinates ephemeral presence, active document viewer sets, instance leases, and latest
 * cursor/selection snapshots in Redis with explicit TTLs and ownership-safe cleanup.
 */
@Service
public class DistributedPresenceStore {

	private static final Logger log = LoggerFactory.getLogger(DistributedPresenceStore.class);

	private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
	private final RedisDistributedProperties properties;
	private final RedisChannelRegistry channelRegistry;
	private final InstanceIdentityService identityService;
	private final RedisHealthTracker healthTracker;
	private final ObjectMapper objectMapper;
	private final DateTimeUtil dateTimeUtil;

	public DistributedPresenceStore(
			ObjectProvider<StringRedisTemplate> redisTemplateProvider,
			RedisDistributedProperties properties,
			RedisChannelRegistry channelRegistry,
			InstanceIdentityService identityService,
			RedisHealthTracker healthTracker,
			ObjectMapper objectMapper,
			DateTimeUtil dateTimeUtil) {
		this.redisTemplateProvider = redisTemplateProvider;
		this.properties = properties;
		this.channelRegistry = channelRegistry;
		this.identityService = identityService;
		this.healthTracker = healthTracker;
		this.objectMapper = objectMapper;
		this.dateTimeUtil = dateTimeUtil;
	}

	public boolean isActive() {
		return properties.enabled()
				&& redisTemplateProvider.getIfAvailable() != null
				&& !healthTracker.isCircuitOpen();
	}

	public void syncConnection(PresenceConnectionRecord record, String previousDocumentId) {
		if (!isActive() || record == null) {
			return;
		}
		StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
		if (redis == null) {
			return;
		}

		try {
			Duration ttl = Duration.ofSeconds(properties.presenceTtlSeconds());
			Duration setSafetyTtl = Duration.ofSeconds(properties.presenceTtlSeconds() * 3L);

			DistributedPresenceRecord snapshot = new DistributedPresenceRecord(
					record.getConnectionId(),
					identityService.getInstanceId(),
					record.getUserId(),
					record.getDisplayName(),
					record.getWorkspaceId(),
					record.getActiveDocumentId(),
					record.getCursorColor(),
					record.getStatus(),
					record.getLastActivityAt());

			String connKey = channelRegistry.connectionKey(record.getConnectionId());
			redis.opsForValue().set(connKey, objectMapper.writeValueAsString(snapshot), ttl);

			String roomSetKey = channelRegistry.roomConnectionsKey(record.getWorkspaceId());
			redis.opsForSet().add(roomSetKey, record.getConnectionId());
			redis.expire(roomSetKey, setSafetyTtl);

			if (previousDocumentId != null && !previousDocumentId.equals(record.getActiveDocumentId())) {
				String prevDocKey = channelRegistry.documentConnectionsKey(
						record.getWorkspaceId(), previousDocumentId);
				redis.opsForSet().remove(prevDocKey, record.getConnectionId());
				redis.opsForHash().delete(
						channelRegistry.documentCursorsKey(record.getWorkspaceId(), previousDocumentId),
						record.getConnectionId());
				redis.opsForHash().delete(
						channelRegistry.documentSelectionsKey(record.getWorkspaceId(), previousDocumentId),
						record.getConnectionId());
			}

			if (record.getActiveDocumentId() != null) {
				String docSetKey = channelRegistry.documentConnectionsKey(
						record.getWorkspaceId(), record.getActiveDocumentId());
				redis.opsForSet().add(docSetKey, record.getConnectionId());
				redis.expire(docSetKey, setSafetyTtl);
			}
		} catch (Exception ex) {
			markStoreError("syncConnection", ex);
		}
	}

	public void removeOwnedConnection(String connectionId, String roomId, String previousDocumentId) {
		if (!isActive() || connectionId == null) {
			return;
		}
		StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
		if (redis == null) {
			return;
		}

		try {
			String connKey = channelRegistry.connectionKey(connectionId);
			String existingJson = redis.opsForValue().get(connKey);
			if (existingJson != null) {
				DistributedPresenceRecord existing = objectMapper.readValue(
						existingJson, DistributedPresenceRecord.class);
				if (!identityService.getInstanceId().equals(existing.instanceId())) {
					// Never delete another backend instance's live connection state
					return;
				}
			}

			redis.delete(connKey);
			if (roomId != null) {
				redis.opsForSet().remove(channelRegistry.roomConnectionsKey(roomId), connectionId);
				if (previousDocumentId != null) {
					redis.opsForSet().remove(
							channelRegistry.documentConnectionsKey(roomId, previousDocumentId),
							connectionId);
					redis.opsForHash().delete(
							channelRegistry.documentCursorsKey(roomId, previousDocumentId),
							connectionId);
					redis.opsForHash().delete(
							channelRegistry.documentSelectionsKey(roomId, previousDocumentId),
							connectionId);
				}
			}
		} catch (Exception ex) {
			markStoreError("removeOwnedConnection", ex);
		}
	}

	public List<DistributedPresenceRecord> findLiveRoomRecords(String roomId) {
		return fetchAndPruneRecords(channelRegistry.roomConnectionsKey(roomId));
	}

	public List<DistributedPresenceRecord> findLiveDocumentRecords(String roomId, String documentId) {
		return fetchAndPruneRecords(channelRegistry.documentConnectionsKey(roomId, documentId));
	}

	public void saveCursor(RemoteCursorState state) {
		if (!isActive() || state == null) {
			return;
		}
		StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
		if (redis == null) {
			return;
		}
		try {
			String key = channelRegistry.documentCursorsKey(state.workspaceId(), state.documentId());
			redis.opsForHash().put(key, state.connectionId(), objectMapper.writeValueAsString(state));
			redis.expire(key, Duration.ofSeconds(properties.presenceTtlSeconds() * 2L));
		} catch (Exception ex) {
			markStoreError("saveCursor", ex);
		}
	}

	public void removeCursor(String roomId, String documentId, String connectionId) {
		if (!isActive() || roomId == null || documentId == null || connectionId == null) {
			return;
		}
		StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
		if (redis == null) {
			return;
		}
		try {
			redis.opsForHash().delete(channelRegistry.documentCursorsKey(roomId, documentId), connectionId);
		} catch (Exception ex) {
			markStoreError("removeCursor", ex);
		}
	}

	public List<RemoteCursorState> findLiveDocumentCursors(
			String roomId,
			String documentId,
			String excludedConnectionId) {
		return fetchLiveHashEntries(
				channelRegistry.documentCursorsKey(roomId, documentId),
				RemoteCursorState.class,
				excludedConnectionId);
	}

	public void saveSelection(RemoteSelectionState state) {
		if (!isActive() || state == null) {
			return;
		}
		StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
		if (redis == null) {
			return;
		}
		try {
			String key = channelRegistry.documentSelectionsKey(state.workspaceId(), state.documentId());
			if (state.empty()) {
				redis.opsForHash().delete(key, state.connectionId());
			} else {
				redis.opsForHash().put(key, state.connectionId(), objectMapper.writeValueAsString(state));
				redis.expire(key, Duration.ofSeconds(properties.presenceTtlSeconds() * 2L));
			}
		} catch (Exception ex) {
			markStoreError("saveSelection", ex);
		}
	}

	public void removeSelection(String roomId, String documentId, String connectionId) {
		if (!isActive() || roomId == null || documentId == null || connectionId == null) {
			return;
		}
		StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
		if (redis == null) {
			return;
		}
		try {
			redis.opsForHash().delete(channelRegistry.documentSelectionsKey(roomId, documentId), connectionId);
		} catch (Exception ex) {
			markStoreError("removeSelection", ex);
		}
	}

	public List<RemoteSelectionState> findLiveDocumentSelections(
			String roomId,
			String documentId,
			String excludedConnectionId) {
		return fetchLiveHashEntries(
				channelRegistry.documentSelectionsKey(roomId, documentId),
				RemoteSelectionState.class,
				excludedConnectionId);
	}

	public void renewInstanceAndLocalConnections(Collection<PresenceConnectionRecord> localRecords) {
		if (!isActive()) {
			return;
		}
		StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
		if (redis == null) {
			return;
		}

		try {
			Duration ttl = Duration.ofSeconds(properties.presenceTtlSeconds());
			Map<String, String> instanceMeta = new HashMap<>();
			instanceMeta.put("instanceId", identityService.getInstanceId());
			instanceMeta.put("lastSeenAt", dateTimeUtil.nowUtc().toString());
			instanceMeta.put("localConnectionCount", String.valueOf(localRecords.size()));
			redis.opsForValue().set(
					channelRegistry.instanceKey(identityService.getInstanceId()),
					objectMapper.writeValueAsString(instanceMeta),
					ttl);

			for (PresenceConnectionRecord record : localRecords) {
				syncConnection(record, null);
			}
		} catch (Exception ex) {
			markStoreError("renewInstanceAndLocalConnections", ex);
		}
	}

	public void unregisterInstanceOnShutdown(Collection<PresenceConnectionRecord> localRecords) {
		if (!isActive()) {
			return;
		}
		StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
		if (redis == null) {
			return;
		}
		try {
			for (PresenceConnectionRecord record : localRecords) {
				removeOwnedConnection(
						record.getConnectionId(),
						record.getWorkspaceId(),
						record.getActiveDocumentId());
			}
			redis.delete(channelRegistry.instanceKey(identityService.getInstanceId()));
		} catch (Exception ex) {
			log.debug("Ignored Redis cleanup error during shutdown: {}", ex.getMessage());
		}
	}

	private List<DistributedPresenceRecord> fetchAndPruneRecords(String setKey) {
		if (!isActive()) {
			return List.of();
		}
		StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
		if (redis == null) {
			return List.of();
		}
		try {
			Set<String> memberIds = redis.opsForSet().members(setKey);
			if (memberIds == null || memberIds.isEmpty()) {
				return List.of();
			}
			List<String> orderedIds = new ArrayList<>(memberIds);
			List<String> connKeys = orderedIds.stream()
					.map(channelRegistry::connectionKey)
					.toList();
			List<String> values = redis.opsForValue().multiGet(connKeys);
			if (values == null) {
				return List.of();
			}

			List<DistributedPresenceRecord> live = new ArrayList<>(orderedIds.size());
			List<String> expiredIds = new ArrayList<>();
			for (int i = 0; i < orderedIds.size(); i++) {
				String json = values.get(i);
				if (json == null) {
					expiredIds.add(orderedIds.get(i));
					continue;
				}
				try {
					live.add(objectMapper.readValue(json, DistributedPresenceRecord.class));
				} catch (Exception parseEx) {
					expiredIds.add(orderedIds.get(i));
				}
			}

			if (!expiredIds.isEmpty()) {
				redis.opsForSet().remove(setKey, expiredIds.toArray(Object[]::new));
			}
			return live;
		} catch (Exception ex) {
			markStoreError("fetchAndPruneRecords", ex);
			return List.of();
		}
	}

	private <T> List<T> fetchLiveHashEntries(
			String hashKey,
			Class<T> type,
			String excludedConnectionId) {
		if (!isActive()) {
			return List.of();
		}
		StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
		if (redis == null) {
			return List.of();
		}
		try {
			Map<Object, Object> entries = redis.opsForHash().entries(hashKey);
			if (entries.isEmpty()) {
				return List.of();
			}
			List<String> candidateConnIds = entries.keySet().stream()
					.map(String::valueOf)
					.filter(id -> excludedConnectionId == null || !excludedConnectionId.equals(id))
					.toList();
			if (candidateConnIds.isEmpty()) {
				return List.of();
			}

			List<String> connKeys = candidateConnIds.stream()
					.map(channelRegistry::connectionKey)
					.toList();
			List<String> liveConnValues = redis.opsForValue().multiGet(connKeys);
			Set<String> staleConnIds = new LinkedHashSet<>();
			List<T> results = new ArrayList<>(candidateConnIds.size());

			for (int i = 0; i < candidateConnIds.size(); i++) {
				String connId = candidateConnIds.get(i);
				boolean alive = liveConnValues != null && liveConnValues.get(i) != null;
				if (!alive) {
					staleConnIds.add(connId);
					continue;
				}
				Object raw = entries.get(connId);
				if (raw instanceof String json) {
					try {
						results.add(objectMapper.readValue(json, type));
					} catch (Exception ignored) {
						staleConnIds.add(connId);
					}
				}
			}

			if (!staleConnIds.isEmpty()) {
				redis.opsForHash().delete(hashKey, staleConnIds.toArray(Object[]::new));
			}
			return results;
		} catch (Exception ex) {
			markStoreError("fetchLiveHashEntries", ex);
			return List.of();
		}
	}

	private void markStoreError(String op, Exception ex) {
		String diagnosed = RedisDiagnosticClassifier.format(ex);
		var transition = healthTracker.markDegraded("Redis presence " + op + " failed: " + diagnosed, true);
		if (transition != RedisHealthTracker.StateTransition.UNCHANGED || !Objects.equals(op, "renewInstanceAndLocalConnections")) {
			log.warn("Redis store operation '{}' failed (degraded): {}", op, diagnosed);
		}
	}
}
