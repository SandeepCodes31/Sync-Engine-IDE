package com.syncengine.execution.sandbox;

import com.syncengine.execution.config.ExecutionProperties;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Delegates isolated container execution over authenticated HTTPS to a dedicated
 * Docker-capable {@code sandbox-runner} host when the main Spring Boot API runs on a
 * PaaS environment (such as Render) that cannot expose {@code /var/run/docker.sock}.
 */
@Component
@ConditionalOnProperty(prefix = "app.execution", name = "mode", havingValue = "remote")
public class RemoteSandboxExecutor implements SandboxCommandExecutor {

	private static final Logger log = LoggerFactory.getLogger(RemoteSandboxExecutor.class);
	private static final int MIN_REMOTE_TOKEN_LENGTH = 16;

	private final ExecutionProperties properties;
	private final ObjectMapper objectMapper;
	private final HttpClient httpClient;
	private final boolean prodProfileActive;
	private final Set<String> activeExecutions = ConcurrentHashMap.newKeySet();

	@Autowired
	public RemoteSandboxExecutor(
			ExecutionProperties properties,
			ObjectMapper objectMapper,
			Environment environment) {
		this(
				properties,
				objectMapper,
				HttpClient.newBuilder()
						.connectTimeout(Duration.ofMillis(Math.max(500L, properties.remoteConnectTimeoutMs())))
						.build(),
				environment != null && Arrays.stream(environment.getActiveProfiles())
						.anyMatch(p -> "prod".equalsIgnoreCase(p)));
	}

	public RemoteSandboxExecutor(
			ExecutionProperties properties,
			ObjectMapper objectMapper,
			HttpClient httpClient,
			boolean prodProfileActive) {
		this.properties = properties;
		this.objectMapper = objectMapper;
		this.httpClient = httpClient;
		this.prodProfileActive = prodProfileActive;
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

		String validationError = validateRemoteConfig(props);
		if (validationError != null) {
			return new SandboxProbeResult(
					false,
					validationError,
					Set.of(),
					SandboxHealthState.EXECUTION_SERVICE_UNAVAILABLE,
					SandboxFailureCategory.EXECUTION_SERVICE_COMMUNICATION,
					null);
		}

		try {
			String baseUrl = props.remoteUrl().replaceAll("/+$", "");
			String imagesParam = String.join(",", requiredImages);
			URI uri = URI.create(baseUrl + "/v1/sandbox/health?images="
					+ java.net.URLEncoder.encode(imagesParam, StandardCharsets.UTF_8));
			HttpRequest request = HttpRequest.newBuilder(uri)
					.timeout(Duration.ofMillis(Math.max(1000L, props.remoteConnectTimeoutMs())))
					.header("Authorization", "Bearer " + props.remoteAuthToken())
					.header("Accept", "application/json")
					.GET()
					.build();

			HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (response.statusCode() == 401 || response.statusCode() == 403) {
				log.error("Remote execution service rejected backend credentials (status={})", response.statusCode());
				return new SandboxProbeResult(
						false,
						"Execution service authentication failed.",
						Set.of(),
						SandboxHealthState.EXECUTION_SERVICE_UNAVAILABLE,
						SandboxFailureCategory.EXECUTION_SERVICE_COMMUNICATION,
						null);
			}
			if (response.statusCode() < 200 || response.statusCode() >= 300) {
				return new SandboxProbeResult(
						false,
						"Execution service returned unhealthy status (" + response.statusCode() + ").",
						Set.of(),
						SandboxHealthState.EXECUTION_SERVICE_UNAVAILABLE,
						SandboxFailureCategory.EXECUTION_SERVICE_COMMUNICATION,
						null);
			}

			JsonNode json = objectMapper.readTree(response.body());
			boolean daemonAvailable = json.path("daemonAvailable").asBoolean(false);
			String statusMessage = json.path("statusMessage").asText(
					daemonAvailable ? "Sandbox ready" : "Docker daemon unavailable on execution host.");
			String stateRaw = json.path("state").asText("");
			String failureRaw = json.path("failureCategory").asText("");
			String daemonVersion = json.hasNonNull("daemonVersion") ? json.get("daemonVersion").asText(null) : null;
			Set<String> availableImages = new HashSet<>();
			JsonNode imagesNode = json.path("availableImages");
			if (imagesNode.isArray()) {
				for (JsonNode item : imagesNode) {
					String img = item.asText("");
					if (!img.isBlank()) {
						availableImages.add(img);
					}
				}
			}

			SandboxHealthState state = parseState(
					stateRaw,
					daemonAvailable ? SandboxHealthState.READY : SandboxHealthState.DOCKER_UNAVAILABLE);
			SandboxFailureCategory category = parseFailureCategory(
					failureRaw,
					daemonAvailable ? SandboxFailureCategory.NONE : SandboxFailureCategory.DOCKER_DAEMON_CONNECTION);

			return new SandboxProbeResult(daemonAvailable, statusMessage, availableImages, state, category, daemonVersion);
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return new SandboxProbeResult(
					false,
					"Execution service readiness check was interrupted.",
					Set.of(),
					SandboxHealthState.EXECUTION_SERVICE_UNAVAILABLE,
					SandboxFailureCategory.INTERRUPTED,
					null);
		} catch (Exception ex) {
			log.warn("Unable to reach remote execution service: {}", sanitizeException(ex));
			return new SandboxProbeResult(
					false,
					"Execution service unavailable. Reconnecting automatically when sandbox host becomes reachable.",
					Set.of(),
					SandboxHealthState.EXECUTION_SERVICE_UNAVAILABLE,
					SandboxFailureCategory.EXECUTION_SERVICE_COMMUNICATION,
					null);
		}
	}

