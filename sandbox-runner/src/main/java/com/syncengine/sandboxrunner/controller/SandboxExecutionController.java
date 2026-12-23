package com.syncengine.sandboxrunner.controller;

import com.syncengine.sandboxrunner.service.DockerRunnerService;
import com.syncengine.sandboxrunner.service.DockerRunnerService.ExecuteCommandRequest;
import com.syncengine.sandboxrunner.service.DockerRunnerService.ExecutionOutcome;
import com.syncengine.sandboxrunner.service.DockerRunnerService.SandboxHealthReport;
import com.syncengine.sandboxrunner.service.DockerRunnerService.StreamConsumer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/v1/sandbox")
public class SandboxExecutionController {

	private final DockerRunnerService dockerRunnerService;
	private final ObjectMapper objectMapper;

	public SandboxExecutionController(
			DockerRunnerService dockerRunnerService,
			ObjectMapper objectMapper) {
		this.dockerRunnerService = dockerRunnerService;
		this.objectMapper = objectMapper;
	}

	public record StdinForwardRequest(String stdinBase64, boolean eof) {
	}

	@GetMapping("/health")
	public ResponseEntity<SandboxHealthReport> getHealth(
			@RequestParam(required = false) String images) {
		Set<String> requested = (images == null || images.isBlank())
				? Set.of()
				: Arrays.stream(images.split(","))
						.map(String::trim)
						.filter(s -> !s.isBlank())
						.collect(Collectors.toSet());
		return ResponseEntity.ok(dockerRunnerService.probeHealth(requested));
	}

	@PostMapping(value = "/executions", produces = "application/x-ndjson")
	public ResponseEntity<StreamingResponseBody> executeCommand(@RequestBody ExecuteCommandRequest request) {
		StreamingResponseBody body = outputStream -> {
			Object writeLock = new Object();
			StreamConsumer consumer = new StreamConsumer() {
				@Override
				public void onStdout(String chunk) {
					writeNdjsonLine(outputStream, writeLock, Map.of("type", "STDOUT", "chunk", chunk));
				}

				@Override
				public void onStderr(String chunk) {
					writeNdjsonLine(outputStream, writeLock, Map.of("type", "STDERR", "chunk", chunk));
				}
			};
			try {
				ExecutionOutcome outcome = dockerRunnerService.execute(request, consumer);
				Map<String, Object> resultEvent = new LinkedHashMap<>();
				resultEvent.put("type", "RESULT");
				resultEvent.put("exitCode", outcome.exitCode());
				resultEvent.put("stdout", outcome.stdout());
				resultEvent.put("stderr", outcome.stderr());
				resultEvent.put("durationMs", outcome.durationMs());
				resultEvent.put("timedOut", outcome.timedOut());
				resultEvent.put("cancelled", outcome.cancelled());
				resultEvent.put("outputLimitExceeded", outcome.outputLimitExceeded());
				resultEvent.put("sandboxStartupFailed", outcome.sandboxStartupFailed());
				resultEvent.put("startupFailureMessage", outcome.startupFailureMessage());
				writeNdjsonLine(outputStream, writeLock, resultEvent);
			} catch (IllegalArgumentException ex) {
				writeNdjsonLine(outputStream, writeLock, Map.of(
						"type", "ERROR",
						"message", ex.getMessage() != null ? ex.getMessage() : "Invalid sandbox request"));
			}
		};
		return ResponseEntity.ok()
				.contentType(MediaType.parseMediaType("application/x-ndjson"))
				.body(body);
	}

	@PostMapping("/{executionId}/stdin")
	public ResponseEntity<Map<String, Boolean>> writeStdin(
			@PathVariable String executionId,
			@RequestBody StdinForwardRequest request) {
		byte[] bytes = (request != null && request.stdinBase64() != null && !request.stdinBase64().isEmpty())
				? Base64.getDecoder().decode(request.stdinBase64())
				: new byte[0];
		boolean accepted = dockerRunnerService.writeStdin(
				executionId, bytes, request != null && request.eof());
		return ResponseEntity.ok(Map.of("accepted", accepted));
	}

	@PostMapping("/executions/{executionId}/stdin")
	public ResponseEntity<Map<String, Boolean>> writeExecutionStdin(
			@PathVariable String executionId,
			@RequestBody StdinForwardRequest request) {
		return writeStdin(executionId, request);
	}

	@PostMapping("/executions/{executionId}/cancel")
	public ResponseEntity<Map<String, Boolean>> cancelExecution(@PathVariable String executionId) {
		boolean cancelled = dockerRunnerService.cancelExecution(executionId);
		return ResponseEntity.ok(Map.of("cancelled", cancelled));
	}

	@DeleteMapping("/executions/{executionId}")
	public ResponseEntity<Void> cleanupExecution(@PathVariable String executionId) {
		dockerRunnerService.cleanupWorkspace(executionId);
		return ResponseEntity.noContent().build();
	}

	private void writeNdjsonLine(
			java.io.OutputStream outputStream,
			Object lock,
			Map<String, Object> payload) {
		synchronized (lock) {
			try {
				byte[] bytes = (objectMapper.writeValueAsString(payload) + "\n").getBytes(StandardCharsets.UTF_8);
				outputStream.write(bytes);
				outputStream.flush();
			} catch (IOException ignored) {
				// Client stream closed
			}
		}
	}
}
