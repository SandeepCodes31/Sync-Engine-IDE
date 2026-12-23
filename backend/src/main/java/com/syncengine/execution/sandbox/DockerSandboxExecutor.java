package com.syncengine.execution.sandbox;

import com.syncengine.execution.config.ExecutionProperties;
import jakarta.annotation.PreDestroy;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Executes untrusted code inside hardened, non-root, network-disabled ephemeral Docker containers.
 */
@Component
@ConditionalOnProperty(prefix = "app.execution", name = "mode", havingValue = "local", matchIfMissing = true)
public class DockerSandboxExecutor implements SandboxCommandExecutor {

	private static final Logger log = LoggerFactory.getLogger(DockerSandboxExecutor.class);
	private static final long PROBE_TIMEOUT_MS = 25000L;
	private static final long SMOKE_PROBE_TIMEOUT_MS = 30000L;
	private static final int DOCKER_DAEMON_STARTUP_ERROR_CODE = 125;
	private static final Set<String> SAFE_DOCKER_CLI_ENV_KEYS = Set.of(
			"PATH", "Path", "DOCKER_HOST", "DOCKER_CERT_PATH", "DOCKER_TLS_VERIFY",
			"DOCKER_CONFIG", "DOCKER_CONTEXT", "HOME", "USERPROFILE",
			"SYSTEMROOT", "SystemRoot", "COMSPEC", "ComSpec", "TEMP", "TMP", "WINDIR");

	private final ExecutionProperties properties;
	private final boolean devDiagnosticsEnabled;
	private final ConcurrentHashMap<String, ActiveContainerHandle> activeContainers = new ConcurrentHashMap<>();
	private final Set<String> preCancelledExecutionIds = ConcurrentHashMap.newKeySet();

	public DockerSandboxExecutor(ExecutionProperties properties) {
		this(properties, false, null);
	}

	@Autowired
	public DockerSandboxExecutor(
			ExecutionProperties properties,
			@Value("${app.execution.dev-diagnostics:false}") boolean devDiagnosticsEnabled,
			Environment environment) {
		this.properties = properties;
		boolean prodActive = environment != null
				&& Arrays.asList(environment.getActiveProfiles()).contains("prod");
		this.devDiagnosticsEnabled = devDiagnosticsEnabled && !prodActive;
	}

