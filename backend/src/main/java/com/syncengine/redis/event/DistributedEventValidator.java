package com.syncengine.redis.event;

import com.syncengine.redis.config.RedisDistributedProperties;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Treats incoming and outgoing Redis Pub/Sub envelopes as untrusted input, validating
 * protocol version, metadata scopes, payload size limits, and banning credential fields.
 */
@Component
public class DistributedEventValidator {

	private static final Pattern ROOM_ID_PATTERN = Pattern.compile("^[a-fA-F0-9]{24}$");
	private static final Set<String> FORBIDDEN_PAYLOAD_KEYS = Set.of(
			"password", "passwordHash", "jwt", "accessToken", "refreshToken", "secret", "email");

	private final RedisDistributedProperties properties;

	public DistributedEventValidator(RedisDistributedProperties properties) {
		this.properties = properties;
	}

	public void validate(DistributedEventEnvelope envelope, int serializedByteLength) {
		if (envelope == null) {
			throw new IllegalArgumentException("Distributed event envelope must not be null");
		}
		if (serializedByteLength > properties.maxEventBytes()) {
			throw new IllegalArgumentException(
					"Distributed event exceeds max size (" + serializedByteLength + " > " + properties.maxEventBytes() + ")");
		}
		if (envelope.eventId() == null || envelope.eventId().isBlank() || envelope.eventId().length() > 128) {
			throw new IllegalArgumentException("Distributed event requires valid eventId");
		}
		if (envelope.eventType() == null) {
			throw new IllegalArgumentException("Distributed event requires eventType");
		}
		if (envelope.protocolVersion() != DistributedEventEnvelope.CURRENT_PROTOCOL_VERSION) {
			throw new IllegalArgumentException(
					"Unsupported distributed protocol version: " + envelope.protocolVersion());
		}
		if (envelope.sourceInstanceId() == null || envelope.sourceInstanceId().isBlank()
				|| envelope.sourceInstanceId().length() > 128) {
			throw new IllegalArgumentException("Distributed event requires valid sourceInstanceId");
		}
		if (envelope.timestamp() == null) {
			throw new IllegalArgumentException("Distributed event requires timestamp");
		}

		validateScopeMetadata(envelope);
		validateNoSensitiveFields(envelope.payload());
	}

	private void validateScopeMetadata(DistributedEventEnvelope envelope) {
		DistributedEventType type = envelope.eventType();
		if (type == DistributedEventType.INSTANCE_HEARTBEAT_SYNC) {
			return;
		}
		if (type == DistributedEventType.USER_SETTINGS_UPDATED
				|| type == DistributedEventType.SESSION_REVOKED) {
			if (envelope.userId() == null || envelope.userId().isBlank()) {
				throw new IllegalArgumentException("userId is required for " + type);
			}
			return;
		}
		if (envelope.roomId() == null || !ROOM_ID_PATTERN.matcher(envelope.roomId()).matches()) {
			throw new IllegalArgumentException("Invalid or missing roomId for event " + type);
		}
		if (envelope.workspaceId() != null && !envelope.workspaceId().equals(envelope.roomId())) {
			throw new IllegalArgumentException("workspaceId must match roomId scope");
		}
		if ((type == DistributedEventType.CRDT_OPERATION
				|| type == DistributedEventType.CURSOR_UPDATE
				|| type == DistributedEventType.SELECTION_UPDATE
				|| type == DistributedEventType.DOCUMENT_VIEW_CHANGED)
				&& (envelope.documentId() == null || envelope.documentId().isBlank())) {
			throw new IllegalArgumentException("documentId is required for " + type);
		}
		if (type != DistributedEventType.CRDT_OPERATION
				&& (envelope.userId() == null || envelope.userId().isBlank())) {
			throw new IllegalArgumentException("userId is required for " + type);
		}
	}

	private void validateNoSensitiveFields(Map<?, ?> map) {
		if (map == null || map.isEmpty()) {
			return;
		}
		for (Map.Entry<?, ?> entry : map.entrySet()) {
			if (entry.getKey() != null) {
				String key = String.valueOf(entry.getKey());
				if (FORBIDDEN_PAYLOAD_KEYS.contains(key)) {
					throw new IllegalArgumentException("Forbidden sensitive field in distributed payload: " + key);
				}
			}
			if (entry.getValue() instanceof Map<?, ?> nested) {
				validateNoSensitiveFields(nested);
			}
		}
	}
}
