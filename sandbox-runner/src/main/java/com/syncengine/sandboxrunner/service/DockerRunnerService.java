package com.syncengine.sandboxrunner.service;

import com.syncengine.sandboxrunner.config.SandboxRunnerProperties;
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
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Hardened Docker container execution engine for the standalone {@code sandbox-runner}
 * service. Enforces TLS validation on remote Docker TCP endpoints, non-root read-only
 * container isolation, resource ceilings, interactive stdin forwarding, forced cleanup,
 * and automatic daemon health probing.
 */
@Service
public class DockerRunnerService {

	private static final Logger log = LoggerFactory.getLogger(DockerRunnerService.class);
	private static final int DOCKER_DAEMON_STARTUP_ERROR_CODE = 125;
	private static final Set<String> SAFE_DOCKER_CLI_ENV_KEYS = Set.of(
			"PATH", "Path", "DOCKER_HOST", "DOCKER_CERT_PATH", "DOCKER_TLS_VERIFY",
			"DOCKER_CONFIG", "DOCKER_CONTEXT", "HOME", "USERPROFILE",
			"SYSTEMROOT", "SystemRoot", "COMSPEC", "ComSpec", "TEMP", "TMP", "WINDIR");

	private final SandboxRunnerProperties properties;
	private final Semaphore concurrencySlots;
	private final ConcurrentHashMap<String, ActiveHandle> activeContainers = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, Instant> workspaceLastUsedAt = new ConcurrentHashMap<>();
	private final Set<String> preCancelledIds = ConcurrentHashMap.newKeySet();

	public DockerRunnerService(SandboxRunnerProperties properties) {
		this.properties = properties;
		this.concurrencySlots = new Semaphore(Math.max(1, properties.maxConcurrentExecutions()));
	}

	public record SandboxHealthReport(
			boolean daemonAvailable,
			String statusMessage,
			Set<String> availableImages,
			String state,
			String failureCategory,
			String daemonVersion) {
	}

	public record FileEntry(String relativePath, String contentBase64) {
	}

	public record ExecuteCommandRequest(
			String executionId,
			String containerName,
			String image,
			List<String> command,
			List<FileEntry> files,
			String stdinBase64,
			Long timeoutMs,
			Integer memoryMb,
			Double cpus,
			Integer pidsLimit,
			Integer maxOutputBytes,
			Boolean writableWorkDir,
			Boolean interactive,
			Boolean keepWorkspace,
			Boolean cleanupAfterRun) {

		public ExecuteCommandRequest {
			timeoutMs = timeoutMs != null ? timeoutMs : 5000L;
			memoryMb = memoryMb != null ? memoryMb : 128;
			cpus = cpus != null ? cpus : 1.0;
			pidsLimit = pidsLimit != null ? pidsLimit : 32;
			maxOutputBytes = maxOutputBytes != null ? maxOutputBytes : 1048576;
			writableWorkDir = Boolean.TRUE.equals(writableWorkDir);
			interactive = Boolean.TRUE.equals(interactive);
			keepWorkspace = Boolean.TRUE.equals(keepWorkspace);
			cleanupAfterRun = cleanupAfterRun == null || Boolean.TRUE.equals(cleanupAfterRun);
		}
	}

	public record ExecutionOutcome(
			int exitCode,
			String stdout,
			String stderr,
			long durationMs,
			boolean timedOut,
			boolean cancelled,
			boolean outputLimitExceeded,
			boolean sandboxStartupFailed,
			String startupFailureMessage) {
	}

	public interface StreamConsumer {
		void onStdout(String chunk);

		void onStderr(String chunk);
	}