	@Override
	public ContainerExecutionResult executeCommand(ContainerExecutionSpec spec) {
		long startedNanos = System.nanoTime();
		String validationError = validateRemoteConfig(properties);
		if (validationError != null) {
			return startupFailure(startedNanos, validationError);
		}

		activeExecutions.add(spec.executionId());
		try {
			List<Map<String, String>> filesPayload = collectWorkDirFiles(spec.workDir());
			boolean keepWorkspace = spec.writableWorkDir()
					&& spec.containerName() != null
					&& spec.containerName().startsWith("sync-exec-compile-");
			boolean cleanupAfterRun = !keepWorkspace;

			Map<String, Object> body = new LinkedHashMap<>();
			body.put("executionId", spec.executionId());
			body.put("containerName", spec.containerName());
			body.put("image", spec.image());
			body.put("command", spec.command());
			body.put("files", filesPayload);
			body.put("stdinBase64", spec.stdinBytes() != null
					? Base64.getEncoder().encodeToString(spec.stdinBytes())
					: "");
			body.put("timeoutMs", spec.timeoutMs());
			body.put("memoryMb", spec.memoryMb());
			body.put("cpus", spec.cpus());
			body.put("pidsLimit", spec.pidsLimit());
			body.put("maxOutputBytes", spec.maxOutputBytes());
			body.put("writableWorkDir", spec.writableWorkDir());
			body.put("interactive", spec.interactive());
			body.put("keepWorkspace", keepWorkspace);
			body.put("cleanupAfterRun", cleanupAfterRun);

			String jsonBody = objectMapper.writeValueAsString(body);
			String baseUrl = properties.remoteUrl().replaceAll("/+$", "");
			long requestTimeoutMs = Math.max(
					properties.remoteRequestTimeoutMs(),
					spec.timeoutMs() + 15_000L);

			HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/sandbox/executions"))
					.timeout(Duration.ofMillis(requestTimeoutMs))
					.header("Authorization", "Bearer " + properties.remoteAuthToken())
					.header("Content-Type", "application/json")
					.header("Accept", "application/x-ndjson, application/json")
					.POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
					.build();

			HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
			if (response.statusCode() == 401 || response.statusCode() == 403) {
				drainQuietly(response.body());
				return startupFailure(startedNanos, "Execution service authentication failed.");
			}
			if (response.statusCode() < 200 || response.statusCode() >= 300) {
				drainQuietly(response.body());
				return startupFailure(
						startedNanos,
						"Execution service failed to start container (status " + response.statusCode() + ").");
			}

			StringBuilder stdout = new StringBuilder();
			StringBuilder stderr = new StringBuilder();
			ContainerExecutionResult terminalResult = null;
			StreamListener listener = spec.streamListener() != null ? spec.streamListener() : StreamListener.NOOP;

			try (BufferedReader reader = new BufferedReader(
					new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
				String line;
				while ((line = reader.readLine()) != null) {
					if (line.isBlank()) {
						continue;
					}
					JsonNode event = objectMapper.readTree(line);
					String type = event.path("type").asText("");
					switch (type) {
						case "STDOUT" -> {
							String chunk = event.path("chunk").asText("");
							if (!chunk.isEmpty()) {
								stdout.append(chunk);
								listener.onStdout(chunk);
							}
						}
						case "STDERR" -> {
							String chunk = event.path("chunk").asText("");
							if (!chunk.isEmpty()) {
								stderr.append(chunk);
								listener.onStderr(chunk);
							}
						}
						case "RESULT" -> terminalResult = new ContainerExecutionResult(
								event.path("exitCode").asInt(-1),
								event.has("stdout") ? event.get("stdout").asText(stdout.toString()) : stdout.toString(),
								event.has("stderr") ? event.get("stderr").asText(stderr.toString()) : stderr.toString(),
								event.path("durationMs").asLong(elapsedMs(startedNanos)),
								event.path("timedOut").asBoolean(false),
								event.path("cancelled").asBoolean(false),
								event.path("outputLimitExceeded").asBoolean(false),
								event.path("sandboxStartupFailed").asBoolean(false),
								event.hasNonNull("startupFailureMessage")
										? event.get("startupFailureMessage").asText(null)
										: null);
						case "ERROR" -> terminalResult = startupFailure(
								startedNanos,
								event.path("message").asText("Execution service returned an execution error."));
						default -> {
							// Ignore unrecognized stream keepalives
						}
					}
				}
			}

			if (terminalResult != null) {
				return terminalResult;
			}
			return startupFailure(startedNanos, "Execution service closed stream unexpectedly.");
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return new ContainerExecutionResult(-1, "", "", elapsedMs(startedNanos), false, true, false, false, null);
		} catch (Exception ex) {
			log.warn("Remote execution transport failure for {}: {}", spec.executionId(), sanitizeException(ex));
			return startupFailure(startedNanos, "Execution service communication error.");
		} finally {
			activeExecutions.remove(spec.executionId());
		}
	}

	@Override
	public boolean writeStdin(String executionId, byte[] data, boolean closeEof, int maxTotalStdinBytes) {
		if (!activeExecutions.contains(executionId) || validateRemoteConfig(properties) != null) {
			return false;
		}
		try {
			String baseUrl = properties.remoteUrl().replaceAll("/+$", "");
			String payload = objectMapper.writeValueAsString(Map.of(
					"stdinBase64", data != null ? Base64.getEncoder().encodeToString(data) : "",
					"eof", closeEof,
					"maxTotalStdinBytes", maxTotalStdinBytes));
			HttpRequest request = HttpRequest.newBuilder(
							URI.create(baseUrl + "/v1/sandbox/executions/" + executionId + "/stdin"))
					.timeout(Duration.ofMillis(Math.max(2000L, properties.remoteConnectTimeoutMs())))
					.header("Authorization", "Bearer " + properties.remoteAuthToken())
					.header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
					.build();
			HttpResponse<String> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
				return objectMapper.readTree(resp.body()).path("accepted").asBoolean(false);
			}
		} catch (Exception ex) {
			log.debug("Remote stdin forward failed for {}: {}", executionId, sanitizeException(ex));
		}
		return false;
	}