	@Override
	public SandboxProbeResult probe(ExecutionProperties props, Set<String> requiredImages) {
		if (!props.enabled()) {
			return new SandboxProbeResult(
					false,
					"Code execution is disabled in server configuration.",
					Set.of(),
					SandboxHealthState.DISABLED,
					SandboxFailureCategory.DISABLED,
					null);
		}

		String endpointError = validateDockerEndpointSecurity(props);
		if (endpointError != null) {
			return new SandboxProbeResult(
					false,
					endpointError,
					Set.of(),
					SandboxHealthState.DOCKER_UNAVAILABLE,
					SandboxFailureCategory.DOCKER_DAEMON_TLS_OR_AUTH,
					null);
		}

		long connectTimeoutMs = Math.max(500L, props.dockerConnectTimeoutMs());
		String daemonVersion = null;
		try {
			ProcessBuilder versionPb = new ProcessBuilder(
					props.dockerBinary(), "version", "--format", "{{.Server.Version}}|{{.Client.Version}}");
			configureDockerProcessEnv(versionPb, props);
			versionPb.redirectErrorStream(true);
			Process versionProcess = versionPb.start();
			String versionOutput;
			try (InputStream is = versionProcess.getInputStream()) {
				versionOutput = new String(is.readAllBytes(), StandardCharsets.UTF_8).trim();
			}
			boolean finished = versionProcess.waitFor(connectTimeoutMs, TimeUnit.MILLISECONDS);
			if (!finished) {
				versionProcess.destroyForcibly();
				return new SandboxProbeResult(
						false,
						"Docker daemon connection timed out. Ensure Docker daemon is running and reachable.",
						Set.of(),
						SandboxHealthState.DOCKER_UNAVAILABLE,
						SandboxFailureCategory.DOCKER_DAEMON_CONNECTION,
						null);
			}
			if (versionProcess.exitValue() != 0) {
				String lower = versionOutput.toLowerCase(Locale.ROOT);
				if (lower.contains("tls") || lower.contains("certificate") || lower.contains("x509")
						|| lower.contains("unauthorized") || lower.contains("permission denied")) {
					return new SandboxProbeResult(
							false,
							"Docker daemon authentication or TLS handshake failed. Verify socket permissions or TLS certificates.",
							Set.of(),
							SandboxHealthState.DOCKER_UNAVAILABLE,
							SandboxFailureCategory.DOCKER_DAEMON_TLS_OR_AUTH,
							null);
				}
				return new SandboxProbeResult(
						false,
						"Docker daemon unavailable. Ensure container daemon is running and accessible.",
						Set.of(),
						SandboxHealthState.DOCKER_UNAVAILABLE,
						SandboxFailureCategory.DOCKER_DAEMON_CONNECTION,
						null);
			}
			String[] verParts = versionOutput.split("\\|", 2);
			if (verParts.length > 0 && !verParts[0].isBlank()) {
				daemonVersion = verParts[0].trim();
			}
		} catch (IOException ex) {
			return new SandboxProbeResult(
					false,
					"Container runtime binary was not found on this host. Docker is required for safe sandboxed execution.",
					Set.of(),
					SandboxHealthState.DOCKER_UNAVAILABLE,
					SandboxFailureCategory.DOCKER_DAEMON_CONNECTION,
					null);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return new SandboxProbeResult(
					false,
					"Sandbox readiness check was interrupted.",
					Set.of(),
					SandboxHealthState.DOCKER_UNAVAILABLE,
					SandboxFailureCategory.INTERRUPTED,
					null);
		}

		Set<String> listedTags = listLocalImageTags(props.dockerBinary(), props);
		Set<String> available = new HashSet<>();
		for (String image : requiredImages) {
			if (listedTags.contains(image) || isImagePresent(props.dockerBinary(), image, props)) {
				available.add(image);
			}
		}

		if (available.isEmpty()) {
			return new SandboxProbeResult(
					false,
					"Docker daemon is reachable, but required execution runtime images are not installed yet.",
					Set.of(),
					SandboxHealthState.DEGRADED,
					SandboxFailureCategory.DOCKER_IMAGE_UNAVAILABLE,
					daemonVersion);
		}

		SmokeCheckOutcome smoke = runSecuritySmokeProbe(props, available);
		if (!smoke.passed()) {
			return new SandboxProbeResult(
					false,
					smoke.message(),
					Set.of(),
					SandboxHealthState.DOCKER_UNAVAILABLE,
					SandboxFailureCategory.CONTAINER_STARTUP,
					daemonVersion);
		}

		if (available.size() < requiredImages.size()) {
			return new SandboxProbeResult(
					true,
					"Sandbox ready (" + available.size()
							+ " of " + requiredImages.size() + " language runtime images verified).",
					available,
					SandboxHealthState.READY,
					SandboxFailureCategory.NONE,
					daemonVersion);
		}
		return new SandboxProbeResult(
				true,
				"Sandbox ready",
				available,
				SandboxHealthState.READY,
				SandboxFailureCategory.NONE,
				daemonVersion);
	}