	public SandboxHealthReport probeHealth(Set<String> requestedImages) {
		String endpointError = validateDockerEndpointSecurity(properties);
		if (endpointError != null) {
			return new SandboxHealthReport(
					false,
					endpointError,
					Set.of(),
					"DOCKER_UNAVAILABLE",
					"DOCKER_DAEMON_TLS_OR_AUTH",
					null);
		}

		Set<String> allowedConfiguredImages = allowedImages();
		Set<String> targetImages = (requestedImages == null || requestedImages.isEmpty())
				? allowedConfiguredImages
				: requestedImages.stream()
						.filter(allowedConfiguredImages::contains)
						.collect(java.util.stream.Collectors.toSet());
		if (targetImages.isEmpty()) {
			targetImages = allowedConfiguredImages;
		}

		String daemonVersion = null;
		try {
			ProcessBuilder versionPb = new ProcessBuilder(
					properties.dockerBinary(), "version", "--format", "{{.Server.Version}}|{{.Client.Version}}");
			configureDockerEnv(versionPb, properties);
			versionPb.redirectErrorStream(true);
			Process p = versionPb.start();
			String out;
			try (InputStream is = p.getInputStream()) {
				out = new String(is.readAllBytes(), StandardCharsets.UTF_8).trim();
			}
			if (!p.waitFor(properties.dockerConnectTimeoutMs(), TimeUnit.MILLISECONDS)) {
				p.destroyForcibly();
				return new SandboxHealthReport(
						false,
						"Docker daemon connection timed out.",
						Set.of(),
						"DOCKER_UNAVAILABLE",
						"DOCKER_DAEMON_CONNECTION",
						null);
			}
			if (p.exitValue() != 0) {
				String lower = out.toLowerCase(Locale.ROOT);
				if (lower.contains("tls") || lower.contains("certificate") || lower.contains("x509")
						|| lower.contains("permission denied") || lower.contains("unauthorized")) {
					return new SandboxHealthReport(
							false,
							"Docker daemon TLS or socket permission check failed.",
							Set.of(),
							"DOCKER_UNAVAILABLE",
							"DOCKER_DAEMON_TLS_OR_AUTH",
							null);
				}
				return new SandboxHealthReport(
						false,
						"Docker daemon unavailable.",
						Set.of(),
						"DOCKER_UNAVAILABLE",
						"DOCKER_DAEMON_CONNECTION",
						null);
			}
			String[] parts = out.split("\\|", 2);
			if (parts.length > 0 && !parts[0].isBlank()) {
				daemonVersion = parts[0].trim();
			}
		} catch (IOException ex) {
			return new SandboxHealthReport(
					false,
					"Docker CLI binary was not found on execution host.",
					Set.of(),
					"DOCKER_UNAVAILABLE",
					"DOCKER_DAEMON_CONNECTION",
					null);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return new SandboxHealthReport(
					false,
					"Docker health probe interrupted.",
					Set.of(),
					"DOCKER_UNAVAILABLE",
					"INTERRUPTED",
					null);
		}

		Set<String> installed = listLocalImages();
		Set<String> available = new HashSet<>();
		for (String img : targetImages) {
			if (installed.contains(img) || isImagePresent(img)) {
				available.add(img);
			}
		}
		if (available.isEmpty()) {
			return new SandboxHealthReport(
					false,
					"Docker daemon reachable, but no verified language images are pulled on execution host.",
					Set.of(),
					"DEGRADED",
					"DOCKER_IMAGE_UNAVAILABLE",
					daemonVersion);
		}

		String smokeError = runSecuritySmokeProbe(available);
		if (smokeError != null) {
			return new SandboxHealthReport(
					false,
					smokeError,
					Set.of(),
					"DOCKER_UNAVAILABLE",
					"CONTAINER_STARTUP",
					daemonVersion);
		}

		return new SandboxHealthReport(
				true,
				"Sandbox ready (" + available.size() + " of " + targetImages.size() + " runtime images verified).",
				available,
				"READY",
				"NONE",
				daemonVersion);
	}

