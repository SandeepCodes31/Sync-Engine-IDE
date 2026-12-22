package com.syncengine.service;

import com.syncengine.controller.CrdtSyncController;
import com.syncengine.dto.response.CrdtProtocolMessageResponse;
import com.syncengine.redis.event.DistributedEventEnvelope;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.publisher.RedisEventPublisher;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * Relays Yjs CRDT protocol messages locally and across backend instances via Redis Pub/Sub.
 */
@Service
public class YjsDistributedRelayService {

	private final SimpMessagingTemplate messagingTemplate;
	private final ObjectMapper objectMapper;
	private ObjectProvider<RedisEventPublisher> redisEventPublisherProvider;

	public YjsDistributedRelayService(
			SimpMessagingTemplate messagingTemplate,
			ObjectMapper objectMapper) {
		this.messagingTemplate = messagingTemplate;
		this.objectMapper = objectMapper;
	}

	@Autowired(required = false)
	public void setRedisEventPublisherProvider(ObjectProvider<RedisEventPublisher> provider) {
		this.redisEventPublisherProvider = provider;
	}

	public void publishLocalAndBroadcast(
			CrdtProtocolMessageResponse message,
			String actorUserId,
			String clientSessionId) {
		if (message == null || message.workspaceId() == null || message.fileId() == null) {
			return;
		}
		String topic = CrdtSyncController.documentTopic(message.workspaceId(), message.fileId());
		messagingTemplate.convertAndSend(topic, message);
		publishDistributedOnly(message, actorUserId, clientSessionId);
	}

	public void publishDistributedOnly(
			CrdtProtocolMessageResponse message,
			String actorUserId,
			String clientSessionId) {
		if (message == null || message.workspaceId() == null || message.fileId() == null) {
			return;
		}
		if (redisEventPublisherProvider == null) {
			return;
		}
		redisEventPublisherProvider.ifAvailable(publisher -> {
			Map<?, ?> payloadMap = objectMapper.convertValue(message, Map.class);
			@SuppressWarnings("unchecked")
			Map<String, Object> safeMap = (Map<String, Object>) payloadMap;
			publisher.publishAsync(
					DistributedEventType.YJS_DOCUMENT_EVENT,
					message.workspaceId(),
					message.fileId(),
					actorUserId != null ? actorUserId : message.senderId(),
					clientSessionId != null ? clientSessionId : message.clientSessionId(),
					Map.of("message", safeMap));
		});
	}

	public void handleDistributedEvent(DistributedEventEnvelope envelope) {
		if (envelope == null || envelope.payload() == null) {
			return;
		}
		Object rawMessage = envelope.payload().get("message");
		if (rawMessage == null) {
			return;
		}
		CrdtProtocolMessageResponse message =
				objectMapper.convertValue(rawMessage, CrdtProtocolMessageResponse.class);
		if (message == null || message.workspaceId() == null || message.fileId() == null) {
			return;
		}
		messagingTemplate.convertAndSend(
				CrdtSyncController.documentTopic(message.workspaceId(), message.fileId()),
				message);
	}
}
