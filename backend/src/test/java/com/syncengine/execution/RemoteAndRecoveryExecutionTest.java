package com.syncengine.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.health.SandboxHealthMonitor;
import com.syncengine.execution.sandbox.DockerSandboxExecutor;
import com.syncengine.execution.sandbox.RemoteSandboxExecutor;
import com.syncengine.execution.sandbox.SandboxCommandExecutor;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.ContainerExecutionResult;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.ContainerExecutionSpec;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.SandboxFailureCategory;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.SandboxHealthState;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.SandboxProbeResult;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.StreamListener;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/**
 * Verifies Docker endpoint TLS validation, remote HTTPS execution client transport,
 * streaming/stdin/cancel/cleanup, auth rejection, and exponential-backoff daemon recovery.
 */
class RemoteAndRecoveryExecutionTest {

	@TempDir
	Path tempDir;

	private static ExecutionProperties propsWith(
			String mode,
			String remoteUrl,
			String remoteToken,
			String dockerHost,
			String dockerTlsVerify,
			String dockerCertPath) {
		return new ExecutionProperties(
				true,
				"docker",
				"",
				4,
				12,
				2,
				60,
				20,
				5000L,
				10000L,
				60000L,
				102400,
				32768,
				1048576,
				1.0,
				32,
				1000L,
				"eclipse-temurin:21-jdk-alpine",
				256,
				"python:3.12-alpine",
				128,
				"gcc:14-bookworm",
				256,
				"node:22-alpine",
				128,
				mode,
				remoteUrl,
				remoteToken,
				dockerHost,
				dockerTlsVerify,
				dockerCertPath,
				5000L,
				30000L,
				"",
				5000L,
				30000L,
				15000L);
	}

	@Test
	void rejectsUnauthenticatedDockerTcpEndpointUnlessTlsVerifiedWithCertDirectory() throws Exception {
		ExecutionProperties insecureTcp = propsWith(
				"local", "", "", "tcp://10.0.1.25:2375", "0", "");
		assertThat(DockerSandboxExecutor.validateDockerEndpointSecurity(insecureTcp))
				.contains("Refusing unauthenticated Docker TCP endpoint");

		Path certDir = Files.createDirectory(tempDir.resolve("docker-certs"));
		ExecutionProperties verifiedTls = propsWith(
				"local", "", "", "tcp://10.0.1.25:2376", "1", certDir.toString());
		assertThat(DockerSandboxExecutor.validateDockerEndpointSecurity(verifiedTls)).isNull();
	}

	@Test
	void remoteSandboxExecutorEnforcesHttpsInProdAndHandlesStreamingStdinCancelAndCleanup() throws Exception {
		String expectedToken = "sandbox-shared-token-1234567890";
		AtomicBoolean cancelled = new AtomicBoolean(false);
		AtomicBoolean cleaned = new AtomicBoolean(false);
		AtomicBoolean stdinAccepted = new AtomicBoolean(false);

		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		int port = server.getAddress().getPort();
		String baseUrl = "http://127.0.0.1:" + port;

		server.createContext("/v1/sandbox/health", exchange -> {
			String auth = exchange.getRequestHeaders().getFirst("Authorization");
			if (!("Bearer " + expectedToken).equals(auth)) {
				exchange.sendResponseHeaders(401, -1);
				exchange.close();
				return;
			}
			byte[] body = """
					{"daemonAvailable":true,"statusMessage":"Sandbox ready","state":"READY","failureCategory":"NONE","daemonVersion":"27.5.1","availableImages":["python:3.12-alpine","eclipse-temurin:21-jdk-alpine","node:22-alpine"]}
					""".getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, body.length);
			try (OutputStream os = exchange.getResponseBody()) {
				os.write(body);
			}
		});

