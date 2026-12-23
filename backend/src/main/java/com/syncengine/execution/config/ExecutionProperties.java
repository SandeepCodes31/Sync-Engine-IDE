package com.syncengine.execution.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Validated governance and resource limits for workspace-scoped code execution.
 * Provider activation is governed solely by {@link OnlineCompilerProperties#enabled()}.
 */
@Validated
@ConfigurationProperties(prefix = "app.execution")
public record ExecutionProperties(
		@DefaultValue("4") @Min(1) int maxConcurrentExecutions,
		@DefaultValue("12") @Min(1) int maxQueuedExecutions,
		@DefaultValue("2") @Min(1) int maxPendingPerUser,
		@DefaultValue("60") @Min(1) int rateLimitWindowSeconds,
		@DefaultValue("20") @Min(1) int maxSubmissionsPerWindow,
		@DefaultValue("102400") @Min(1024) int maxSourceBytes,
		@DefaultValue("32768") @Min(1024) int maxStdinBytes,
		@DefaultValue("1048576") @Min(4096) int maxOutputBytes,
		@DefaultValue("60000") @Min(1000) long capabilityCacheMs) {

	@ConstructorBinding
	public ExecutionProperties {
	}
}
