package com.syncengine.execution.health;

import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.dto.ExecutionCapabilitiesResponse;
import com.syncengine.execution.health.SandboxHealthMonitor.MonitorSnapshot;
import com.syncengine.execution.service.CodeExecutionService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.stereotype.Component;

/**
 * Exposes Docker code-execution sandbox readiness through Spring Boot Actuator without triggering
 * per-check container launches (relies on {@link CodeExecutionService} and
 * {@link SandboxHealthMonitor}) and marks unavailability as non-fatal {@code DEGRADED} so core
 * collaborative editing remains up.
 */
@Component("executionSandbox")
public class ExecutionSandboxHealthIndicator implements HealthIndicator {

	private final ExecutionProperties properties;
	private final CodeExecutionService executionService;
	private final ObjectProvider<SandboxHealthMonitor> healthMonitorProvider;

	public ExecutionSandboxHealthIndicator(
			ExecutionProperties properties,
			CodeExecutionService executionService) {
		this(properties, executionService, null);
	}

	@Autowired
	public ExecutionSandboxHealthIndicator(
			ExecutionProperties properties,
			CodeExecutionService executionService,
			ObjectProvider<SandboxHealthMonitor> healthMonitorProvider) {
		this.properties = properties;
		this.executionService = executionService;
		this.healthMonitorProvider = healthMonitorProvider;
	}

	@Override
	public Health health() {
		if (!properties.enabled()) {
			return Health.up()
					.withDetail("enabled", false)
					.withDetail("mode", properties.mode())
					.withDetail("available", false)
					.withDetail("state", "DISABLED")
					.withDetail("statusMessage", "Execution engine disabled by configuration")
					.build();
		}

		ExecutionCapabilitiesResponse caps = executionService.getCapabilities(false);
		long readyLanguages = caps.languages().stream().filter(l -> l.available()).count();
		SandboxHealthMonitor monitor = healthMonitorProvider != null
				? healthMonitorProvider.getIfAvailable()
				: null;
		MonitorSnapshot monitorSnap = monitor != null ? monitor.snapshot() : null;

		Health.Builder builder = caps.sandboxAvailable()
				? Health.up()
				: Health.status(new Status("DEGRADED"));
		builder
				.withDetail("enabled", true)
				.withDetail("mode", properties.mode())
				.withDetail("available", caps.sandboxAvailable())
				.withDetail("readyLanguages", readyLanguages)
				.withDetail("totalLanguages", caps.languages().size())
				.withDetail("statusMessage", caps.sandboxMessage());

		if (monitorSnap != null) {
			builder.withDetail("state", monitorSnap.state().name());
			builder.withDetail("failureCategory", monitorSnap.failureCategory().name());
			builder.withDetail("consecutiveFailures", monitorSnap.consecutiveFailures());
			if (monitorSnap.daemonVersion() != null && !monitorSnap.daemonVersion().isBlank()) {
				builder.withDetail("daemonVersion", monitorSnap.daemonVersion());
			}
			if (monitorSnap.lastRecoveredAt() != null) {
				builder.withDetail("lastRecoveredAt", monitorSnap.lastRecoveredAt().toString());
			}
		}
		return builder.build();
	}
}