	@Override
	public ContainerExecutionResult executeCommand(ContainerExecutionSpec spec) {
		long startedNanos = System.nanoTime();
		AtomicBoolean cancelled = new AtomicBoolean(false);
		AtomicBoolean timedOut = new AtomicBoolean(false);
		AtomicBoolean outputLimitExceeded = new AtomicBoolean(false);
		AtomicInteger combinedOutputBytes = new AtomicInteger(0);

		if (preCancelledExecutionIds.remove(spec.executionId())) {
			return new ContainerExecutionResult(
					-1, "", "", 0L, false, true, false, false, null);
		}

		List<String> command = buildHardenedDockerCommand(spec);
		Process process;
		try {
			ProcessBuilder pb = new ProcessBuilder(command);
			scrubHostSecrets(pb);
			process = pb.start();
		} catch (IOException ex) {
			if (devDiagnosticsEnabled) {
				log.warn(
						"[EXEC-DIAG] CREATE_FAILED executionId={} containerName={} image={} networkMode=none memoryLimit={}m cpuLimit={} pidsLimit={} error=launch_io_error",
						spec.executionId(),
						spec.containerName(),
						spec.image(),
						spec.memoryMb(),
						spec.cpus(),
						spec.pidsLimit());
			}
			return new ContainerExecutionResult(
					-1,
					"",
					"",
					elapsedMs(startedNanos),
					false,
					false,
					false,
					true,
					"Failed to launch container sandbox.");
		}

		AtomicBoolean executionFinished = new AtomicBoolean(false);
		AtomicReference<String> resolvedContainerId = new AtomicReference<>("ephemeral-exited-before-inspect");
		Thread devInspectorThread = null;
		if (devDiagnosticsEnabled) {
			log.info(
					"[EXEC-DIAG] CREATE executionId={} containerName={} image={} networkMode=none memoryLimit={}m memorySwapLimit={}m cpuLimit={} pidsLimit={} workMount={} interactive={} creationStatus=LAUNCHED",
					spec.executionId(),
					spec.containerName(),
					spec.image(),
					spec.memoryMb(),
					spec.memoryMb(),
					spec.cpus(),
					spec.pidsLimit(),
					spec.writableWorkDir() ? "/work:rw" : "/work:ro",
					spec.interactive());
			devInspectorThread = Thread.ofVirtual().start(() ->
					probeRunningContainerForDiagnostics(spec, executionFinished, resolvedContainerId));
		}

		ActiveContainerHandle handle = new ActiveContainerHandle(
				spec.containerName(),
				process,
				cancelled,
				process.getOutputStream(),
				new Object(),
				new AtomicInteger(0),
				new AtomicBoolean(false),
				spec.interactive());
		activeContainers.put(spec.executionId(), handle);
		if (preCancelledExecutionIds.remove(spec.executionId())) {
			cancelled.set(true);
			handle.closeStdinQuietly();
			forceKillContainer(spec.containerName());
			process.destroyForcibly();
		}

		ByteArrayOutputStream stdoutBuffer = new ByteArrayOutputStream();
		ByteArrayOutputStream stderrBuffer = new ByteArrayOutputStream();
		StreamListener listener = spec.streamListener() != null ? spec.streamListener() : StreamListener.NOOP;

		Thread stdoutReader = Thread.ofVirtual().unstarted(() ->
				readStreamBounded(
						process.getInputStream(),
						stdoutBuffer,
						combinedOutputBytes,
						spec.maxOutputBytes(),
						outputLimitExceeded,
						handle,
						spec,
						listener::onStdout));
		Thread stderrReader = Thread.ofVirtual().unstarted(() ->
				readStreamBounded(
						process.getErrorStream(),
						stderrBuffer,
						combinedOutputBytes,
						spec.maxOutputBytes(),
						outputLimitExceeded,
						handle,
						spec,
						listener::onStderr));
		stdoutReader.start();
		stderrReader.start();

		if (spec.interactive()) {
			if (spec.stdinBytes() != null && spec.stdinBytes().length > 0) {
				try {
					synchronized (handle.stdinLock()) {
						if (!handle.stdinClosed().get()) {
							handle.stdinStream().write(spec.stdinBytes());
							handle.stdinStream().flush();
							handle.stdinBytesWritten().addAndGet(spec.stdinBytes().length);
						}
					}
				} catch (IOException ignored) {
					handle.closeStdinQuietly();
				}
			}
		} else {
			// Batch mode: stream bounded stdin and close EOF cleanly so Scanner / input() / cin terminate properly
			try {
				synchronized (handle.stdinLock()) {
					if (spec.stdinBytes() != null && spec.stdinBytes().length > 0) {
						handle.stdinStream().write(spec.stdinBytes());
						handle.stdinStream().flush();
						handle.stdinBytesWritten().addAndGet(spec.stdinBytes().length);
					}
				}
			} catch (IOException ignored) {
				// Process may exit early before consuming stdin
			} finally {
				handle.closeStdinQuietly();
			}
		}

		int exitCode = -1;
		try {
			boolean exited = process.waitFor(spec.timeoutMs(), TimeUnit.MILLISECONDS);
			if (!exited) {
				timedOut.set(true);
				handle.closeStdinQuietly();
				forceKillContainer(spec.containerName());
				process.destroyForcibly();
				process.waitFor(1000L, TimeUnit.MILLISECONDS);
			}
			if (!timedOut.get() && !cancelled.get()) {
				exitCode = process.exitValue();
			}
			stdoutReader.join(1000L);
			stderrReader.join(1000L);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			cancelled.set(true);
			handle.closeStdinQuietly();
			forceKillContainer(spec.containerName());
			process.destroyForcibly();
		} finally {
			executionFinished.set(true);
			handle.closeStdinQuietly();
			activeContainers.remove(spec.executionId(), handle);
			if (timedOut.get() || cancelled.get() || outputLimitExceeded.get()) {
				forceKillContainer(spec.containerName());
			}
			if (devDiagnosticsEnabled) {
				if (devInspectorThread != null) {
					try {
						devInspectorThread.join(150L);
					} catch (InterruptedException ex) {
						Thread.currentThread().interrupt();
					}
				}
				logDevRemovalStatus(
						spec,
						resolvedContainerId.get(),
						timedOut.get(),
						cancelled.get(),
						outputLimitExceeded.get(),
						exitCode);
			}
		}

		String stdout = sanitizeOutput(stdoutBuffer.toString(StandardCharsets.UTF_8), spec);
		String stderr = sanitizeOutput(stderrBuffer.toString(StandardCharsets.UTF_8), spec);
		if (outputLimitExceeded.get()) {
			stderr = (stderr.isEmpty() ? "" : stderr + "\n")
					+ "[Execution terminated: combined output exceeded limit]";
		}

		boolean startupFailed = !timedOut.get()
				&& !cancelled.get()
				&& !outputLimitExceeded.get()
				&& exitCode == DOCKER_DAEMON_STARTUP_ERROR_CODE;
		String startupMsg = startupFailed
				? "Sandbox container failed to start or language image is unavailable."
				: null;

		return new ContainerExecutionResult(
				exitCode,
				stdout,
				stderr,
				elapsedMs(startedNanos),
				timedOut.get(),
				cancelled.get(),
				outputLimitExceeded.get(),
				startupFailed,
				startupMsg);
	}

