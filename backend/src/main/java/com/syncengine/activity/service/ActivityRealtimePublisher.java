package com.syncengine.activity.service;

import com.syncengine.activity.dto.ActivityResponse;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.redis.event.DistributedEventEnvelope;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.publisher.RedisEventPublisher;
import com.syncengine.redis.service.InstanceIdentityService;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.service.WebSocketMessageSender;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Distributes persisted workspace activity events in real time to authorized
 * workspace members via STOMP ({@code /user/queue/ws}) locally and Redis Pub/Sub
 * across Sync Engine backend instances.
 */
@Service
public class ActivityRealtimePublisher {

	private static final Logger log = LoggerFactory.getLogger(ActivityRealtimePublisher.class);
	private static final Set<String> FORBIDDEN_KEYS = Set.of(
			"email", "password", "passwordHash", "secret", "jwt", "accessToken", "refreshToken");

	private final WebSocketMessageSender messageSender;
	private final WorkspaceRepository workspaceRepository;
	private final InstanceIdentityService identityService;
	private final ObjectMapper objectMapper;
	private ObjectProvider<RedisEventPublisher> redisEventPublisherProvider;

	public ActivityRealtimePublisher(
			WebSocketMessageSender messageSender,
			WorkspaceRepository workspaceRepository,
			InstanceIdentityService identityService,
			ObjectMapper objectMapper) {
		this.messageSender = messageSender;
		this.workspaceRepository = workspaceRepository;
		this.identityService = identityService;
		this.objectMapper = objectMapper;
	}

	@Autowired(required = false)
	public void setRedisEventPublisherProvider(ObjectProvider<RedisEventPublisher> provider) {
		this.redisEventPublisherProvider = provider;
	}

	public void publishActivity(
			ActivityResponse activity,
			boolean isUpdate,
			Collection<String> explicitAuthorizedUserIds) {
		if (activity == null || activity.workspaceId() == null) {
			return;
		}
		List<String> recipientIds = resolveAuthorizedRecipients(
				activity.workspaceId(), explicitAuthorizedUserIds);
		if (recipientIds.isEmpty()) {
			return;
		}

		WsMessageType wsType = isUpdate
				? WsMessageType.ACTIVITY_UPDATED
				: WsMessageType.ACTIVITY_CREATED;
		DistributedEventType distType = isUpdate
				? DistributedEventType.ACTIVITY_UPDATED
				: DistributedEventType.ACTIVITY_CREATED;

		@SuppressWarnings("unchecked")
		Map<String, Object> serializedActivity = sanitizeMap(
				objectMapper.convertValue(activity, Map.class));
		Map<String, Object> wsPayload = new LinkedHashMap<>();
		wsPayload.put("workspaceId", activity.workspaceId());
		wsPayload.put("activityId", activity.id());
		wsPayload.put("activity", serializedActivity);

		WsEnvelope envelope = messageSender.createEnvelope(
				wsType,
				activity.workspaceId(),
				"act-" + UUID.randomUUID(),
				wsPayload);

		for (String userId : recipientIds) {
			messageSender.sendToUserConnections(userId, envelope);
		}

		RedisEventPublisher redisPub = redisEventPublisherProvider != null
				? redisEventPublisherProvider.getIfAvailable()
				: null;
		if (redisPub != null) {
			Map<String, Object> distPayload = new LinkedHashMap<>(wsPayload);
			distPayload.put("targetUserIds", recipientIds);
			distPayload.put("wsType", wsType.name());
			String actor = (activity.actorUserId() != null && !activity.actorUserId().isBlank())
					? activity.actorUserId()
					: identityService.getInstanceId();
			redisPub.publishAsync(
					distType,
					activity.workspaceId(),
					null,
					actor,
					null,
					distPayload);
		}
	}

	public void handleDistributedActivityEvent(DistributedEventEnvelope envelope) {
		if (envelope == null || envelope.roomId() == null) {
			return;
		}
		WsMessageType wsType = envelope.eventType() == DistributedEventType.ACTIVITY_UPDATED
				? WsMessageType.ACTIVITY_UPDATED
				: WsMessageType.ACTIVITY_CREATED;

		Map<String, Object> rawPayload = envelope.payload() != null ? envelope.payload() : Map.of();
		List<String> candidateUserIds = extractTargetUserIds(rawPayload);
		if (candidateUserIds.isEmpty()) {
			return;
		}

		// Re-verify live workspace membership on receiving instance so removed users never receive leaked events
		Set<String> activeMemberIds = resolveCurrentWorkspaceMembers(envelope.roomId());
		if (activeMemberIds.isEmpty()) {
			return;
		}

		Map<String, Object> clientPayload = new LinkedHashMap<>(sanitizeMap(rawPayload));
		clientPayload.remove("targetUserIds");
		clientPayload.remove("wsType");

		WsEnvelope outbound = WsEnvelope.of(
				"dist-" + envelope.eventId(),
				wsType,
				envelope.roomId(),
				null,
				envelope.timestamp(),
				clientPayload);

		for (String targetUserId : candidateUserIds) {
			if (activeMemberIds.contains(targetUserId)) {
				messageSender.sendToUserConnections(targetUserId, outbound);
			}
		}
	}

	private List<String> resolveAuthorizedRecipients(
			String workspaceId,
			Collection<String> explicitUserIds) {
		if (explicitUserIds != null && !explicitUserIds.isEmpty()) {
			return new ArrayList<>(new LinkedHashSet<>(
					explicitUserIds.stream().filter(id -> id != null && !id.isBlank()).toList()));
		}
		return new ArrayList<>(resolveCurrentWorkspaceMembers(workspaceId));
	}

	private Set<String> resolveCurrentWorkspaceMembers(String workspaceId) {
		try {
			Workspace workspace = workspaceRepository.findById(workspaceId).orElse(null);
			if (workspace == null || workspace.getMembers() == null) {
				return Set.of();
			}
			Set<String> memberIds = new LinkedHashSet<>();
			for (WorkspaceMember member : workspace.getMembers()) {
				if (member.getUserId() != null && !member.getUserId().isBlank()) {
					memberIds.add(member.getUserId());
				}
			}
			return memberIds;
		} catch (Exception ex) {
			log.warn("Failed resolving workspace members for activity delivery workspace={}: {}",
					workspaceId, ex.getMessage());
			return Set.of();
		}
	}

	private static List<String> extractTargetUserIds(Map<String, Object> payload) {
		Object raw = payload.get("targetUserIds");
		if (!(raw instanceof List<?> list)) {
			return List.of();
		}
		List<String> result = new ArrayList<>(list.size());
		for (Object item : list) {
			if (item != null) {
				String s = String.valueOf(item).trim();
				if (!s.isBlank()) {
					result.add(s);
				}
			}
		}
		return result;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> sanitizeMap(Map<?, ?> source) {
		if (source == null || source.isEmpty()) {
			return Map.of();
		}
		Map<String, Object> copy = new LinkedHashMap<>();
		for (Map.Entry<?, ?> entry : source.entrySet()) {
			if (entry.getKey() == null) {
				continue;
			}
			String key = String.valueOf(entry.getKey());
			if (FORBIDDEN_KEYS.contains(key)) {
				continue;
			}
			Object value = entry.getValue();
			if (value instanceof Map<?, ?> nested) {
				copy.put(key, sanitizeMap(nested));
			} else if (value != null) {
				copy.put(key, value);
			}
		}
		return copy;
	}
}
