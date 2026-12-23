package com.syncengine.execution.health;

import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.model.ExecutionLanguage;
import com.syncengine.execution.sandbox.SandboxCommandExecutor;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.SandboxFailureCategory;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.SandboxHealthState;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.SandboxProbeResult;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Monitors Docker sandbox readiness (local daemon or remote execution service) with
 * bounded exponential-backoff recovery so transient outages do not spam health probes
 * or permanently disable execution once the daemon restarts.
 */
@Component
public class SandboxHealthMonitor {

	private static final Logger log = LoggerFactory.getLogger(SandboxHealthMonitor.class);
	private static final long INITIAL_BACKOFF_MS = 2_000L;
	private static final long MAX_BACKOFF_MS = 60_000L;

	private final ExecutionProperties properties;
	private final SandboxCommandExecutor sandboxExecutor;
	private final Clock clock;
	private final AtomicReference<CachedProbe> cachedProbe = new AtomicReference<>();
	private final AtomicReference<Instant> nextAllowedBackoffProbeAt = new AtomicReference<>(Instant.EPOCH);
	private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
	private final AtomicReference<SandboxHealthState> lastLoggedState = new AtomicReference<>();
	private final AtomicReference<Instant> lastRecoveredAt = new AtomicReference<>();

	public SandboxHealthMonitor(
			ExecutionProperties properties,
			SandboxCommandExecutor sandboxExecutor,
			Clock clock) {
		this.properties = properties;
		this.sandboxExecutor = sandboxExecutor;
		this.clock = clock;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void onApplicationReady() {
		if (!properties.enabled()) {
			log.info("Code execution sandbox is disabled (EXECUTION_ENABLED=false, mode={})", properties.mode());
			return;
		}
		Thread.ofVirtual().name("sandbox-startup-probe").start(() -> {
			try {
				probeCapabilities(true);
			} catch (Exception ex) {
				log.warn("Initial sandbox probe failed: {}", ex.getMessage());
			}
		});
	}

	@Scheduled(fixedDelayString = "${app.execution.health-monitor-interval-ms:15000}")
	public void scheduledHealthCheck() {
		if (!properties.enabled()) {
			return;
		}
		CachedProbe current = cachedProbe.get();
		Instant now = clock.instant();
		if (current == null || !current.result().daemonAvailable()) {
			if (!now.isBefore(nextAllowedBackoffProbeAt.get())) {
				probeCapabilities(true);
			}
			return;
		}
		if (Duration.between(current.probedAt(), now).toMillis() >= Math.max(properties.capabilityCacheMs(), 30_000L)) {
			probeCapabilities(true);
		}
	}

	public synchronized SandboxProbeResult probeCapabilities(boolean forceRefresh) {
		Instant now = clock.instant();
		CachedProbe current = cachedProbe.get();

		if (!properties.enabled()) {
			SandboxProbeResult disabled = new SandboxProbeResult(
					false,
					"Code execution is disabled in server configuration.",
					Set.of(),
					SandboxHealthState.DISABLED,
					SandboxFailureCategory.DISABLED,
					null);
			cachedProbe.set(new CachedProbe(disabled, now));
			recordTransition(disabled);
			return disabled;
		}

		if (!forceRefresh && current != null) {
			long cacheMs = properties.capabilityCacheMs();
			if (current.result().daemonAvailable()
					&& Duration.between(current.probedAt(), now).toMillis() < cacheMs) {
				return current.result();
			}
			if (!current.result().daemonAvailable() && now.isBefore(nextAllowedBackoffProbeAt.get())) {
				return current.result();
			}
		}

		Set<String> requiredImages = new HashSet<>();
		for (ExecutionLanguage lang : ExecutionLanguage.values()) {
			requiredImages.add(lang.resolveImage(properties));
		}

		SandboxProbeResult fresh = sandboxExecutor.probe(properties, requiredImages);
		if (fresh == null) {
			return new SandboxProbeResult(
					false,
					"Checking Docker daemon...",
					Set.of(),
					SandboxHealthState.CHECKING,
					SandboxFailureCategory.NONE,
					null);
		}
		cachedProbe.set(new CachedProbe(fresh, now));

		if (fresh.daemonAvailable()) {
			int prevFailures = consecutiveFailures.getAndSet(0);
			nextAllowedBackoffProbeAt.set(Instant.EPOCH);
			if (prevFailures > 0 || lastLoggedState.get() != SandboxHealthState.READY) {
				lastRecoveredAt.set(now);
			}
		} else {
			int failures = consecutiveFailures.incrementAndGet();
			long shift = Math.min(5, Math.max(0, failures - 1));
			long backoffMs = Math.min(MAX_BACKOFF_MS, INITIAL_BACKOFF_MS * (1L << shift));
			nextAllowedBackoffProbeAt.set(now.plusMillis(backoffMs));
		}

		recordTransition(fresh);
		return fresh;
	}

	public MonitorSnapshot snapshot() {
		CachedProbe current = cachedProbe.get();
		SandboxProbeResult result = current != null
				? current.result()
				: new SandboxProbeResult(
						false,
						properties.enabled()
								? "Checking Docker daemon..."
								: "Code execution is disabled in server configuration.",
						Set.of(),
						properties.enabled() ? SandboxHealthState.CHECKING : SandboxHealthState.DISABLED,
						properties.enabled() ? SandboxFailureCategory.NONE : SandboxFailureCategory.DISABLED,
						null);
		return new MonitorSnapshot(
				properties.enabled(),
				properties.mode(),
				result.state(),
				result.failureCategory(),
				result.daemonAvailable(),
				result.daemonVersion(),
				consecutiveFailures.get(),
				nextAllowedBackoffProbeAt.get(),
				lastRecoveredAt.get(),
				result.statusMessage(),
				result.availableImages().size());
	}

	private void recordTransition(SandboxProbeResult result) {
		SandboxHealthState previous = lastLoggedState.getAndSet(result.state());
		if (previous != result.state()) {
			if (result.daemonAvailable()) {
				log.info("Execution sandbox transitioned to {} (mode={}, images={})",
						result.state(), properties.mode(), result.availableImages().size());
			} else if (result.state() != SandboxHealthState.DISABLED) {
				log.warn("Execution sandbox transitioned to {} (mode={}, category={}, failures={}): {}",
						result.state(),
						properties.mode(),
						result.failureCategory(),
						consecutiveFailures.get(),
						result.statusMessage());
			}
		}
	}

	private record CachedProbe(SandboxProbeResult result, Instant probedAt) {
	}

	public record MonitorSnapshot(
			boolean enabled,
			String mode,
			SandboxHealthState state,
			SandboxFailureCategory failureCategory,
			boolean available,
			String daemonVersion,
			int consecutiveFailures,
			Instant nextProbeAt,
			Instant lastRecoveredAt,
			String statusMessage,
			int verifiedImagesCount) {
	}
}
