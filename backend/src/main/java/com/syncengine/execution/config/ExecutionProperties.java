package com.syncengine.execution.config;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Validated configuration for isolated Docker-backed code execution and resource governance.
 */
@Validated
@ConfigurationProperties(prefix = "app.execution")
public record ExecutionProperties(
		boolean enabled,
		@NotBlank String dockerBinary,
		String tempBaseDir,
		@Min(1) int maxConcurrentExecutions,
		@Min(1) int maxQueuedExecutions,
		@Min(1) int maxPendingPerUser,
		@Min(1) int rateLimitWindowSeconds,
		@Min(1) int maxSubmissionsPerWindow,
		@Min(500) long defaultTimeoutMs,
		@Min(1000) long compileTimeoutMs,
		@DefaultValue("60000") @Min(1000) long interactiveTimeoutMs,
		@Min(1024) int maxSourceBytes,
		@Min(1024) int maxStdinBytes,
		@Min(4096) int maxOutputBytes,
		@DecimalMin("0.1") double cpus,
		@Min(4) int pidsLimit,
		@Min(1000) long capabilityCacheMs,
		@NotBlank String javaImage,
		@Min(64) int javaMemoryMb,
		@NotBlank String pythonImage,
		@Min(32) int pythonMemoryMb,
		@NotBlank String cppImage,
		@Min(64) int cppMemoryMb,
		@NotBlank String javascriptImage,
		@Min(32) int javascriptMemoryMb) {
}
