package com.syncengine.sandboxrunner.config;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "sandbox.runner")
public record SandboxRunnerProperties(
		String authToken,
		@NotBlank String dockerBinary,
		String dockerHost,
		String dockerTlsVerify,
		String dockerCertPath,
		@Min(500) long dockerConnectTimeoutMs,
		@Min(1000) long dockerOperationTimeoutMs,
		String dockerRuntime,
		@NotBlank String workBaseDir,
		@Min(1) int maxConcurrentExecutions,
		@Min(500) long defaultTimeoutMs,
		@Min(1000) long maxTimeoutMs,
		@Min(64) int maxMemoryMb,
		@Min(4096) int maxOutputBytes,
		@Min(1024) int maxSourceBytes,
		@Min(1024) int maxStdinBytes,
		@DecimalMin("0.1") double cpus,
		@Min(4) int pidsLimit,
		@Min(1000) long capabilityCacheMs,
		@Min(30) long workspaceTtlSeconds,
		@NotBlank String javaImage,
		@NotBlank String pythonImage,
		@NotBlank String cppImage,
		@NotBlank String javascriptImage) {
}