	@Override
	public boolean writeStdin(String executionId, byte[] data, boolean closeEof, int maxTotalStdinBytes) {
		ActiveContainerHandle handle = activeContainers.get(executionId);
		if (handle == null || !handle.interactive() || handle.stdinClosed().get() || !handle.process().isAlive()) {
			return false;
		}
		int incomingLength = data != null ? data.length : 0;
		synchronized (handle.stdinLock()) {
			if (handle.stdinClosed().get() || !handle.process().isAlive()) {
				return false;
			}
			if (handle.stdinBytesWritten().get() + incomingLength > maxTotalStdinBytes) {
				throw new IllegalArgumentException(
						"Cumulative standard input exceeds maximum allowed size of " + maxTotalStdinBytes + " bytes");
			}
			try {
				if (incomingLength > 0) {
					handle.stdinStream().write(data);
					handle.stdinStream().flush();
					handle.stdinBytesWritten().addAndGet(incomingLength);
				}
				if (closeEof) {
					handle.closeStdinQuietly();
				}
				return true;
			} catch (IOException ex) {
				handle.closeStdinQuietly();
				return false;
			}
		}
	}

	@Override
	public boolean cancelExecution(String executionId) {
		ActiveContainerHandle handle = activeContainers.get(executionId);
		if (handle == null) {
			preCancelledExecutionIds.add(executionId);
			return false;
		}
		handle.cancelled().set(true);
		handle.closeStdinQuietly();
		forceKillContainer(handle.containerName());
		handle.process().destroyForcibly();
		return true;
	}

	@PreDestroy
	public void shutdownActiveContainers() {
		for (ActiveContainerHandle handle : activeContainers.values()) {
			handle.cancelled().set(true);
			handle.closeStdinQuietly();
			forceKillContainer(handle.containerName());
			handle.process().destroyForcibly();
		}
		activeContainers.clear();
	}

	public List<String> buildHardenedDockerCommand(ContainerExecutionSpec spec) {
		if (spec.containerName() == null || !spec.containerName().matches("^[a-zA-Z0-9_-]{3,80}$")) {
			throw new IllegalArgumentException("Invalid sandbox container name");
		}
		if (spec.image() == null || !spec.image().matches("^[a-zA-Z0-9][a-zA-Z0-9_./:-]{0,127}$")) {
			throw new IllegalArgumentException("Invalid sandbox image reference");
		}
		String hostWorkDir = spec.workDir().toAbsolutePath().normalize().toString();
		String mountSpec = hostWorkDir + ":/work:" + (spec.writableWorkDir() ? "rw" : "ro");
		List<String> cmd = new ArrayList<>(List.of(
				properties.dockerBinary(),
				"run",
				"--rm",
				"--name", spec.containerName(),
				"--init",
				"--network", "none",
				"--ipc", "none",
				"--user", "65534:65534",
				"--cap-drop=ALL",
				"--security-opt=no-new-privileges:true",
				"--read-only",
				"--tmpfs", "/tmp:rw,noexec,nosuid,size=32m",
				"--pids-limit=" + spec.pidsLimit(),
				"--ulimit", "nofile=64:64",
				"--cpus=" + spec.cpus(),
				"--memory=" + spec.memoryMb() + "m",
				"--memory-swap=" + spec.memoryMb() + "m",
				"--workdir", "/work",
				"-e", "HOME=/tmp",
				"-e", "LANG=C.UTF-8",
				"-v", mountSpec,
				"-i"));
		if (properties.dockerRuntime() != null && properties.dockerRuntime().matches("^[a-zA-Z0-9_-]{1,32}$")) {
			cmd.add("--runtime=" + properties.dockerRuntime());
		}
		cmd.add(spec.image());
		cmd.addAll(spec.command());
		return cmd;
	}

