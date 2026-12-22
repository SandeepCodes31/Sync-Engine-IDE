package com.syncengine.execution.health;

import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.dto.ExecutionCapabilitiesResponse;
import com.syncengine.execution.service.CodeExecutionService;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.stereotype.Component;

/**
 * Exposes Docker code-execution sandbox readiness through Spring Boot Actuator without triggering
 * per-check container launches (relies on {@link CodeExecutionService}'s cached capability probe)
 * and marks unavailability as non-fatal {@code DEGRADED} so core collaborative editing remains up.
 */
@Component("executionSandbox")
public class ExecutionSandboxHealthIndicator implements HealthIndicator {

	private final ExecutionProperties properties;
	private final CodeExecutionService executionService;

	public ExecutionSandboxHealthIndicator(
			ExecutionProperties properties,
			CodeExecutionService executionService) {
		this.properties = properties;
		this.executionService = executionService;
	}

	@Override
	public Health health() {
		if (!properties.enabled()) {
			return Health.up()
					.withDetail("enabled", false)
					.withDetail("available", false)
					.withDetail("statusMessage", "Execution engine disabled by configuration")
					.build();
		}

		ExecutionCapabilitiesResponse caps = executionService.getCapabilities(false);
		long readyLanguages = caps.languages().stream().filter(l -> l.available()).count();
		Health.Builder builder = caps.sandboxAvailable()
				? Health.up()
				: Health.status(new Status("DEGRADED"));
		return builder
				.withDetail("enabled", true)
				.withDetail("available", caps.sandboxAvailable())
				.withDetail("readyLanguages", readyLanguages)
				.withDetail("totalLanguages", caps.languages().size())
				.withDetail("statusMessage", caps.sandboxMessage())
				.build();
	}
}
