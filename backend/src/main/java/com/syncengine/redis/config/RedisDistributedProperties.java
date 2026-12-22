package com.syncengine.redis.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Configuration properties governing Redis Pub/Sub cross-instance collaboration,
 * ephemeral presence TTLs, instance identity, and validation limits.
 */
@Validated
@ConfigurationProperties(prefix = "app.redis")
public record RedisDistributedProperties(
		boolean enabled,
		String instanceId,
		@NotBlank String channelPrefix,
		@NotBlank String keyPrefix,
		@Min(10) @Max(300) long presenceTtlSeconds,
		@Min(2000) @Max(60000) long heartbeatRefreshMs,
		@Min(1024) @Max(1048576) int maxEventBytes,
		@Min(200) @Max(10000) long publishTimeoutMs) {
}