	public ExecutionOutcome execute(ExecuteCommandRequest req, StreamConsumer streamConsumer) {
		long startedNanos = System.nanoTime();
		validateExecuteRequest(req);

		String endpointError = validateDockerEndpointSecurity(properties);
		if (endpointError != null) {
			return startupFailure(startedNanos, endpointError);
		}
		if (preCancelledIds.remove(req.executionId())) {
			return new ExecutionOutcome(-1, "", "", 0L, false, true, false, false, null);
		}

		boolean acquired = false;
		try {
			acquired = concurrencySlots.tryAcquire(5, TimeUnit.SECONDS);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return new ExecutionOutcome(-1, "", "", elapsedMs(startedNanos), false, true, false, false, null);
		}
		if (!acquired) {
			return startupFailure(startedNanos, "Execution runner is temporarily at full concurrency capacity.");
		}

		boolean deleteWorkspaceAfter = req.cleanupAfterRun() || !req.keepWorkspace();
		try {
			final Path workDir = prepareWorkDir(req.executionId(), req.files(), req.writableWorkDir());
			workspaceLastUsedAt.put(req.executionId(), Instant.now());

			List<String> dockerCmd = buildHardenedDockerCommand(req, workDir);
			ProcessBuilder pb = new ProcessBuilder(dockerCmd);
			configureDockerEnv(pb, properties);
			Process process = pb.start();

			AtomicBoolean cancelled = new AtomicBoolean(false);
			AtomicBoolean timedOut = new AtomicBoolean(false);
			AtomicBoolean outputExceeded = new AtomicBoolean(false);
			AtomicInteger combinedBytes = new AtomicInteger(0);
			int clampedMaxOutput = Math.min(Math.max(4096, req.maxOutputBytes()), properties.maxOutputBytes());
			long clampedTimeoutMs = Math.min(Math.max(500L, req.timeoutMs()), properties.maxTimeoutMs());

			ActiveHandle handle = new ActiveHandle(
					req.containerName(),
					process,
					cancelled,
					process.getOutputStream(),
					new Object(),
					new AtomicInteger(0),
					new AtomicBoolean(false),
					req.interactive());
			activeContainers.put(req.executionId(), handle);
			if (preCancelledIds.remove(req.executionId())) {
				cancelled.set(true);
				handle.closeStdinQuietly();
				forceKillContainer(req.containerName());
				process.destroyForcibly();
			}

			byte[] initialStdin = decodeBase64Bounded(req.stdinBase64(), properties.maxStdinBytes());
			ByteArrayOutputStream stdoutBuf = new ByteArrayOutputStream();
			ByteArrayOutputStream stderrBuf = new ByteArrayOutputStream();

			Thread outReader = Thread.ofVirtual().unstarted(() ->
					readStream(
							process.getInputStream(),
							stdoutBuf,
							combinedBytes,
							clampedMaxOutput,
							outputExceeded,
							handle,
							workDir,
							streamConsumer::onStdout));
			Thread errReader = Thread.ofVirtual().unstarted(() ->
					readStream(
							process.getErrorStream(),
							stderrBuf,
							combinedBytes,
							clampedMaxOutput,
							outputExceeded,
							handle,
							workDir,
							streamConsumer::onStderr));
			outReader.start();
			errReader.start();

			if (req.interactive()) {
				if (initialStdin.length > 0) {
					try {
						synchronized (handle.stdinLock()) {
							if (!handle.stdinClosed().get()) {
								handle.stdinStream().write(initialStdin);
								handle.stdinStream().flush();
								handle.stdinBytesWritten().addAndGet(initialStdin.length);
							}
						}
					} catch (IOException ignored) {
						handle.closeStdinQuietly();
					}
				}
			} else {
				try {
					synchronized (handle.stdinLock()) {
						if (initialStdin.length > 0) {
							handle.stdinStream().write(initialStdin);
							handle.stdinStream().flush();
						}
					}
				} catch (IOException ignored) {
					// Process may exit before reading stdin
				} finally {
					handle.closeStdinQuietly();
				}
			}

			int exitCode = -1;
			try {
				boolean exited = process.waitFor(clampedTimeoutMs, TimeUnit.MILLISECONDS);
				if (!exited) {
					timedOut.set(true);
					handle.closeStdinQuietly();
					forceKillContainer(req.containerName());
					process.destroyForcibly();
					process.waitFor(1000L, TimeUnit.MILLISECONDS);
				}
				if (!timedOut.get() && !cancelled.get()) {
					exitCode = process.exitValue();
				}
				outReader.join(1000L);
				errReader.join(1000L);
			} catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				cancelled.set(true);
				handle.closeStdinQuietly();
				forceKillContainer(req.containerName());
				process.destroyForcibly();
			} finally {
				handle.closeStdinQuietly();
				activeContainers.remove(req.executionId(), handle);
				if (timedOut.get() || cancelled.get() || outputExceeded.get()) {
					forceKillContainer(req.containerName());
				}
			}

			String stdout = sanitizeOutput(stdoutBuf.toString(StandardCharsets.UTF_8), workDir);
			String stderr = sanitizeOutput(stderrBuf.toString(StandardCharsets.UTF_8), workDir);
			if (outputExceeded.get()) {
				stderr = (stderr.isEmpty() ? "" : stderr + "\n")
						+ "[Execution terminated: combined output exceeded limit]";
			}

			boolean startupFailed = !timedOut.get()
					&& !cancelled.get()
					&& !outputExceeded.get()
					&& exitCode == DOCKER_DAEMON_STARTUP_ERROR_CODE;
			String startupMsg = startupFailed
					? "Sandbox container failed to start on execution host."
					: null;

			if (timedOut.get() || cancelled.get() || startupFailed) {
				deleteWorkspaceAfter = true;
			}
			return new ExecutionOutcome(
					exitCode,
					stdout,
					stderr,
					elapsedMs(startedNanos),
					timedOut.get(),
					cancelled.get(),
					outputExceeded.get(),
					startupFailed,
					startupMsg);
		} catch (IOException ex) {
			deleteWorkspaceAfter = true;
			log.error("Container execution IO failure for {}: {}", req.executionId(), ex.getMessage());
			return startupFailure(startedNanos, "Failed to launch isolated container on execution host.");
		} finally {
			if (deleteWorkspaceAfter) {
				cleanupWorkspace(req.executionId());
			} else {
				workspaceLastUsedAt.put(req.executionId(), Instant.now());
			}
			concurrencySlots.release();
		}
	}

	public boolean writeStdin(String executionId, byte[] data, boolean closeEof) {
		ActiveHandle handle = activeContainers.get(executionId);
		if (handle == null || !handle.interactive() || handle.stdinClosed().get() || !handle.process().isAlive()) {
			return false;
		}
		int len = data != null ? data.length : 0;
		synchronized (handle.stdinLock()) {
			if (handle.stdinClosed().get() || !handle.process().isAlive()) {
				return false;
			}
			if (handle.stdinBytesWritten().get() + len > properties.maxStdinBytes()) {
				throw new IllegalArgumentException("Cumulative stdin exceeds max limit");
			}
			try {
				if (len > 0) {
					handle.stdinStream().write(data);
					handle.stdinStream().flush();
					handle.stdinBytesWritten().addAndGet(len);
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

	public boolean cancelExecution(String executionId) {
		ActiveHandle handle = activeContainers.get(executionId);
		if (handle == null) {
			preCancelledIds.add(executionId);
			return false;
		}
		handle.cancelled().set(true);
		handle.closeStdinQuietly();
		forceKillContainer(handle.containerName());
		handle.process().destroyForcibly();
		return true;
	}

	public void cleanupWorkspace(String executionId) {
		if (executionId == null || !executionId.matches("^[a-fA-F0-9_-]{4,64}$")) {
			return;
		}
		workspaceLastUsedAt.remove(executionId);
		Path dir = Path.of(properties.workBaseDir()).toAbsolutePath().normalize().resolve("exec-" + executionId);
		deleteRecursivelyQuietly(dir);
	}

	@Scheduled(fixedDelay = 60_000L)
	public void reapExpiredWorkspaces() {
		Instant cutoff = Instant.now().minusSeconds(properties.workspaceTtlSeconds());
		for (Map.Entry<String, Instant> entry : workspaceLastUsedAt.entrySet()) {
			if (entry.getValue().isBefore(cutoff) && !activeContainers.containsKey(entry.getKey())) {
				cleanupWorkspace(entry.getKey());
			}
		}
	}

	@PreDestroy
	public void shutdown() {
		for (ActiveHandle handle : activeContainers.values()) {
			handle.cancelled().set(true);
			handle.closeStdinQuietly();
			forceKillContainer(handle.containerName());
			handle.process().destroyForcibly();
		}
		activeContainers.clear();
	}

	public List<String> buildHardenedDockerCommand(ExecuteCommandRequest req, Path workDir) {
		int clampedMem = Math.min(Math.max(32, req.memoryMb()), properties.maxMemoryMb());
		double clampedCpus = Math.min(Math.max(0.1, req.cpus()), properties.cpus());
		int clampedPids = Math.min(Math.max(4, req.pidsLimit()), properties.pidsLimit());
		String mount = workDir.toAbsolutePath().normalize() + ":/work:" + (req.writableWorkDir() ? "rw" : "ro");
		List<String> cmd = new ArrayList<>(List.of(
				properties.dockerBinary(),
				"run",
				"--rm",
				"--name", req.containerName(),
				"--init",
				"--network", "none",
				"--ipc", "none",
				"--user", "65534:65534",
				"--cap-drop=ALL",
				"--security-opt=no-new-privileges:true",
				"--read-only",
				"--tmpfs", "/tmp:rw,noexec,nosuid,size=32m",
				"--pids-limit=" + clampedPids,
				"--ulimit", "nofile=64:64",
				"--cpus=" + clampedCpus,
				"--memory=" + clampedMem + "m",
				"--memory-swap=" + clampedMem + "m",
				"--workdir", "/work",
				"-e", "HOME=/tmp",
				"-e", "LANG=C.UTF-8",
				"-v", mount,
				"-i"));
		if (properties.dockerRuntime() != null && properties.dockerRuntime().matches("^[a-zA-Z0-9_-]{1,32}$")) {
			cmd.add("--runtime=" + properties.dockerRuntime());
		}
		cmd.add(req.image());
		cmd.addAll(req.command());
		return cmd;
	}

	public static String validateDockerEndpointSecurity(SandboxRunnerProperties props) {
		String host = firstNonBlank(props.dockerHost(), System.getenv("DOCKER_HOST"));
		if (host == null) {
			return null;
		}
		String lower = host.toLowerCase(Locale.ROOT);
		if (lower.startsWith("tcp://") || lower.startsWith("http://")) {
			String tlsVerify = firstNonBlank(props.dockerTlsVerify(), System.getenv("DOCKER_TLS_VERIFY"));
			boolean tlsOk = "1".equals(tlsVerify) || "true".equalsIgnoreCase(tlsVerify);
			String certPath = firstNonBlank(props.dockerCertPath(), System.getenv("DOCKER_CERT_PATH"));
			if (!tlsOk || certPath == null || !Files.isDirectory(Path.of(certPath))) {
				return "Refusing unauthenticated Docker TCP endpoint; set DOCKER_TLS_VERIFY=1 and valid DOCKER_CERT_PATH.";
			}
		}
		return null;
	}

	private void validateExecuteRequest(ExecuteCommandRequest req) {
		if (req.executionId() == null || !req.executionId().matches("^[a-fA-F0-9_-]{4,64}$")) {
			throw new IllegalArgumentException("Invalid executionId");
		}
		if (req.containerName() == null || !req.containerName().matches("^[a-zA-Z0-9_-]{3,80}$")) {
			throw new IllegalArgumentException("Invalid containerName");
		}
		if (req.image() == null || !allowedImages().contains(req.image())) {
			throw new IllegalArgumentException("Requested execution image is not permitted by runner policy");
		}
		if (req.command() == null || req.command().isEmpty()) {
			throw new IllegalArgumentException("Execution command must not be empty");
		}
	}

	private Path prepareWorkDir(String executionId, List<FileEntry> files, boolean writable) throws IOException {
		Path base = Path.of(properties.workBaseDir()).toAbsolutePath().normalize();
		Files.createDirectories(base);
		try {
			Files.setPosixFilePermissions(base, PosixFilePermissions.fromString("rwx--x--x"));
		} catch (UnsupportedOperationException ignored) {
			// Windows hosts ignore POSIX permissions
		}
		Path execDir = base.resolve("exec-" + executionId).normalize();
		if (!execDir.startsWith(base)) {
			throw new IllegalArgumentException("Invalid execution workspace path");
		}
		Files.createDirectories(execDir);
		if (files != null) {
			int totalBytes = 0;
			for (FileEntry entry : files) {
				if (entry.relativePath() == null || entry.relativePath().isBlank()) {
					continue;
				}
				String rel = entry.relativePath().replace('\\', '/').trim();
				if (rel.startsWith("/") || rel.contains("..") || rel.contains("\u0000")) {
					throw new IllegalArgumentException("Invalid relative file path in execution payload");
				}
				byte[] content = decodeBase64Bounded(entry.contentBase64(), properties.maxSourceBytes());
				totalBytes += content.length;
				if (totalBytes > properties.maxSourceBytes()) {
					throw new IllegalArgumentException("Total execution workspace payload exceeds maxSourceBytes");
				}
				Path target = execDir.resolve(rel).normalize();
				if (!target.startsWith(execDir)) {
					throw new IllegalArgumentException("Path traversal blocked");
				}
				if (target.getParent() != null) {
					Files.createDirectories(target.getParent());
				}
				Files.write(target, content);
			}
		}
		try {
			String mode = writable ? "rwxrwxrwx" : "rwxr-xr-x";
			Files.setPosixFilePermissions(execDir, PosixFilePermissions.fromString(mode));
		} catch (UnsupportedOperationException ignored) {
			// Ignore on non-POSIX filesystems
		}
		return execDir;
	}

	private Set<String> allowedImages() {
		return Set.of(
				properties.javaImage(),
				properties.pythonImage(),
				properties.cppImage(),
				properties.javascriptImage());
	}

	private String runSecuritySmokeProbe(Set<String> availableImages) {
		String smokeImage = Stream.of(
						properties.pythonImage(),
						properties.javascriptImage(),
						properties.javaImage(),
						properties.cppImage())
				.filter(availableImages::contains)
				.findFirst()
				.orElse(null);
		if (smokeImage == null) {
			return "No runtime image available for sandbox security probe.";
		}
		String containerName = "sync-runner-probe-" + UUID.randomUUID().toString().substring(0, 10);
		List<String> cmd = new ArrayList<>(List.of(
				properties.dockerBinary(),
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
				"--pids-limit=" + properties.pidsLimit(),
				"--ulimit", "nofile=64:64",
				"--cpus=" + properties.cpus(),
				"--memory=64m",
				"--memory-swap=64m",
				"-e", "HOME=/tmp"));
		if (properties.dockerRuntime() != null && properties.dockerRuntime().matches("^[a-zA-Z0-9_-]{1,32}$")) {
			cmd.add("--runtime=" + properties.dockerRuntime());
		}
		cmd.addAll(List.of(
				smokeImage,
				"sh", "-c",
				"echo UID=$(id -u); "
						+ "if touch /__sync_ro_probe 2>/dev/null; then echo RO=FAIL; else echo RO=OK; fi; "
						+ "grep -E '^(NoNewPrivs|CapEff):' /proc/self/status; "
						+ "echo ROUTES=$(wc -l < /proc/net/route); "
						+ "echo SMOKE=OK"));
		try {
			ProcessBuilder pb = new ProcessBuilder(cmd);
			configureDockerEnv(pb, properties);
			pb.redirectErrorStream(true);
			Process p = pb.start();
			String output;
			try (InputStream is = p.getInputStream()) {
				output = new String(is.readAllBytes(), StandardCharsets.UTF_8);
			}
			if (!p.waitFor(properties.dockerOperationTimeoutMs(), TimeUnit.MILLISECONDS)) {
				forceKillContainer(containerName);
				p.destroyForcibly();
				return "Sandbox smoke test timed out.";
			}
			if (p.exitValue() != 0) {
				return "Sandbox smoke test failed with exit code " + p.exitValue() + ".";
			}
			boolean ok = output.contains("UID=65534")
					&& output.contains("RO=OK")
					&& output.matches("(?s).*NoNewPrivs:\\s+1.*")
					&& output.matches("(?s).*CapEff:\\s+0{16}.*")
					&& output.contains("ROUTES=1")
					&& output.contains("SMOKE=OK");
			return ok ? null : "Sandbox security assertions failed during smoke probe.";
		} catch (IOException ex) {
			return "Unable to execute Docker security smoke probe.";
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return "Sandbox smoke probe interrupted.";
		}
	}

	private Set<String> listLocalImages() {
		Set<String> tags = new HashSet<>();
		try {
			ProcessBuilder pb = new ProcessBuilder(properties.dockerBinary(), "images", "--format", "{{.Repository}}:{{.Tag}}");
			configureDockerEnv(pb, properties);
			pb.redirectErrorStream(true);
			Process p = pb.start();
			if (p.waitFor(properties.dockerOperationTimeoutMs(), TimeUnit.MILLISECONDS) && p.exitValue() == 0) {
				try (InputStream is = p.getInputStream()) {
					String out = new String(is.readAllBytes(), StandardCharsets.UTF_8);
					for (String line : out.split("\\R")) {
						String trimmed = line.trim();
						if (!trimmed.isEmpty() && !trimmed.contains("<none>")) {
							tags.add(trimmed);
						}
					}
				}
			} else {
				p.destroyForcibly();
			}
		} catch (Exception ignored) {
			// Fall back to per-image inspect
		}
		return tags;
	}

	private boolean isImagePresent(String image) {
		try {
			ProcessBuilder pb = new ProcessBuilder(properties.dockerBinary(), "image", "inspect", "--format", "{{.Id}}", image);
			configureDockerEnv(pb, properties);
			pb.redirectErrorStream(true);
			Process p = pb.start();
			boolean done = p.waitFor(properties.dockerOperationTimeoutMs(), TimeUnit.MILLISECONDS);
			if (!done) {
				p.destroyForcibly();
				return false;
			}
			return p.exitValue() == 0;
		} catch (Exception ex) {
			return false;
		}
	}

	private void forceKillContainer(String containerName) {
		if (containerName == null || !containerName.matches("^[a-zA-Z0-9_-]{3,80}$")) {
			return;
		}
		try {
			ProcessBuilder pb = new ProcessBuilder(properties.dockerBinary(), "rm", "-f", containerName);
			configureDockerEnv(pb, properties);
			pb.redirectErrorStream(true);
			Process p = pb.start();
			p.waitFor(2000L, TimeUnit.MILLISECONDS);
		} catch (Exception ignored) {
			// Best-effort cleanup
		}
	}

	private static void configureDockerEnv(ProcessBuilder pb, SandboxRunnerProperties props) {
		pb.environment().keySet().retainAll(SAFE_DOCKER_CLI_ENV_KEYS);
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

	private void readStream(
			InputStream in,
			ByteArrayOutputStream target,
			AtomicInteger combinedBytes,
			int maxBytes,
			AtomicBoolean exceeded,
			ActiveHandle handle,
			Path workDir,
			Consumer<String> chunkConsumer) {
		byte[] chunk = new byte[4096];
		CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
				.onMalformedInput(CodingErrorAction.REPLACE)
				.onUnmappableCharacter(CodingErrorAction.REPLACE);
		byte[] pendingUtf8 = new byte[4];
		int pendingLen = 0;

		try {
			int read;
			while ((read = in.read(chunk)) != -1) {
				int remaining = maxBytes - combinedBytes.get();
				if (remaining <= 0) {
					exceeded.set(true);
					handle.closeStdinQuietly();
					forceKillContainer(handle.containerName());
					handle.process().destroyForcibly();
					break;
				}
				int toWrite = Math.min(read, remaining);
				if (toWrite > 0) {
					target.write(chunk, 0, toWrite);
					combinedBytes.addAndGet(toWrite);
					byte[] combined = new byte[pendingLen + toWrite];
					if (pendingLen > 0) {
						System.arraycopy(pendingUtf8, 0, combined, 0, pendingLen);
					}
					System.arraycopy(chunk, 0, combined, pendingLen, toWrite);
					ByteBuffer bb = ByteBuffer.wrap(combined);
					CharBuffer cb = CharBuffer.allocate(combined.length);
					decoder.decode(bb, cb, false);
					pendingLen = bb.remaining();
					if (pendingLen > 0 && pendingLen <= pendingUtf8.length) {
						bb.get(pendingUtf8, 0, pendingLen);
					} else {
						pendingLen = 0;
					}
					cb.flip();
					if (cb.hasRemaining()) {
						String text = sanitizeOutput(cb.toString(), workDir);
						if (!text.isEmpty()) {
							chunkConsumer.accept(text);
						}
					}
				}
				if (read > remaining) {
					exceeded.set(true);
					handle.closeStdinQuietly();
					forceKillContainer(handle.containerName());
					handle.process().destroyForcibly();
					break;
				}
			}
			if (pendingLen > 0) {
				ByteBuffer tail = ByteBuffer.wrap(pendingUtf8, 0, pendingLen);
				CharBuffer tailChars = CharBuffer.allocate(pendingLen + 2);
				decoder.decode(tail, tailChars, true);
				decoder.flush(tailChars);
				tailChars.flip();
				if (tailChars.hasRemaining()) {
					String text = sanitizeOutput(tailChars.toString(), workDir);
					if (!text.isEmpty()) {
						chunkConsumer.accept(text);
					}
				}
			}
		} catch (IOException ignored) {
			// Stream closed on container exit
		}
	}

	private static String sanitizeOutput(String text, Path workDir) {
		if (text == null || text.isEmpty() || workDir == null) {
			return text == null ? "" : text;
		}
		String hostPath = workDir.toAbsolutePath().normalize().toString();
		String sanitized = text.replace(hostPath, "/work");
		String slashPath = hostPath.replace('\\', '/');
		return slashPath.equals(hostPath) ? sanitized : sanitized.replace(slashPath, "/work");
	}

	private static byte[] decodeBase64Bounded(String rawBase64, int maxBytes) {
		if (rawBase64 == null || rawBase64.isEmpty()) {
			return new byte[0];
		}
		byte[] decoded = Base64.getDecoder().decode(rawBase64);
		if (decoded.length > maxBytes) {
			throw new IllegalArgumentException("Payload exceeds configured byte ceiling");
		}
		return decoded;
	}

	private static void deleteRecursivelyQuietly(Path dir) {
		if (dir == null || !Files.exists(dir)) {
			return;
		}
		try (var stream = Files.walk(dir)) {
			stream.sorted(Comparator.reverseOrder()).forEach(path -> {
				try {
					Files.deleteIfExists(path);
				} catch (IOException ignored) {
					// Best-effort cleanup
				}
			});
		} catch (IOException ignored) {
			// Best-effort cleanup
		}
	}

	private static String firstNonBlank(String a, String b) {
		if (a != null && !a.isBlank()) return a.trim();
		if (b != null && !b.isBlank()) return b.trim();
		return null;
	}

	private static ExecutionOutcome startupFailure(long startedNanos, String message) {
		return new ExecutionOutcome(-1, "", "", elapsedMs(startedNanos), false, false, false, true, message);
	}

	private static long elapsedMs(long startedNanos) {
		return Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
	}

	private record ActiveHandle(
			String containerName,
			Process process,
			AtomicBoolean cancelled,
			OutputStream stdinStream,
			Object stdinLock,
			AtomicInteger stdinBytesWritten,
			AtomicBoolean stdinClosed,
			boolean interactive) {

		void closeStdinQuietly() {
			if (stdinStream == null) return;
			synchronized (stdinLock) {
				if (stdinClosed.compareAndSet(false, true)) {
					try {
						stdinStream.close();
					} catch (IOException ignored) {
						// Ignore close error
					}
				}
			}
		}
	}
}