	public static String validateDockerEndpointSecurity(ExecutionProperties props) {
		String configuredHost = firstNonBlank(props.dockerHost(), System.getenv("DOCKER_HOST"));
		if (configuredHost == null) {
			return null;
		}
		String lower = configuredHost.trim().toLowerCase(Locale.ROOT);
		if (lower.startsWith("tcp://") || lower.startsWith("http://")) {
			String tlsVerify = firstNonBlank(props.dockerTlsVerify(), System.getenv("DOCKER_TLS_VERIFY"));
			boolean tlsEnabled = "1".equals(tlsVerify) || "true".equalsIgnoreCase(tlsVerify);
			String certPath = firstNonBlank(props.dockerCertPath(), System.getenv("DOCKER_CERT_PATH"));
			if (!tlsEnabled || certPath == null || !Files.isDirectory(Path.of(certPath))) {
				return "Refusing unauthenticated Docker TCP endpoint; configure DOCKER_TLS_VERIFY=1 and valid DOCKER_CERT_PATH.";
			}
		}
		return null;
	}

	private static String firstNonBlank(String a, String b) {
		if (a != null && !a.isBlank()) {
			return a.trim();
		}
		if (b != null && !b.isBlank()) {
			return b.trim();
		}
		return null;
	}

	private void scrubHostSecrets(ProcessBuilder pb) {
		configureDockerProcessEnv(pb, this.properties);
	}

	private static void configureDockerProcessEnv(ProcessBuilder pb, ExecutionProperties props) {
		pb.environment().keySet().retainAll(SAFE_DOCKER_CLI_ENV_KEYS);
		if (props != null) {
			if (props.dockerHost() != null && !props.dockerHost().isBlank()) {
				pb.environment().put("DOCKER_HOST", props.dockerHost());
			}
			if (props.dockerTlsVerify() != null && !props.dockerTlsVerify().isBlank()) {
				pb.environment().put("DOCKER_TLS_VERIFY", props.dockerTlsVerify());
			}
			if (props.dockerCertPath() != null && !props.dockerCertPath().isBlank()) {
				pb.environment().put("DOCKER_CERT_PATH", props.dockerCertPath());
			}
		}
	}

