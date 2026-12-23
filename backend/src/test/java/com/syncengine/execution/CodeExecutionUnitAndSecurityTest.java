package com.syncengine.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.config.OnlineCompilerProperties;
import com.syncengine.execution.exception.ExecutionProviderException;
import com.syncengine.execution.model.ExecutionLanguage;
import com.syncengine.execution.model.ExecutionStatus;
import com.syncengine.execution.service.ExecutionProvider.ProviderExecutionRequest;
import com.syncengine.execution.service.ExecutionProvider.ProviderExecutionResult;
import com.syncengine.execution.service.ExecutionProvider.ProviderStatus;
import com.syncengine.execution.service.OnlineCompilerExecutionProvider;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Unit and HTTP protocol tests for {@link OnlineCompilerExecutionProvider}, language mappings,
 * request validation, sanitized credential handling, timeout/rate-limit responses, and no-retry safety.
 */
class CodeExecutionUnitAndSecurityTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static ExecutionProperties defaultExecProps() {
		return new ExecutionProperties(4, 12, 2, 60, 20, 102400, 32768, 1048576, 1000L);
	}

	private static OnlineCompilerProperties props(
			boolean enabled,
			String baseUrl,
			String apiKey,
			long responseTimeoutMs,
			int maxRequestBytes,
			int rateLimitPerMinute) {
		return new OnlineCompilerProperties(
				enabled,
				baseUrl,
				apiKey,
				2000L,
				responseTimeoutMs,
				10,
				512,
				maxRequestBytes,
				rateLimitPerMinute);
	}

	@Test
	void enforcesProviderConfigHttpsInProdAndCredentialRedaction() {
		MockEnvironment prodEnv = new MockEnvironment();
		prodEnv.setActiveProfiles("prod");

		OnlineCompilerExecutionProvider disabledProvider = new OnlineCompilerExecutionProvider(
				defaultExecProps(),
				props(false, "https://api.onlinecompiler.io", "some-key", 5000L, 131072, 50),
				prodEnv,
				MAPPER,
				Clock.systemUTC());
		ProviderStatus disabledStatus = disabledProvider.checkHealth(true);
		assertThat(disabledStatus.available()).isFalse();
		assertThat(disabledStatus.state()).isEqualTo("DISABLED");

		OnlineCompilerExecutionProvider missingKey = new OnlineCompilerExecutionProvider(
				defaultExecProps(),
				props(true, "https://api.onlinecompiler.io", "", 5000L, 131072, 50),
				prodEnv,
				MAPPER,
				Clock.systemUTC());
		ProviderStatus missingKeyStatus = missingKey.checkHealth(true);
		assertThat(missingKeyStatus.available()).isFalse();
		assertThat(missingKeyStatus.state()).isEqualTo("API_KEY_MISSING");
		assertThatThrownBy(() -> missingKey.execute(new ProviderExecutionRequest(
				"exec-1", ExecutionLanguage.PYTHON, "python-3.14", "print(1)", "", 10, 256, false)))
				.isInstanceOf(ExecutionProviderException.class)
				.hasMessageContaining("API key");

		OnlineCompilerExecutionProvider httpProd = new OnlineCompilerExecutionProvider(
				defaultExecProps(),
				props(true, "http://127.0.0.1:8080", "secret-key-abc", 5000L, 131072, 50),
				prodEnv,
				MAPPER,
				Clock.systemUTC());
		ProviderStatus httpProdStatus = httpProd.checkHealth(true);
		assertThat(httpProdStatus.available()).isFalse();
		assertThat(httpProdStatus.message()).contains("HTTPS");
		assertThatThrownBy(() -> httpProd.execute(new ProviderExecutionRequest(
				"exec-2", ExecutionLanguage.PYTHON, "python-3.14", "print(1)", "", 10, 256, false)))
				.isInstanceOf(ExecutionProviderException.class)
				.satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("secret-key-abc"));
	}

	@Test
	void mapsVerifiedLanguagesAndAliasesSafely() {
		assertThat(ExecutionLanguage.fromId("java").orElseThrow().onlineCompilerId()).isEqualTo("openjdk-25");
		assertThat(ExecutionLanguage.fromId("py").orElseThrow().onlineCompilerId()).isEqualTo("python-3.14");
		assertThat(ExecutionLanguage.fromId("c").orElseThrow().onlineCompilerId()).isEqualTo("gcc-15");
		assertThat(ExecutionLanguage.fromId("cpp").orElseThrow().onlineCompilerId()).isEqualTo("g++-15");
		assertThat(ExecutionLanguage.fromId("node").orElseThrow().onlineCompilerId()).isEqualTo("nodejs-24");
		assertThat(ExecutionLanguage.fromId("ts").orElseThrow().onlineCompilerId()).isEqualTo("typescript-deno");
		assertThat(ExecutionLanguage.fromId("golang").orElseThrow().onlineCompilerId()).isEqualTo("go-1.26");
		assertThat(ExecutionLanguage.fromId("csharp").orElseThrow().onlineCompilerId()).isEqualTo("dotnet-csharp-10");
		assertThat(ExecutionLanguage.fromId("php").orElseThrow().onlineCompilerId()).isEqualTo("php-8.5");
		assertThat(ExecutionLanguage.fromId("rb").orElseThrow().onlineCompilerId()).isEqualTo("ruby-4.0");
		assertThat(ExecutionLanguage.fromId("rust").orElseThrow().onlineCompilerId()).isEqualTo("rust-1.93");
		assertThat(ExecutionLanguage.fromId("brainfuck")).isEmpty();
	}

	@Test
	void executesOverHttpWithInputFieldAndHandlesAllProviderResponsesWithoutRetrying() throws Exception {
		AtomicInteger executeCalls = new AtomicInteger();
		AtomicReference<String> seenAuthHeader = new AtomicReference<>();
		AtomicReference<JsonNode> seenPayload = new AtomicReference<>();
		AtomicReference<String> scenario = new AtomicReference<>("success");

		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/api/compilers/", exchange -> {
			byte[] bytes = """
					{"compilers":[{"id":"openjdk-25"},{"id":"python-3.14"},{"id":"gcc-15"},{"id":"g++-15"},{"id":"nodejs-24"}]}
					""".getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, bytes.length);
			try (OutputStream os = exchange.getResponseBody()) {
				os.write(bytes);
			}
		});
		server.createContext("/api/run-code-sync/", exchange -> {
			executeCalls.incrementAndGet();
			seenAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
			String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			seenPayload.set(MAPPER.readTree(reqBody));

			String mode = scenario.get();
			int status = 200;
			String body = switch (mode) {
				case "success" -> """
						{"output":"30\\n","error":"","status":"success","exit_code":0,"time":"0.0410","memory":"13500"}
						""";
				case "compile_err" -> """
						{"output":"","error":"Main.java:1: error: ';' expected\\nerror: compilation failed\\n","status":"error","exit_code":1,"time":"0.35","memory":"200000"}
						""";
				case "runtime_err" -> """
						{"output":"","error":"ZeroDivisionError: division by zero\\n","status":"error","exit_code":1,"time":"0.05","memory":"15000"}
						""";
				case "exit_timeout" -> """
						{"output":"","error":"","status":"error","exit_code":124,"time":"10.00","memory":"12000"}
						""";
				case "oom" -> """
						{"output":"","error":"Killed","status":"error","exit_code":137,"time":"0.12","memory":"524288"}
						""";
				case "bad_auth" -> {
					status = 403;
					yield "{\"detail\":\"Authentication credentials were not provided.\"}";
				}
				case "rate_limit" -> {
					status = 429;
					exchange.getResponseHeaders().add("Retry-After", "12");
					yield "{\"detail\":\"Rate limit exceeded\"}";
				}
				case "malformed" -> "{not-valid-json";
				case "http_timeout" -> {
					try {
						Thread.sleep(1600);
					} catch (InterruptedException ignored) {
						Thread.currentThread().interrupt();
					}
					yield "{\"output\":\"late\"}";
				}
				default -> {
					status = 500;
					yield "{\"detail\":\"Upstream crash\"}";
				}
			};
			byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(status, bytes.length);
			try (OutputStream os = exchange.getResponseBody()) {
				os.write(bytes);
			}
		});
		server.start();

		try {
			String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
			MockEnvironment testEnv = new MockEnvironment();
			testEnv.setActiveProfiles("test");
			String secretKey = "unit-test-secret-api-key";
			OnlineCompilerExecutionProvider provider = new OnlineCompilerExecutionProvider(
					defaultExecProps(),
					props(true, baseUrl, secretKey, 900L, 4096, 50),
					testEnv,
					MAPPER,
					Clock.systemUTC());

			ProviderStatus health = provider.checkHealth(true);
			assertThat(health.available()).isTrue();
			assertThat(health.state()).isEqualTo("READY");
			assertThat(health.interactiveStdinSupported()).isFalse();
			assertThat(health.availableLanguageIds())
					.containsExactlyInAnyOrderElementsOf(Set.of("java", "python", "c", "cpp", "javascript"));

			// 1. Success + input payload verification (raw Authorization without Bearer prefix)
			ProviderExecutionResult ok = provider.execute(new ProviderExecutionRequest(
					"exec-ok", ExecutionLanguage.PYTHON, "python-3.14", "print(int(input())+int(input()))", "10\n20", 10, 256, false));
			assertThat(ok.status()).isEqualTo(ExecutionStatus.COMPLETED);
			assertThat(ok.stdout()).isEqualTo("30\n");
			assertThat(ok.exitCode()).isEqualTo(0);
			assertThat(seenAuthHeader.get()).isEqualTo(secretKey);
			assertThat(seenPayload.get().path("compiler").asText()).isEqualTo("python-3.14");
			assertThat(seenPayload.get().path("input").asText()).isEqualTo("10\n20");
			assertThat(seenPayload.get().has("stdin")).isFalse();

			// 2. Compilation error
			scenario.set("compile_err");
			ProviderExecutionResult compileErr = provider.execute(new ProviderExecutionRequest(
					"exec-ce", ExecutionLanguage.JAVA, "openjdk-25", "class Main { broken }", "", 10, 512, false));
			assertThat(compileErr.status()).isEqualTo(ExecutionStatus.COMPILATION_ERROR);
			assertThat(compileErr.compileOutput()).contains("error: ';' expected");

			// 3. Runtime error
			scenario.set("runtime_err");
			ProviderExecutionResult runtimeErr = provider.execute(new ProviderExecutionRequest(
					"exec-re", ExecutionLanguage.PYTHON, "python-3.14", "1/0", "", 10, 256, false));
			assertThat(runtimeErr.status()).isEqualTo(ExecutionStatus.RUNTIME_ERROR);
			assertThat(runtimeErr.stderr()).contains("ZeroDivisionError");

			// 4. Timeout exit code 124
			scenario.set("exit_timeout");
			ProviderExecutionResult timeoutRes = provider.execute(new ProviderExecutionRequest(
					"exec-to", ExecutionLanguage.PYTHON, "python-3.14", "while True: pass", "", 10, 256, false));
			assertThat(timeoutRes.status()).isEqualTo(ExecutionStatus.TIMEOUT);
			assertThat(timeoutRes.timedOut()).isTrue();

			// Verbatim multiline & whitespace stdin preservation
			scenario.set("success");
			String verbatimStdin = "  Sandeep Kumar  \n21\nline with $special & trailing newline\n";
			provider.execute(new ProviderExecutionRequest(
					"exec-stdin-verbatim",
					ExecutionLanguage.PYTHON,
					"python-3.14",
					"import sys; print(sys.stdin.read())",
					verbatimStdin,
					10,
					256,
					false));
			assertThat(seenPayload.get().path("input").asText()).isEqualTo(verbatimStdin);
			assertThat(provider.checkHealth(true).interactiveStdinSupported()).isFalse();

			// 5. OOM exit code 137
			scenario.set("oom");
			ProviderExecutionResult oomRes = provider.execute(new ProviderExecutionRequest(
					"exec-oom", ExecutionLanguage.PYTHON, "python-3.14", "x='a'*10**9", "", 10, 256, false));
			assertThat(oomRes.status()).isEqualTo(ExecutionStatus.RUNTIME_ERROR);
			assertThat(oomRes.errorMessage()).containsIgnoringCase("memory");

			// 6. Bad auth (must not leak API key and must surface AUTHENTICATION_FAILED status)
			scenario.set("bad_auth");
			assertThatThrownBy(() -> provider.execute(new ProviderExecutionRequest(
					"exec-403", ExecutionLanguage.PYTHON, "python-3.14", "print(1)", "", 10, 256, false)))
					.isInstanceOf(ExecutionProviderException.class)
					.satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(secretKey));
			assertThat(provider.checkHealth(false).state()).isEqualTo("AUTHENTICATION_FAILED");
			assertThat(provider.checkHealth(true).state()).isEqualTo("READY");

			// 7. HTTP 429 Retry-After
			scenario.set("rate_limit");
			assertThatThrownBy(() -> provider.execute(new ProviderExecutionRequest(
					"exec-429", ExecutionLanguage.PYTHON, "python-3.14", "print(1)", "", 10, 256, false)))
					.isInstanceOf(ExecutionProviderException.class)
					.satisfies(ex -> {
						ExecutionProviderException pex = (ExecutionProviderException) ex;
						assertThat(pex.suggestedStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
						assertThat(pex.getMessage()).contains("12 seconds");
					});

			// 8. Malformed JSON
			scenario.set("malformed");
			assertThatThrownBy(() -> provider.execute(new ProviderExecutionRequest(
					"exec-json", ExecutionLanguage.PYTHON, "python-3.14", "print(1)", "", 10, 256, false)))
					.isInstanceOf(ExecutionProviderException.class)
					.satisfies(ex -> assertThat(((ExecutionProviderException) ex).suggestedStatus())
							.isEqualTo(HttpStatus.BAD_GATEWAY));

			// 9. Request payload limit enforced before sending
			assertThatThrownBy(() -> provider.execute(new ProviderExecutionRequest(
					"exec-big", ExecutionLanguage.PYTHON, "python-3.14", "x".repeat(5000), "", 10, 256, false)))
					.isInstanceOf(IllegalArgumentException.class);

			// 10. HTTP read timeout triggers exactly ONE provider call (no blind retry)
			int callsBeforeTimeout = executeCalls.get();
			scenario.set("http_timeout");
			assertThatThrownBy(() -> provider.execute(new ProviderExecutionRequest(
					"exec-http-to", ExecutionLanguage.PYTHON, "python-3.14", "print(1)", "", 10, 256, false)))
					.isInstanceOf(ExecutionProviderException.class)
					.satisfies(ex -> assertThat(((ExecutionProviderException) ex).suggestedStatus())
							.isEqualTo(HttpStatus.GATEWAY_TIMEOUT));
			assertThat(executeCalls.get()).isEqualTo(callsBeforeTimeout + 1);
		} finally {
			server.stop(0);
		}
	}
}
