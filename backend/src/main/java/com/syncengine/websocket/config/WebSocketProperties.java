package com.syncengine.websocket.config;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Configuration bounds and timing parameters for the Phase 9 WebSocket layer.
 *
 * <p>Defaults use a 15s heartbeat check interval and 45s timeout (3x interval) so browser tab
 * background throttling does not trigger false disconnects while still reclaiming dead sockets
 * within under a minute.
 */
@Validated
@ConfigurationProperties(prefix = "app.websocket")
public record WebSocketProperties(
		@Positive int maxConnectionsPerUser,
		@Positive int maxRoomsPerConnection,
		@Positive int maxMessageLength,
		@Positive long heartbeatIntervalMs,
		@Positive long heartbeatTimeoutMs,
		@Positive int rateLimitWindowSeconds,
		@Positive int maxMessagesPerWindow,
		@Positive int seenMessageCacheSize) {
}