	@Override
	public boolean cancelExecution(String executionId) {
		if (validateRemoteConfig(properties) != null) {
			return false;
		}
		try {
			String baseUrl = properties.remoteUrl().replaceAll("/+$", "");
			HttpRequest request = HttpRequest.newBuilder(
							URI.create(baseUrl + "/v1/sandbox/executions/" + executionId + "/cancel"))
					.timeout(Duration.ofMillis(Math.max(2000L, properties.remoteConnectTimeoutMs())))
					.header("Authorization", "Bearer " + properties.remoteAuthToken())
					.POST(HttpRequest.BodyPublishers.noBody())
					.build();
			HttpResponse<Void> resp = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
			return resp.statusCode() >= 200 && resp.statusCode() < 300;
		} catch (Exception ex) {
			log.debug("Remote execution cancel failed for {}: {}", executionId, sanitizeException(ex));
			return false;
		}
	}

	@Override
	public void cleanupExecution(String executionId) {
		if (executionId == null || executionId.isBlank() || validateRemoteConfig(properties) != null) {
			return;
		}
		try {
			String baseUrl = properties.remoteUrl().replaceAll("/+$", "");
			HttpRequest request = HttpRequest.newBuilder(
							URI.create(baseUrl + "/v1/sandbox/executions/" + executionId))
					.timeout(Duration.ofMillis(Math.max(2000L, properties.remoteConnectTimeoutMs())))
					.header("Authorization", "Bearer " + properties.remoteAuthToken())
					.DELETE()
					.build();
			httpClient.send(request, HttpResponse.BodyHandlers.discarding());
		} catch (Exception ex) {
			log.debug("Best-effort remote workspace cleanup failed for {}: {}", executionId, sanitizeException(ex));
		}
	}

