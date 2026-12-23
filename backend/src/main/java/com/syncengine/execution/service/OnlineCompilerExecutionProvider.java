package com.syncengine.execution.service;

import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.config.OnlineCompilerProperties;
import com.syncengine.execution.exception.ExecutionProviderException;
import com.syncengine.execution.model.ExecutionLanguage;
import com.syncengine.execution.model.ExecutionStatus;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * OnlineCompiler.io REST provider implementing synchronous remote compilation & execution
 * against {@code POST /api/run-code-sync/} and lightweight compiler discovery via
 * {@code GET /api/compilers/}. Never logs or returns API credentials and avoids blind retries.
 */
@Component
public class OnlineCompilerExecutionProvider implements ExecutionProvider {

	private static final Logger log = LoggerFactory.getLogger(OnlineCompilerExecutionProvider.class);
	private static final String PROVIDER_ID = "onlinecompiler";

	private static final Pattern JAVA_COMPILE_PATTERN =
			Pattern.compile("(?s)(error: compilation failed|\\.[jJ]ava:\\d+:\\s*error:)");
	private static final Pattern C_CPP_COMPILE_PATTERN =
			Pattern.compile("(?s)(code\\.(c|cc|cpp|cxx):\\s*(In function|\\d+:\\d*:?\\s*(fatal )?error:)|undefined reference to|collect2:\\s*error:)");
	private static final Pattern GO_COMPILE_PATTERN =
			Pattern.compile("(?s)(# command-line-arguments|\\./.*\\.go:\\d+:\\d+:)");
	private static final Pattern RUST_COMPILE_PATTERN =
			Pattern.compile("(?s)(error\\[E\\d+\\]:|error: aborting due to|error: could not compile)");
	private static final Pattern CSHARP_COMPILE_PATTERN =
			Pattern.compile("(?s)(error CS\\d+:|Build FAILED\\.)");

	private final ExecutionProperties executionProperties;
	private final OnlineCompilerProperties properties;
	private final Environment environment;
	private final ObjectMapper objectMapper;
	private final Clock clock;
	private final RestClient restClient;
	private final AtomicReference<CachedHealth> cachedHealthRef = new AtomicReference<>();
	private final Deque<Instant> providerCallTimestamps = new ArrayDeque<>();

	@Autowired
	public OnlineCompilerExecutionProvider(
			ExecutionProperties executionProperties,
			OnlineCompilerProperties properties,
			Environment environment,
			ObjectMapper objectMapper,
			Clock clock) {
		this(
				executionProperties,
				properties,
				environment,
				objectMapper,
				clock,
				buildDefaultRestClient(properties));
	}

	OnlineCompilerExecutionProvider(
			ExecutionProperties executionProperties,
			OnlineCompilerProperties properties,
			Environment environment,
			ObjectMapper objectMapper,
			Clock clock,
			RestClient restClient) {
		this.executionProperties = executionProperties;
		this.properties = properties;
		this.environment = environment;
		this.objectMapper = objectMapper;
		this.clock = clock;
		this.restClient = restClient;
	}

	private static RestClient buildDefaultRestClient(OnlineCompilerProperties props) {
		HttpClient httpClient = HttpClient.newBuilder()
				.connectTimeout(Duration.ofMillis(props.connectTimeoutMs()))
				.build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(Duration.ofMillis(props.responseTimeoutMs()));
		return RestClient.builder()
				.requestFactory(requestFactory)
				.build();
	}

	@Override
	public String providerId() {
		return PROVIDER_ID;
	}

	@Override
	public ProviderStatus checkHealth(boolean forceRefresh) {
		if (!properties.enabled()) {
			return new ProviderStatus(
					false,
					"DISABLED",
					"Code execution is disabled by configuration (ONLINE_COMPILER_ENABLED=false).",
					Set.of(),
					false,
					PROVIDER_ID);
		}
		if (!isValidEndpointUrl(properties.baseUrl())) {
			return new ProviderStatus(
					false,
					"PROVIDER_UNAVAILABLE",
					"Code execution provider URL must use HTTPS.",
					Set.of(),
					false,
					PROVIDER_ID);
		}
		if (properties.apiKey().isBlank()) {
			return new ProviderStatus(
					false,
					"API_KEY_MISSING",
					"OnlineCompiler.io API key is missing. Configure ONLINE_COMPILER_API_KEY on the backend.",
					Set.of(),
					false,
					PROVIDER_ID);
		}

		Instant now = clock.instant();
		CachedHealth cached = cachedHealthRef.get();
		if (!forceRefresh
				&& cached != null
				&& Duration.between(cached.checkedAt(), now).toMillis() < executionProperties.capabilityCacheMs()) {
			return cached.status();
		}

		ProviderStatus fresh = probeCompilersEndpoint();
		cachedHealthRef.set(new CachedHealth(fresh, now));
		return fresh;
	}

