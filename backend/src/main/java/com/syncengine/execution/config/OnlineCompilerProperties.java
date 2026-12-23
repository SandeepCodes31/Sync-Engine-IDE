package com.syncengine.execution.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Validated external HTTP provider configuration for OnlineCompiler.io.
 */
@Validated
@ConfigurationProperties(prefix = "app.execution.online-compiler")
public record OnlineCompilerProperties(
		@DefaultValue("true") boolean enabled,
		@DefaultValue("https://api.onlinecompiler.io") @NotBlank String baseUrl,
		@DefaultValue("") String apiKey,
		@DefaultValue("5000") @Min(500) long connectTimeoutMs,
		@DefaultValue("35000") @Min(1000) long responseTimeoutMs,
		@DefaultValue("10") @Min(1) @Max(30) int timeLimitSeconds,
		@DefaultValue("512") @Min(16) @Max(512) int memoryLimitMb,
		@DefaultValue("131072") @Min(1024) int maxRequestSizeBytes,
		@DefaultValue("50") @Min(1) int rateLimitPerMinute) {

	@ConstructorBinding
	public OnlineCompilerProperties {
		baseUrl = normalizeBaseUrl(baseUrl);
		apiKey = apiKey == null ? "" : apiKey.trim();
	}

	public boolean isConfigured() {
		return enabled && !apiKey.isBlank() && !baseUrl.isBlank();
	}

	private static String normalizeBaseUrl(String raw) {
		if (raw == null || raw.isBlank()) {
			return "https://api.onlinecompiler.io";
		}
		String trimmed = raw.trim();
		while (trimmed.endsWith("/")) {
			trimmed = trimmed.substring(0, trimmed.length() - 1);
		}
		return trimmed;
	}
}