	private SmokeCheckOutcome runSecuritySmokeProbe(
			ExecutionProperties props,
			Set<String> availableImages) {
		String smokeImage = selectSmokeImage(props, availableImages);
		if (smokeImage == null) {
			return new SmokeCheckOutcome(false, "No language image available for sandbox smoke test.");
		}

		String containerName = "sync-exec-probe-" + java.util.UUID.randomUUID().toString().substring(0, 12);
		List<String> cmd = List.of(
				props.dockerBinary(),
				"run",
				"--rm",
				"--name", containerName,
				"--init",
				"--network", "none",
				"--ipc", "none",
				"--user", "65534:65534",
				"--cap-drop=ALL",
				"--security-opt=no-new-privileges:true",
				"--read-only",
				"--tmpfs", "/tmp:rw,noexec,nosuid,size=32m",
				"--pids-limit=" + props.pidsLimit(),
				"--ulimit", "nofile=64:64",
				"--cpus=" + props.cpus(),
				"--memory=64m",
				"--memory-swap=64m",
				"-e", "HOME=/tmp",
				smokeImage,
				"sh", "-c",
				"echo UID=$(id -u); "
						+ "if touch /__sync_ro_probe 2>/dev/null; then echo RO=FAIL; else echo RO=OK; fi; "
						+ "grep -E '^(NoNewPrivs|CapEff):' /proc/self/status; "
						+ "echo ROUTES=$(wc -l < /proc/net/route); "
						+ "echo SMOKE=OK");
		try {
			ProcessBuilder pb = new ProcessBuilder(cmd);
			configureDockerProcessEnv(pb, props);
			pb.redirectErrorStream(true);
			Process process = pb.start();
			String output;
			try (InputStream is = process.getInputStream()) {
				output = new String(is.readAllBytes(), StandardCharsets.UTF_8);
			}
			long smokeTimeoutMs = Math.max(SMOKE_PROBE_TIMEOUT_MS, props.dockerOperationTimeoutMs());
			boolean finished = process.waitFor(smokeTimeoutMs, TimeUnit.MILLISECONDS);
			if (!finished) {
				forceKillContainer(containerName);
				process.destroyForcibly();
				log.warn("Sandbox smoke test timed out after {}ms (partial output: {})", SMOKE_PROBE_TIMEOUT_MS, output);
				return new SmokeCheckOutcome(
						false,
						"Sandbox security smoke test timed out; container execution readiness unverified.");
			}
			if (process.exitValue() != 0) {
				return new SmokeCheckOutcome(
						false,
						"Sandbox smoke container exited unexpectedly (code " + process.exitValue() + ").");
			}
			boolean nonRoot = output.contains("UID=65534");
			boolean readOnlyRoot = output.contains("RO=OK");
			boolean noNewPrivs = output.matches("(?s).*NoNewPrivs:\\s+1.*");
			boolean capDropAll = output.matches("(?s).*CapEff:\\s+0{16}.*");
			boolean networkIsolated = output.contains("ROUTES=1");
			boolean markerOk = output.contains("SMOKE=OK");

			if (!nonRoot || !readOnlyRoot || !noNewPrivs || !capDropAll || !networkIsolated || !markerOk) {
				log.warn("Sandbox smoke test failed security assertions (nonRoot={}, ro={}, noNewPrivs={}, capDrop={}, net={})",
						nonRoot, readOnlyRoot, noNewPrivs, capDropAll, networkIsolated);
				return new SmokeCheckOutcome(
						false,
						"Sandbox container failed security restriction verification (non-root/read-only/caps/network).");
			}
			return new SmokeCheckOutcome(true, "Verified");
		} catch (IOException ex) {
			return new SmokeCheckOutcome(false, "Unable to start sandbox smoke test container.");
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return new SmokeCheckOutcome(false, "Sandbox security smoke test was interrupted.");
		}
	}

	private static String selectSmokeImage(ExecutionProperties props, Set<String> availableImages) {
		List<String> preferred = List.of(
				props.pythonImage(),
				props.javascriptImage(),
				props.javaImage(),
				props.cppImage());
		for (String candidate : preferred) {
			if (availableImages.contains(candidate)) {
				return candidate;
			}
		}
		return availableImages.stream().findFirst().orElse(null);
	}