	private ProviderStatus probeCompilersEndpoint() {
		String compilersUrl = properties.baseUrl() + "/api/compilers/";
		try {
			ProbeOutcome outcome = restClient.get()
					.uri(compilersUrl)
					.accept(MediaType.APPLICATION_JSON)
					.exchange((req, res) -> {
						int status = res.getStatusCode().value();
						String body = new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8);
						return new ProbeOutcome(status, body);
					});

			if (outcome.statusCode() < 200 || outcome.statusCode() >= 300) {
				log.warn("OnlineCompiler compilers probe returned HTTP status={}", outcome.statusCode());
				return new ProviderStatus(
						false,
						"PROVIDER_UNAVAILABLE",
						"Execution provider is temporarily unavailable.",
						Set.of(),
						false,
						PROVIDER_ID);
			}

			JsonNode root = objectMapper.readTree(outcome.body());
			JsonNode compilersNode = root.path("compilers");
			if (!compilersNode.isArray()) {
				return new ProviderStatus(
						false,
						"PROVIDER_UNAVAILABLE",
						"Execution provider returned an unexpected compiler catalog response.",
						Set.of(),
						false,
						PROVIDER_ID);
			}

			Set<String> advertisedCompilerIds = new HashSet<>();
			for (JsonNode entry : compilersNode) {
				String id = entry.path("id").asText("");
				if (!id.isBlank()) {
					advertisedCompilerIds.add(id.trim());
				}
			}

			Set<String> readyLanguages = new HashSet<>();
			for (ExecutionLanguage lang : ExecutionLanguage.values()) {
				if (advertisedCompilerIds.contains(lang.onlineCompilerId())) {
					readyLanguages.add(lang.id());
				}
			}

			if (readyLanguages.isEmpty()) {
				return new ProviderStatus(
						false,
						"PROVIDER_UNAVAILABLE",
						"No compatible compilers were reported by the execution provider.",
						Set.of(),
						false,
						PROVIDER_ID);
			}

			return new ProviderStatus(
					true,
					"READY",
					"OnlineCompiler execution provider is ready.",
					Set.copyOf(readyLanguages),
					false,
					PROVIDER_ID);
		} catch (Exception ex) {
			log.warn("OnlineCompiler compilers probe failed cleanly: {}", sanitizeExceptionMessage(ex));
			return new ProviderStatus(
					false,
					"PROVIDER_UNAVAILABLE",
					"Unable to reach OnlineCompiler.io execution provider.",
					Set.of(),
					false,
					PROVIDER_ID);
		}
	}

	@Override
	public ProviderExecutionResult execute(ProviderExecutionRequest request) {
		if (!properties.enabled()) {
			throw new ExecutionProviderException(
					"Code execution is disabled by configuration (ONLINE_COMPILER_ENABLED=false).",
					HttpStatus.SERVICE_UNAVAILABLE);
		}
		if (!isValidEndpointUrl(properties.baseUrl())) {
			throw new ExecutionProviderException(
					"Execution provider URL must use HTTPS.", HttpStatus.SERVICE_UNAVAILABLE);
		}
		if (properties.apiKey().isBlank()) {
			throw new ExecutionProviderException(
					"OnlineCompiler.io API key is missing. Configure ONLINE_COMPILER_API_KEY on the backend.",
					HttpStatus.SERVICE_UNAVAILABLE);
		}

		enforceProviderRateWindow();

		int timeLimit = Math.max(1, Math.min(30, request.timeLimitSeconds() > 0
				? request.timeLimitSeconds()
				: properties.timeLimitSeconds()));
		int memoryLimit = Math.max(16, Math.min(512, request.memoryLimitMb() > 0
				? request.memoryLimitMb()
				: properties.memoryLimitMb()));

		Map<String, Object> payloadMap = new LinkedHashMap<>();
		payloadMap.put("compiler", request.compilerId());
		payloadMap.put("code", request.sourceCode());
		payloadMap.put("input", request.stdin() != null ? request.stdin() : "");
		payloadMap.put("time_limit", timeLimit);
		payloadMap.put("memory_limit", memoryLimit);

		byte[] serializedBody;
		try {
			serializedBody = objectMapper.writeValueAsBytes(payloadMap);
		} catch (Exception ex) {
			throw new ExecutionProviderException(
					"Failed to encode execution request payload.", HttpStatus.INTERNAL_SERVER_ERROR);
		}
		if (serializedBody.length > properties.maxRequestSizeBytes()) {
			throw new IllegalArgumentException(
					"Encoded execution payload exceeds maximum size of "
							+ properties.maxRequestSizeBytes() + " bytes");
		}

		String executeUrl = properties.baseUrl() + "/api/run-code-sync/";
		long startedNanos = System.nanoTime();
		RawProviderHttpResponse httpResponse;
		try {
			httpResponse = restClient.post()
					.uri(executeUrl)
					.header(HttpHeaders.AUTHORIZATION, properties.apiKey())
					.contentType(MediaType.APPLICATION_JSON)
					.accept(MediaType.APPLICATION_JSON)
					.body(serializedBody)
					.exchange((req, res) -> {
						int code = res.getStatusCode().value();
						String retryAfter = res.getHeaders().getFirst(HttpHeaders.RETRY_AFTER);
						String body = new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8);
						return new RawProviderHttpResponse(code, retryAfter, body);
					});
		} catch (ResourceAccessException ex) {
			log.warn("OnlineCompiler request timed out or failed I/O for executionId={}: {}",
					request.executionId(), sanitizeExceptionMessage(ex));
			throw new ExecutionProviderException(
					"Execution provider timed out or was unreachable. Please retry.",
					HttpStatus.GATEWAY_TIMEOUT,
					false);
		} catch (Exception ex) {
			log.warn("OnlineCompiler transport failure for executionId={}: {}",
					request.executionId(), sanitizeExceptionMessage(ex));
			throw new ExecutionProviderException(
					"Execution provider communication failed cleanly.",
					HttpStatus.SERVICE_UNAVAILABLE,
					false);
		}

		long wallMs = Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
		int statusCode = httpResponse.statusCode();
		if (statusCode == 401 || statusCode == 403 || statusCode == 404) {
			log.error("OnlineCompiler rejected backend request with HTTP {} for executionId={}",
					statusCode, request.executionId());
			cachedHealthRef.set(new CachedHealth(
					new ProviderStatus(
							false,
							"AUTHENTICATION_FAILED",
							"OnlineCompiler.io API authentication failed. Verify ONLINE_COMPILER_API_KEY on the backend.",
							Set.of(),
							false,
							PROVIDER_ID),
					clock.instant()));
			throw new ExecutionProviderException(
					"OnlineCompiler.io API authentication failed. Verify ONLINE_COMPILER_API_KEY on the backend.",
					HttpStatus.SERVICE_UNAVAILABLE);
		}
		if (statusCode == 429) {
			String waitHint = (httpResponse.retryAfter() != null && !httpResponse.retryAfter().isBlank())
					? " Retry after " + httpResponse.retryAfter().trim() + " seconds."
					: " Provider quota or concurrency limit reached.";
			log.warn("OnlineCompiler HTTP 429 rate limit hit for executionId={}", request.executionId());
			throw new ExecutionProviderException(
					"Execution provider rate limit reached." + waitHint,
					HttpStatus.TOO_MANY_REQUESTS,
					true);
		}
		if (statusCode == 400 || statusCode == 413) {
			log.warn("OnlineCompiler rejected payload HTTP {} for executionId={}",
					statusCode, request.executionId());
			throw new ExecutionProviderException(
					"Execution request was rejected by compiler provider.",
					HttpStatus.BAD_REQUEST);
		}
		if (statusCode < 200 || statusCode >= 300) {
			log.warn("OnlineCompiler returned HTTP {} for executionId={}", statusCode, request.executionId());
			throw new ExecutionProviderException(
					"Execution provider returned an error (HTTP " + statusCode + ").",
					HttpStatus.BAD_GATEWAY);
		}

		return parseSuccessBody(request, httpResponse.body(), wallMs, timeLimit);
	}

	private ProviderExecutionResult parseSuccessBody(
			ProviderExecutionRequest request,
			String responseBody,
			long wallMs,
			int timeLimitSeconds) {
		JsonNode json;
		try {
			json = objectMapper.readTree(responseBody);
			if (json == null || !json.isObject()) {
				throw new IOException("Expected JSON object from execution provider");
			}
		} catch (Exception ex) {
			log.warn("Malformed OnlineCompiler JSON for executionId={}: {}",
					request.executionId(), sanitizeExceptionMessage(ex));
			throw new ExecutionProviderException(
					"Execution provider returned a malformed response.",
					HttpStatus.BAD_GATEWAY);
		}

		if (!json.has("output") && !json.has("error") && !json.has("status") && !json.has("exit_code")) {
			throw new ExecutionProviderException(
					"Execution provider response missed expected execution fields.",
					HttpStatus.BAD_GATEWAY);
		}

		String rawOutput = textOrEmpty(json.get("output"));
		String rawError = textOrEmpty(json.get("error"));
		String statusStr = textOrEmpty(json.get("status")).trim().toLowerCase(Locale.ROOT);
		Integer exitCode = (json.has("exit_code") && !json.get("exit_code").isNull())
				? json.get("exit_code").asInt()
				: null;
		boolean providerTruncated = json.path("truncated").asBoolean(false);
		String timeStr = textOrEmpty(json.get("time")).trim();
		String memoryStr = textOrEmpty(json.get("memory")).trim();
		long reportedMs = parseTimeMs(timeStr, wallMs);

		int maxOut = executionProperties.maxOutputBytes();
		TruncatedText safeOut = enforceOutputLimit(rawOutput, maxOut);
		TruncatedText safeErr = enforceOutputLimit(rawError, maxOut);
		boolean outputTruncated = providerTruncated || safeOut.truncated() || safeErr.truncated()
				|| Integer.valueOf(153).equals(exitCode);

		boolean compilationFailed = (exitCode == null || exitCode != 0)
				&& !safeErr.text().isBlank()
				&& looksLikeCompilationError(request.language(), safeErr.text(), timeStr, memoryStr);

		if (compilationFailed) {
			return new ProviderExecutionResult(
					ExecutionStatus.COMPILATION_ERROR,
					"",
					"",
					safeErr.text(),
					exitCode != null ? exitCode : 1,
					reportedMs,
					false,
					outputTruncated,
					"Compilation failed.");
		}

		if (request.compileOnly()) {
			return new ProviderExecutionResult(
					ExecutionStatus.COMPLETED,
					"",
					"",
					"",
					0,
					reportedMs,
					false,
					false,
					null);
		}

		if (Integer.valueOf(124).equals(exitCode)
				|| "timeout".equals(statusStr)
				|| "time_limit_exceeded".equals(statusStr)) {
			return new ProviderExecutionResult(
					ExecutionStatus.TIMEOUT,
					safeOut.text(),
					safeErr.text(),
					"",
					exitCode != null ? exitCode : 124,
					reportedMs,
					true,
					outputTruncated,
					"Execution timed out after " + timeLimitSeconds + " seconds.");
		}

		if (Integer.valueOf(137).equals(exitCode)) {
			return new ProviderExecutionResult(
					ExecutionStatus.RUNTIME_ERROR,
					safeOut.text(),
					safeErr.text(),
					"",
					137,
					reportedMs,
					false,
					outputTruncated,
					"Execution exceeded memory limit.");
		}

		if (Integer.valueOf(71).equals(exitCode)) {
			return new ProviderExecutionResult(
					ExecutionStatus.RUNTIME_ERROR,
					safeOut.text(),
					safeErr.text(),
					"",
					71,
					reportedMs,
					false,
					outputTruncated,
					"Execution exceeded provider process limit.");
		}

		if (outputTruncated && Integer.valueOf(153).equals(exitCode)) {
			return new ProviderExecutionResult(
					ExecutionStatus.RUNTIME_ERROR,
					safeOut.text(),
					safeErr.text(),
					"",
					153,
					reportedMs,
					false,
					true,
					"Execution output exceeded maximum allowed size.");
		}

		boolean failedExit = (exitCode != null && exitCode != 0)
				|| ("error".equals(statusStr) && exitCode == null);
		if (failedExit) {
			int code = exitCode != null ? exitCode : 1;
			return new ProviderExecutionResult(
					ExecutionStatus.RUNTIME_ERROR,
					safeOut.text(),
					safeErr.text(),
					"",
					code,
					reportedMs,
					false,
					outputTruncated,
					"Process exited with non-zero code " + code + ".");
		}

		return new ProviderExecutionResult(
				ExecutionStatus.COMPLETED,
				safeOut.text(),
				safeErr.text(),
				"",
				exitCode != null ? exitCode : 0,
				reportedMs,
				false,
				outputTruncated,
				null);
	}

	private void enforceProviderRateWindow() {
		Instant now = clock.instant();
		Instant windowStart = now.minusSeconds(60);
		synchronized (providerCallTimestamps) {
			while (!providerCallTimestamps.isEmpty() && providerCallTimestamps.peekFirst().isBefore(windowStart)) {
				providerCallTimestamps.pollFirst();
			}
			if (providerCallTimestamps.size() >= properties.rateLimitPerMinute()) {
				throw new ExecutionProviderException(
						"Workspace compiler quota protection triggered. Please wait a moment and try again.",
						HttpStatus.TOO_MANY_REQUESTS,
						true);
			}
			providerCallTimestamps.addLast(now);
		}
	}

	private boolean isValidEndpointUrl(String url) {
		if (url == null || url.isBlank()) {
			return false;
		}
		URI uri;
		try {
			uri = URI.create(url.trim());
		} catch (IllegalArgumentException ex) {
			return false;
		}
		String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
		String host = uri.getHost() != null ? uri.getHost().toLowerCase(Locale.ROOT) : "";
		if ("https".equals(scheme) && !host.isBlank()) {
			return true;
		}
		boolean isProd = environment != null && environment.acceptsProfiles(Profiles.of("prod"));
		if (!isProd && "http".equals(scheme)
				&& ("localhost".equals(host) || "127.0.0.1".equals(host) || "::1".equals(host))) {
			return true;
		}
		return false;
	}

	static boolean looksLikeCompilationError(
			ExecutionLanguage language,
			String errorText,
			String timeStr,
			String memoryStr) {
		if (language == null || !language.isCompilationRequired() || errorText == null || errorText.isBlank()) {
			return false;
		}
		return switch (language) {
			case JAVA -> JAVA_COMPILE_PATTERN.matcher(errorText).find();
			case C, CPP -> C_CPP_COMPILE_PATTERN.matcher(errorText).find()
					|| ("0.0000".equals(timeStr) && "0".equals(memoryStr) && errorText.contains("error:"));
			case GO -> GO_COMPILE_PATTERN.matcher(errorText).find()
					|| ("0.0000".equals(timeStr) && "0".equals(memoryStr));
			case RUST -> RUST_COMPILE_PATTERN.matcher(errorText).find();
			case CSHARP -> CSHARP_COMPILE_PATTERN.matcher(errorText).find();
			default -> false;
		};
	}

	private static long parseTimeMs(String timeStr, long fallbackMs) {
		if (timeStr == null || timeStr.isBlank()) {
			return fallbackMs;
		}
		try {
			double seconds = Double.parseDouble(timeStr);
			long ms = Math.round(seconds * 1000.0);
			return ms > 0 ? ms : fallbackMs;
		} catch (NumberFormatException ex) {
			return fallbackMs;
		}
	}

	private static TruncatedText enforceOutputLimit(String raw, int maxBytes) {
		if (raw == null || raw.isEmpty()) {
			return new TruncatedText("", false);
		}
		byte[] bytes = raw.getBytes(StandardCharsets.UTF_8);
		if (bytes.length <= maxBytes) {
			return new TruncatedText(raw, false);
		}
		String sliced = new String(bytes, 0, maxBytes, StandardCharsets.UTF_8);
		return new TruncatedText(sliced + "\n[Output truncated to configured byte limit]", true);
	}

	private static String textOrEmpty(JsonNode node) {
		return (node == null || node.isNull()) ? "" : node.asText("");
	}

	private String sanitizeExceptionMessage(Throwable ex) {
		String msg = ex.getMessage();
		if (msg == null || msg.isBlank()) {
			return ex.getClass().getSimpleName();
		}
		String key = properties.apiKey();
		if (!key.isBlank() && msg.contains(key)) {
			msg = msg.replace(key, "[REDACTED]");
		}
		return msg;
	}

	private record CachedHealth(ProviderStatus status, Instant checkedAt) {
	}

	private record ProbeOutcome(int statusCode, String body) {
	}

	private record RawProviderHttpResponse(int statusCode, String retryAfter, String body) {
	}

	private record TruncatedText(String text, boolean truncated) {
	}
}