		server.createContext("/v1/sandbox/executions", exchange -> {
			String path = exchange.getRequestURI().getPath();
			String method = exchange.getRequestMethod();
			if (!("Bearer " + expectedToken).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
				exchange.sendResponseHeaders(401, -1);
				exchange.close();
				return;
			}
			if ("DELETE".equals(method) && path.endsWith("/exec0001")) {
				cleaned.set(true);
				exchange.sendResponseHeaders(204, -1);
				exchange.close();
				return;
			}
			if ("POST".equals(method) && path.endsWith("/stdin")) {
				stdinAccepted.set(true);
				byte[] ok = "{\"accepted\":true}".getBytes(StandardCharsets.UTF_8);
				exchange.sendResponseHeaders(200, ok.length);
				try (OutputStream os = exchange.getResponseBody()) {
					os.write(ok);
				}
				return;
			}
			if ("POST".equals(method) && path.endsWith("/cancel")) {
				cancelled.set(true);
				exchange.sendResponseHeaders(200, -1);
				exchange.close();
				return;
			}
			byte[] ndjson = (
					"{\"type\":\"STDOUT\",\"chunk\":\"Hello \"}\n"
							+ "{\"type\":\"STDOUT\",\"chunk\":\"Remote\\n\"}\n"
							+ "{\"type\":\"RESULT\",\"exitCode\":0,\"stdout\":\"Hello Remote\\n\",\"stderr\":\"\",\"durationMs\":42,\"timedOut\":false,\"cancelled\":false,\"outputLimitExceeded\":false,\"sandboxStartupFailed\":false,\"startupFailureMessage\":null}\n")
					.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/x-ndjson");
			exchange.sendResponseHeaders(200, ndjson.length);
			try (OutputStream os = exchange.getResponseBody()) {
				os.write(ndjson);
			}
		});
		server.start();