	String validateRemoteConfig(ExecutionProperties props) {
		if (props.remoteUrl() == null || props.remoteUrl().isBlank()) {
			return "Execution service URL (EXECUTION_REMOTE_URL) is not configured.";
		}
		URI uri;
		try {
			uri = URI.create(props.remoteUrl().trim());
		} catch (IllegalArgumentException ex) {
			return "Execution service URL is malformed.";
		}
		String scheme = uri.getScheme();
		String host = uri.getHost();
		if (scheme == null || host == null) {
			return "Execution service URL must include scheme and host.";
		}
		boolean isLoopback = "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host);
		if (!"https".equalsIgnoreCase(scheme)) {
			if (prodProfileActive || !isLoopback || !"http".equalsIgnoreCase(scheme)) {
				return "Execution service URL must use authenticated HTTPS in production.";
			}
		}
		if (props.remoteAuthToken() == null || props.remoteAuthToken().length() < MIN_REMOTE_TOKEN_LENGTH) {
			return "Execution service authentication token (EXECUTION_REMOTE_AUTH_TOKEN) is missing or too short.";
		}
		return null;
	}

	private static List<Map<String, String>> collectWorkDirFiles(Path workDir) throws IOException {
		if (workDir == null || !Files.exists(workDir)) {
			return List.of();
		}
		List<Map<String, String>> files = new ArrayList<>();
		try (Stream<Path> walk = Files.walk(workDir, 3)) {
			for (Path path : walk.toList()) {
				if (!Files.isRegularFile(path)) {
					continue;
				}
				String rel = workDir.relativize(path).toString().replace('\\', '/');
				if (rel.contains("..") || rel.startsWith("/")) {
					continue;
				}
				byte[] raw = Files.readAllBytes(path);
				files.add(Map.of(
						"relativePath", rel,
						"contentBase64", Base64.getEncoder().encodeToString(raw)));
			}
		}
		return files;
	}

	private static ContainerExecutionResult startupFailure(long startedNanos, String message) {
		return new ContainerExecutionResult(-1, "", "", elapsedMs(startedNanos), false, false, false, true, message);
	}

	private static long elapsedMs(long startedNanos) {
		return Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
	}

	private static void drainQuietly(InputStream in) {
		if (in == null) return;
		try (in) {
			in.readAllBytes();
		} catch (IOException ignored) {
			// Ignore close error
		}
	}

	private static String sanitizeException(Exception ex) {
		String name = ex.getClass().getSimpleName();
		String msg = ex.getMessage();
		if (msg == null || msg.isBlank()) {
			return name;
		}
		return name + ": " + msg.replaceAll("Bearer\\s+\\S+", "Bearer ***");
	}

	private static SandboxHealthState parseState(String raw, SandboxHealthState fallback) {
		if (raw == null || raw.isBlank()) return fallback;
		try {
			return SandboxHealthState.valueOf(raw.trim());
		} catch (IllegalArgumentException ex) {
			return fallback;
		}
	}

	private static SandboxFailureCategory parseFailureCategory(String raw, SandboxFailureCategory fallback) {
		if (raw == null || raw.isBlank()) return fallback;
		try {
			return SandboxFailureCategory.valueOf(raw.trim());
		} catch (IllegalArgumentException ex) {
			return fallback;
		}
	}
}