	private Set<String> listLocalImageTags(String dockerBinary, ExecutionProperties props) {
		Set<String> tags = new HashSet<>();
		long opTimeoutMs = props != null ? Math.max(2000L, props.dockerOperationTimeoutMs()) : PROBE_TIMEOUT_MS;
		try {
			ProcessBuilder pb = new ProcessBuilder(
					dockerBinary, "images", "--format", "{{.Repository}}:{{.Tag}}");
			configureDockerProcessEnv(pb, props);
			pb.redirectErrorStream(true);
			Process process = pb.start();
			boolean finished = process.waitFor(opTimeoutMs, TimeUnit.MILLISECONDS);
			if (!finished) {
				process.destroyForcibly();
				return tags;
			}
			if (process.exitValue() == 0) {
				try (InputStream is = process.getInputStream()) {
					String out = new String(is.readAllBytes(), StandardCharsets.UTF_8);
					for (String line : out.split("\\R")) {
						String trimmed = line.trim();
						if (!trimmed.isEmpty() && !trimmed.contains("<none>")) {
							tags.add(trimmed);
						}
					}
				}
			}
		} catch (IOException ignored) {
			// Fall back to individual image inspect if listing fails
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
		return tags;
	}

	private boolean isImagePresent(String dockerBinary, String image, ExecutionProperties props) {
		long opTimeoutMs = props != null ? Math.max(2000L, props.dockerOperationTimeoutMs()) : PROBE_TIMEOUT_MS;
		try {
			ProcessBuilder pb = new ProcessBuilder(
					dockerBinary, "image", "inspect", "--format", "{{.Id}}", image);
			configureDockerProcessEnv(pb, props);
			pb.redirectErrorStream(true);
			Process process = pb.start();
			boolean finished = process.waitFor(opTimeoutMs, TimeUnit.MILLISECONDS);
			if (!finished) {
				process.destroyForcibly();
				return false;
			}
			return process.exitValue() == 0;
		} catch (IOException ex) {
			return false;
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	private void forceKillContainer(String containerName) {
		if (containerName == null || !containerName.matches("^[a-zA-Z0-9_-]{3,80}$")) {
			return;
		}
		try {
			ProcessBuilder pb = new ProcessBuilder(properties.dockerBinary(), "rm", "-f", containerName);
			scrubHostSecrets(pb);
			pb.redirectErrorStream(true);
			Process p = pb.start();
			p.waitFor(2000L, TimeUnit.MILLISECONDS);
		} catch (IOException ignored) {
			// Best-effort cleanup when container already exited
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	private void probeRunningContainerForDiagnostics(
			ContainerExecutionSpec spec,
			AtomicBoolean executionFinished,
			AtomicReference<String> resolvedContainerId) {
		for (int attempt = 0; attempt < 6 && !executionFinished.get(); attempt++) {
			try {
				ProcessBuilder pb = new ProcessBuilder(
						properties.dockerBinary(),
						"inspect",
						"--format",
						"{{.Id}}|{{.HostConfig.NetworkMode}}|{{.HostConfig.Memory}}|{{.HostConfig.NanoCpus}}|{{.HostConfig.PidsLimit}}|{{.State.Status}}|{{.HostConfig.ReadonlyRootfs}}",
						spec.containerName());
				scrubHostSecrets(pb);
				pb.redirectErrorStream(true);
				Process p = pb.start();
				boolean done = p.waitFor(800L, TimeUnit.MILLISECONDS);
				if (!done) {
					p.destroyForcibly();
					return;
				}
				if (p.exitValue() == 0) {
					String line;
					try (InputStream in = p.getInputStream()) {
						line = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
					}
					String[] parts = line.split("\\|");
					if (parts.length >= 7 && !parts[0].isBlank()) {
						resolvedContainerId.set(parts[0]);
						log.info(
								"[EXEC-DIAG] INSPECT executionId={} containerName={} containerId={} image={} state={} networkMode={} memoryBytes={} nanoCpus={} pidsLimit={} readonlyRootfs={}",
								spec.executionId(),
								spec.containerName(),
								parts[0],
								spec.image(),
								parts[5],
								parts[1],
								parts[2],
								parts[3],
								parts[4],
								parts[6]);
						return;
					}
				}
				Thread.sleep(35L);
			} catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				return;
			} catch (IOException ex) {
				return;
			}
		}
	}

	private void logDevRemovalStatus(
			ContainerExecutionSpec spec,
			String containerId,
			boolean timedOut,
			boolean cancelled,
			boolean outputLimitExceeded,
			int exitCode) {
		String outcome = cancelled ? "CANCELLED"
				: (timedOut ? "TIMED_OUT"
						: (outputLimitExceeded ? "OUTPUT_LIMIT_EXCEEDED" : "EXITED(" + exitCode + ")"));
		try {
			ProcessBuilder pb = new ProcessBuilder(
					properties.dockerBinary(),
					"ps",
					"-a",
					"--no-trunc",
					"--filter",
					"name=^/" + spec.containerName() + "$",
					"--format",
					"{{.ID}}|{{.Status}}");
			scrubHostSecrets(pb);
			pb.redirectErrorStream(true);
			Process p = pb.start();
			boolean done = p.waitFor(1500L, TimeUnit.MILLISECONDS);
			if (!done) {
				p.destroyForcibly();
				log.warn(
						"[EXEC-DIAG] REMOVE executionId={} containerName={} containerId={} removalStatus=CHECK_TIMED_OUT outcome={}",
						spec.executionId(),
						spec.containerName(),
						containerId,
						outcome);
				return;
			}
			String output;
			try (InputStream in = p.getInputStream()) {
				output = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
			}
			if (output.isEmpty()) {
				log.info(
						"[EXEC-DIAG] REMOVE executionId={} containerName={} containerId={} removalStatus=REMOVED outcome={}",
						spec.executionId(),
						spec.containerName(),
						containerId,
						outcome);
			} else {
				log.warn(
						"[EXEC-DIAG] REMOVE executionId={} containerName={} containerId={} removalStatus=STILL_PRESENT({}) outcome={}",
						spec.executionId(),
						spec.containerName(),
						containerId,
						output,
						outcome);
			}
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		} catch (IOException ex) {
			log.warn(
					"[EXEC-DIAG] REMOVE executionId={} containerName={} containerId={} removalStatus=CHECK_FAILED outcome={}",
					spec.executionId(),
					spec.containerName(),
					containerId,
					outcome);
		}
	}

	private void readStreamBounded(
			InputStream in,
			ByteArrayOutputStream target,
			AtomicInteger combinedBytes,
			int maxBytes,
			AtomicBoolean limitExceeded,
			ActiveContainerHandle handle,
			ContainerExecutionSpec spec,
			Consumer<String> chunkConsumer) {
		byte[] chunk = new byte[4096];
		CharsetDecoder decoder = StandardCharsets.UTF_8
				.newDecoder()
				.onMalformedInput(CodingErrorAction.REPLACE)
				.onUnmappableCharacter(CodingErrorAction.REPLACE);
		byte[] pendingUtf8 = new byte[4];
		int pendingLen = 0;

		try {
			int read;
			while ((read = in.read(chunk)) != -1) {
				int previousTotal = combinedBytes.get();
				int remaining = maxBytes - previousTotal;
				if (remaining <= 0) {
					limitExceeded.set(true);
					handle.closeStdinQuietly();
					forceKillContainer(handle.containerName());
					handle.process().destroyForcibly();
					break;
				}
				int toWrite = Math.min(read, remaining);
				if (toWrite > 0) {
					target.write(chunk, 0, toWrite);
					combinedBytes.addAndGet(toWrite);

					if (chunkConsumer != null) {
						byte[] combined = new byte[pendingLen + toWrite];
						if (pendingLen > 0) {
							System.arraycopy(pendingUtf8, 0, combined, 0, pendingLen);
						}
						System.arraycopy(chunk, 0, combined, pendingLen, toWrite);
						ByteBuffer byteBuffer = ByteBuffer.wrap(combined);
						CharBuffer charBuffer = CharBuffer.allocate(combined.length);
						decoder.decode(byteBuffer, charBuffer, false);
						pendingLen = byteBuffer.remaining();
						if (pendingLen > 0 && pendingLen <= pendingUtf8.length) {
							byteBuffer.get(pendingUtf8, 0, pendingLen);
						} else {
							pendingLen = 0;
						}
						charBuffer.flip();
						if (charBuffer.hasRemaining()) {
							String text = sanitizeOutput(charBuffer.toString(), spec);
							if (!text.isEmpty()) {
								chunkConsumer.accept(text);
							}
						}
					}
				}
				if (read > remaining) {
					limitExceeded.set(true);
					handle.closeStdinQuietly();
					forceKillContainer(handle.containerName());
					handle.process().destroyForcibly();
					break;
				}
			}
			if (chunkConsumer != null && pendingLen > 0) {
				ByteBuffer tail = ByteBuffer.wrap(pendingUtf8, 0, pendingLen);
				CharBuffer tailChars = CharBuffer.allocate(pendingLen + 2);
				decoder.decode(tail, tailChars, true);
				decoder.flush(tailChars);
				tailChars.flip();
				if (tailChars.hasRemaining()) {
					String text = sanitizeOutput(tailChars.toString(), spec);
					if (!text.isEmpty()) {
						chunkConsumer.accept(text);
					}
				}
			}
		} catch (IOException ex) {
			log.debug("Stream closed during container execution {}: {}", handle.containerName(), ex.getMessage());
		}
	}

	private static String sanitizeOutput(String text, ContainerExecutionSpec spec) {
		if (text == null || text.isEmpty()) {
			return "";
		}
		String hostPath = spec.workDir().toAbsolutePath().normalize().toString();
		String sanitized = text.replace(hostPath, "/work");
		String slashPath = hostPath.replace('\\', '/');
		if (!slashPath.equals(hostPath)) {
			sanitized = sanitized.replace(slashPath, "/work");
		}
		return sanitized;
	}

	private static long elapsedMs(long startedNanos) {
		return Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
	}

	private record ActiveContainerHandle(
			String containerName,
			Process process,
			AtomicBoolean cancelled,
			OutputStream stdinStream,
			Object stdinLock,
			AtomicInteger stdinBytesWritten,
			AtomicBoolean stdinClosed,
			boolean interactive) {

		void closeStdinQuietly() {
			if (stdinStream == null) {
				return;
			}
			synchronized (stdinLock) {
				if (stdinClosed.compareAndSet(false, true)) {
					try {
						stdinStream.close();
					} catch (IOException ignored) {
						// Best-effort close on teardown
					}
				}
			}
		}
	}

	private record SmokeCheckOutcome(
			boolean passed,
			String message) {
	}
}
