package com.syncengine.websocket.protocol;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Standardized, versioned WebSocket message envelope shared across client and server messages.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record WsEnvelope(
		@JsonProperty("protocolVersion") Integer protocolVersion,
		@JsonProperty("messageId") String messageId,
		@JsonProperty("type") WsMessageType type,
		@JsonProperty("roomId") String roomId,
		@JsonProperty("correlationId") String correlationId,
		@JsonProperty("timestamp") Instant timestamp,
		@JsonProperty("payload") Map<String, Object> payload) {

	public static final int CURRENT_PROTOCOL_VERSION = 1;

	@JsonCreator
	public WsEnvelope {
		payload = payload == null
				? Map.of()
				: Collections.unmodifiableMap(new LinkedHashMap<>(payload));
	}

	public static WsEnvelope of(
			String messageId,
			WsMessageType type,
			String roomId,
			String correlationId,
			Instant timestamp,
			Map<String, Object> payload) {
		return new WsEnvelope(
				CURRENT_PROTOCOL_VERSION,
				messageId,
				type,
				roomId,
				correlationId,
				timestamp,
				payload);
	}
}
