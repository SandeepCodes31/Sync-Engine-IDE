package com.syncengine.execution.health;

import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.config.OnlineCompilerProperties;
import com.syncengine.execution.dto.ExecutionCapabilitiesResponse;
import com.syncengine.execution.service.CodeExecutionService;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.stereotype.Component;

/**
 * Exposes OnlineCompiler.io execution provider readiness through Spring Boot Actuator
 * without consuming run quota and marks provider unavailability as non-fatal {@code DEGRADED}
 * so core collaborative editing remains UP.
 */
@Component("executionSandbox")
public class ExecutionSandboxHealthIndicator implements HealthIndicator {

	private final ExecutionProperties executionProperties;
	private final OnlineCompilerProperties compilerProperties;
	private final CodeExecutionService executionService;

	public ExecutionSandboxHealthIndicator(
			ExecutionProperties executionProperties,
			OnlineCompilerProperties compilerProperties,
			CodeExecutionService executionService) {
		this.executionProperties = executionProperties;
		this.compilerProperties = compilerProperties;
		this.executionService = executionService;
	}

	@Override
	public Health health() {
		if (!executionProperties.enabled() || !compilerProperties.enabled()) {
			return Health.up()
					.withDetail("enabled", false)
					.withDetail("provider", "onlinecompiler")
					.withDetail("available", false)
					.withDetail("state", "DISABLED")
					.withDetail("statusMessage", "Code execution is disabled by configuration")
					.build();
		}

		ExecutionCapabilitiesResponse caps = executionService.getCapabilities(false);
		long readyLanguages = caps.languages().stream().filter(l -> l.available()).count();

		Health.Builder builder = caps.sandboxAvailable()
				? Health.up()
				: Health.status(new Status("DEGRADED"));
		return builder
				.withDetail("enabled", true)
				.withDetail("provider", caps.provider())
				.withDetail("available", caps.sandboxAvailable())
				.withDetail("state", caps.sandboxStatus())
				.withDetail("readyLanguages", readyLanguages)
				.withDetail("totalLanguages", caps.languages().size())
				.withDetail("statusMessage", caps.sandboxMessage())
				.build();
	}
}
