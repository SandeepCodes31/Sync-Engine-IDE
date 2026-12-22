package com.syncengine.redis.serializer;

import com.syncengine.redis.event.DistributedEventEnvelope;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * JSON serializer/deserializer for {@link DistributedEventEnvelope} using the application's
 * Jackson 3 {@link ObjectMapper}.
 */
@Component
public class DistributedEventSerializer {

	private final ObjectMapper objectMapper;

	public DistributedEventSerializer(ObjectMapper objectMapper) {
		this.objectMapper = objectMapper;
	}

	public String serialize(DistributedEventEnvelope envelope) {
		try {
			return objectMapper.writeValueAsString(envelope);
		} catch (JacksonException ex) {
			throw new IllegalStateException("Failed to serialize distributed Redis event", ex);
		}
	}

	public DistributedEventEnvelope deserialize(byte[] rawBytes) {
		if (rawBytes == null || rawBytes.length == 0) {
			throw new IllegalArgumentException("Empty Redis message payload");
		}
		try {
			return objectMapper.readValue(rawBytes, DistributedEventEnvelope.class);
		} catch (JacksonException ex) {
			String snippet = new String(
					rawBytes,
					0,
					Math.min(rawBytes.length, 160),
					StandardCharsets.UTF_8);
			throw new IllegalArgumentException("Malformed Redis JSON event: " + snippet, ex);
		}
	}
}