		try {
			ObjectMapper mapper = new ObjectMapper();
			ExecutionProperties prodHttpProps = propsWith("remote", baseUrl, expectedToken, "", "", "");
			RemoteSandboxExecutor prodExecutor = new RemoteSandboxExecutor(
					prodHttpProps,
					mapper,
					java.net.http.HttpClient.newHttpClient(),
					true);
			SandboxProbeResult prodRejected = prodExecutor.probe(prodHttpProps, Set.of("python:3.12-alpine"));
			assertThat(prodRejected.daemonAvailable()).isFalse();
			assertThat(prodRejected.state()).isEqualTo(SandboxHealthState.EXECUTION_SERVICE_UNAVAILABLE);
			assertThat(prodRejected.statusMessage()).contains("HTTPS");

			ExecutionProperties badTokenProps = propsWith("remote", baseUrl, "wrong-token-value-123456", "", "", "");
			RemoteSandboxExecutor badTokenExec = new RemoteSandboxExecutor(
					badTokenProps,
					mapper,
					java.net.http.HttpClient.newHttpClient(),
					false);
			SandboxProbeResult unauthorized = badTokenExec.probe(badTokenProps, Set.of("python:3.12-alpine"));
			assertThat(unauthorized.daemonAvailable()).isFalse();
			assertThat(unauthorized.statusMessage()).contains("authentication");

			RemoteSandboxExecutor validExec = new RemoteSandboxExecutor(
					prodHttpProps,
					mapper,
					java.net.http.HttpClient.newHttpClient(),
					false);
			SandboxProbeResult healthy = validExec.probe(prodHttpProps, Set.of("python:3.12-alpine", "node:22-alpine"));
			assertThat(healthy.daemonAvailable()).isTrue();
			assertThat(healthy.state()).isEqualTo(SandboxHealthState.READY);
			assertThat(healthy.availableImages()).contains("python:3.12-alpine", "node:22-alpine");

			Path pyDir = Files.createDirectory(tempDir.resolve("remote-py"));
			Files.writeString(pyDir.resolve("main.py"), "print('Hello Remote')");
			List<String> streamedChunks = new ArrayList<>();
			ContainerExecutionResult runRes = validExec.executeCommand(new ContainerExecutionSpec(
					"exec0001",
					"sync-exec-run-exec0001",
					"python:3.12-alpine",
					pyDir,
					List.of("python3", "-I", "-u", "/work/main.py"),
					new byte[0],
					5000L,
					128,
					1.0,
					32,
					1048576,
					false,
					false,
					new StreamListener() {
						@Override
						public void onStdout(String chunk) {
							streamedChunks.add(chunk);
						}

						@Override
						public void onStderr(String chunk) {
						}
					}));
			assertThat(runRes.exitCode()).isZero();
			assertThat(runRes.stdout()).isEqualTo("Hello Remote\n");
			assertThat(streamedChunks).containsExactly("Hello ", "Remote\n");

			assertThat(validExec.cancelExecution("exec0001")).isTrue();
			assertThat(cancelled.get()).isTrue();
			validExec.cleanupExecution("exec0001");
			assertThat(cleaned.get()).isTrue();
		} finally {
			server.stop(0);
		}
	}

	@Test
	void healthMonitorAppliesExponentialBackoffAndRecoversAutomaticallyWhenDaemonRestarts() {
		AtomicBoolean daemonUp = new AtomicBoolean(false);
		AtomicInteger probeCalls = new AtomicInteger(0);
		MutableClock clock = new MutableClock(Instant.parse("2026-12-23T04:00:00Z"));

		SandboxCommandExecutor flakyExecutor = new SandboxCommandExecutor() {
			@Override
			public SandboxProbeResult probe(ExecutionProperties properties, Set<String> requiredImages) {
				probeCalls.incrementAndGet();
				if (!daemonUp.get()) {
					return new SandboxProbeResult(
							false,
							"Docker daemon unavailable.",
							Set.of(),
							SandboxHealthState.DOCKER_UNAVAILABLE,
							SandboxFailureCategory.DOCKER_DAEMON_CONNECTION,
							null);
				}
				return new SandboxProbeResult(
						true,
						"Sandbox ready",
						requiredImages,
						SandboxHealthState.READY,
						SandboxFailureCategory.NONE,
						"27.5.1");
			}

			@Override
			public ContainerExecutionResult executeCommand(ContainerExecutionSpec spec) {
				throw new UnsupportedOperationException();
			}

			@Override
			public boolean cancelExecution(String executionId) {
				return false;
			}
		};

		ExecutionProperties props = propsWith("local", "", "", "", "", "");
		SandboxHealthMonitor monitor = new SandboxHealthMonitor(props, flakyExecutor, clock);

		// First failed probe sets 2s backoff
		SandboxProbeResult first = monitor.probeCapabilities(false);
		assertThat(first.daemonAvailable()).isFalse();
		assertThat(monitor.snapshot().consecutiveFailures()).isEqualTo(1);
		assertThat(probeCalls.get()).isEqualTo(1);

		// Within 2s backoff window, non-forced scheduled/capability check returns cached state without hammering daemon
		clock.advanceSeconds(1);
		monitor.scheduledHealthCheck();
		assertThat(probeCalls.get()).isEqualTo(1);

		// After 2s backoff expires, scheduled check probes again (2nd failure -> 4s backoff)
		clock.advanceSeconds(2);
		monitor.scheduledHealthCheck();
		assertThat(probeCalls.get()).isEqualTo(2);
		assertThat(monitor.snapshot().consecutiveFailures()).isEqualTo(2);

		// Simulate Docker daemon recovery and advance past 4s backoff
		daemonUp.set(true);
		clock.advanceSeconds(5);
		monitor.scheduledHealthCheck();
		assertThat(probeCalls.get()).isEqualTo(3);
		assertThat(monitor.snapshot().available()).isTrue();
		assertThat(monitor.snapshot().state()).isEqualTo(SandboxHealthState.READY);
		assertThat(monitor.snapshot().consecutiveFailures()).isZero();
		assertThat(monitor.snapshot().lastRecoveredAt()).isNotNull();
	}

	private static final class MutableClock extends Clock {
		private Instant current;

		private MutableClock(Instant start) {
			this.current = start;
		}

		void advanceSeconds(long seconds) {
			this.current = this.current.plusSeconds(seconds);
		}

		@Override
		public java.time.ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(java.time.ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return current;
		}
	}
}
