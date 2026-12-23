package com.syncengine.execution.config;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Validated configuration for isolated Docker-backed code execution (local daemon or
 * authenticated HTTPS remote execution service) and resource governance.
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
		@Min(32) int javascriptMemoryMb,
		@DefaultValue("local") @NotBlank String mode,
		@DefaultValue("") String remoteUrl,
		@DefaultValue("") String remoteAuthToken,
		@DefaultValue("") String dockerHost,
		@DefaultValue("") String dockerTlsVerify,
		@DefaultValue("") String dockerCertPath,
		@DefaultValue("5000") @Min(500) long dockerConnectTimeoutMs,
		@DefaultValue("30000") @Min(1000) long dockerOperationTimeoutMs,
		@DefaultValue("") String dockerRuntime,
		@DefaultValue("5000") @Min(500) long remoteConnectTimeoutMs,
		@DefaultValue("75000") @Min(1000) long remoteRequestTimeoutMs,
		@DefaultValue("15000") @Min(2000) long healthMonitorIntervalMs) {

	@ConstructorBinding
	public ExecutionProperties {
		mode = (mode == null || mode.isBlank()) ? "local" : mode.trim().toLowerCase();
		remoteUrl = remoteUrl == null ? "" : remoteUrl.trim();
		remoteAuthToken = remoteAuthToken == null ? "" : remoteAuthToken.trim();
		dockerHost = dockerHost == null ? "" : dockerHost.trim();
		dockerTlsVerify = dockerTlsVerify == null ? "" : dockerTlsVerify.trim();
		dockerCertPath = dockerCertPath == null ? "" : dockerCertPath.trim();
		dockerRuntime = dockerRuntime == null ? "" : dockerRuntime.trim();
	}

	public ExecutionProperties(
			boolean enabled,
			String dockerBinary,
			String tempBaseDir,
			int maxConcurrentExecutions,
			int maxQueuedExecutions,
			int maxPendingPerUser,
			int rateLimitWindowSeconds,
			int maxSubmissionsPerWindow,
			long defaultTimeoutMs,
			long compileTimeoutMs,
			long interactiveTimeoutMs,
			int maxSourceBytes,
			int maxStdinBytes,
			int maxOutputBytes,
			double cpus,
			int pidsLimit,
			long capabilityCacheMs,
			String javaImage,
			int javaMemoryMb,
			String pythonImage,
			int pythonMemoryMb,
			String cppImage,
			int cppMemoryMb,
			String javascriptImage,
			int javascriptMemoryMb) {
		this(
				enabled,
				dockerBinary,
				tempBaseDir,
				maxConcurrentExecutions,
				maxQueuedExecutions,
				maxPendingPerUser,
				rateLimitWindowSeconds,
				maxSubmissionsPerWindow,
				defaultTimeoutMs,
				compileTimeoutMs,
				interactiveTimeoutMs,
				maxSourceBytes,
				maxStdinBytes,
				maxOutputBytes,
				cpus,
				pidsLimit,
				capabilityCacheMs,
				javaImage,
				javaMemoryMb,
				pythonImage,
				pythonMemoryMb,
				cppImage,
				cppMemoryMb,
				javascriptImage,
				javascriptMemoryMb,
				"local",
				"",
				"",
				"",
				"",
				"",
				5000L,
				30000L,
				"",
				5000L,
				75000L,
				15000L);
	}

	public boolean isRemoteMode() {
		return "remote".equalsIgnoreCase(mode);
	}
}
