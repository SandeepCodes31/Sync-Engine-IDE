package com.syncengine.execution.service;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.config.OnlineCompilerProperties;
import com.syncengine.execution.dto.ExecutionCapabilitiesResponse;
import com.syncengine.execution.dto.ExecutionCapabilitiesResponse.ExecutionLimitsDto;
import com.syncengine.execution.dto.ExecutionCapabilitiesResponse.LanguageCapabilityDto;
import com.syncengine.execution.dto.ExecutionHistoryItemResponse;
import com.syncengine.execution.dto.ExecutionResponse;
import com.syncengine.execution.dto.ExecutionStatusResponse;
import com.syncengine.execution.dto.ExecutionStreamEvent;
import com.syncengine.execution.dto.SubmitExecutionRequest;
import com.syncengine.execution.exception.ExecutionProviderException;
import com.syncengine.execution.exception.ExecutionQueueFullException;
import com.syncengine.execution.exception.ExecutionUnavailableException;
import com.syncengine.execution.model.ExecutionLanguage;
import com.syncengine.execution.model.ExecutionStatus;
import com.syncengine.execution.service.ExecutionProvider.ProviderExecutionRequest;
import com.syncengine.execution.service.ExecutionProvider.ProviderExecutionResult;
import com.syncengine.execution.service.ExecutionProvider.ProviderStatus;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.service.WorkspaceAuthorizationService;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Orchestrates request validation, workspace permission verification, rate/concurrency limits,
 * and execution delegation via {@link ExecutionProvider} without mutating collaborative document
 * or revision state.
 */
@Service
public class CodeExecutionService {

	private static final Logger log = LoggerFactory.getLogger(CodeExecutionService.class);
	private static final Duration JOB_RETENTION = Duration.ofMinutes(15);
	private static final int MAX_TRACKED_RATE_USERS = 10_000;

	private final ExecutionProperties properties;
	private final OnlineCompilerProperties compilerProperties;
	private final ExecutionProvider executionProvider;
	private final WorkspaceAuthorizationService authorizationService;
	private final WorkspaceFileRepository workspaceFileRepository;
	private final Clock clock;
	private final ThreadPoolExecutor executionPool;
	private final ConcurrentHashMap<String, ExecutionJob> jobs = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, Deque<Instant>> submissionTimestampsByUser =
			new ConcurrentHashMap<>();
	private ObjectProvider<SyncPerformanceMetrics> metricsProvider;
	private ObjectProvider<SimpMessagingTemplate> messagingTemplateProvider;

	@Autowired
	public CodeExecutionService(
			ExecutionProperties properties,
			OnlineCompilerProperties compilerProperties,
			ExecutionProvider executionProvider,
			WorkspaceAuthorizationService authorizationService,
			WorkspaceFileRepository workspaceFileRepository,
			Clock clock) {
		this.properties = properties;
		this.compilerProperties = compilerProperties;
		this.executionProvider = executionProvider;
		this.authorizationService = authorizationService;
		this.workspaceFileRepository = workspaceFileRepository;
		this.clock = clock;
		this.executionPool = new ThreadPoolExecutor(
				properties.maxConcurrentExecutions(),
				properties.maxConcurrentExecutions(),
				60L,
				TimeUnit.SECONDS,
				new LinkedBlockingQueue<>(properties.maxQueuedExecutions()),
				Thread.ofPlatform().name("exec-worker-", 0).factory());
	}

	public ExecutionCapabilitiesResponse getCapabilities(boolean forceRefresh) {
		ProviderStatus status = executionProvider.checkHealth(forceRefresh);
		List<LanguageCapabilityDto> languageDtos = Arrays.stream(ExecutionLanguage.values())
				.map(lang -> {
					boolean langReady = status.available()
							&& (status.availableLanguageIds().isEmpty()
									|| status.availableLanguageIds().contains(lang.id()));
					String reason = langReady
							? null
							: (!status.available()
									? status.message()
									: lang.displayName() + " runtime is currently unavailable from provider.");
					return new LanguageCapabilityDto(
							lang.id(),
							lang.displayName(),
							lang.fileExtension(),
							lang.isCompilationRequired(),
							lang.isStdinSupported(),
							langReady,
							Math.min(lang.defaultMemoryMb(), compilerProperties.memoryLimitMb()),
							reason);
				})
				.toList();

		boolean anyAvailable = status.available()
				&& languageDtos.stream().anyMatch(LanguageCapabilityDto::available);

		long execTimeoutMs = compilerProperties.timeLimitSeconds() * 1000L;
		ExecutionLimitsDto limits = new ExecutionLimitsDto(
				execTimeoutMs,
				execTimeoutMs,
				properties.maxSourceBytes(),
				properties.maxStdinBytes(),
				properties.maxOutputBytes(),
				compilerProperties.memoryLimitMb());

		return new ExecutionCapabilitiesResponse(
				anyAvailable,
				status.message(),
				limits,
				languageDtos,
				anyAvailable ? "READY" : status.state(),
				status.interactiveStdinSupported(),
				executionProvider.providerId());
	}

	public ExecutionResponse submitExecution(SubmitExecutionRequest request, String userId) {
		return submitExecution(request, userId, userId, userId);
	}

	public ExecutionResponse submitExecution(
			SubmitExecutionRequest request,
			String userId,
			String ownerPrincipalName,
			String actorUsername) {
		authorizationService.requireWorkspaceMember(request.workspaceId(), userId);

		if (request.fileId() != null && !request.fileId().isBlank()) {
			workspaceFileRepository.findByIdAndWorkspaceId(request.fileId(), request.workspaceId())
					.orElseThrow(() -> new ResourceNotFoundException(
							"Document was not found in the specified workspace"));
		}

		ExecutionLanguage language = ExecutionLanguage.fromId(request.language())
				.orElseThrow(() -> new IllegalArgumentException(
						"Unsupported execution language: " + request.language()));

		String sourceCode = request.sourceCode();
		if (sourceCode == null || sourceCode.isBlank()) {
			throw new IllegalArgumentException("Source code cannot be empty");
		}
		byte[] sourceBytes = sourceCode.getBytes(StandardCharsets.UTF_8);
		if (sourceBytes.length > properties.maxSourceBytes()) {
			throw new IllegalArgumentException(
					"Source code exceeds maximum allowed size of " + properties.maxSourceBytes() + " bytes");
		}

		String stdin = request.stdin() != null ? request.stdin() : "";
		byte[] stdinBytes = stdin.getBytes(StandardCharsets.UTF_8);
		if (stdinBytes.length > properties.maxStdinBytes()) {
			throw new IllegalArgumentException(
					"Standard input exceeds maximum allowed size of " + properties.maxStdinBytes() + " bytes");
		}

		ProviderStatus status = executionProvider.checkHealth(false);
		if (!status.available()) {
			throw new ExecutionUnavailableException(status.message());
		}
		if (!status.availableLanguageIds().isEmpty()
				&& !status.availableLanguageIds().contains(language.id())) {
			throw new ExecutionUnavailableException(
					language.displayName() + " runtime is currently unavailable from execution provider.");
		}

		String safeFileName = sanitizeFileName(request.fileName());

		enforceUserQuotasAndRecordSubmission(userId);

		String executionId = UUID.randomUUID().toString().replace("-", "");
		Instant now = clock.instant();
		ExecutionJob job = new ExecutionJob(
				executionId,
				userId,
				ownerPrincipalName != null ? ownerPrincipalName : userId,
				actorUsername != null ? actorUsername : userId,
				request.workspaceId(),
				request.fileId(),
				safeFileName,
				language,
				sourceCode,
				stdin,
				request.isCompileOnly(),
				now);
		jobs.put(executionId, job);
		emitWorkspaceExecutionEvent(job, "EXECUTION_STARTED", now);

		try {
			SyncPerformanceMetrics metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
			if (metrics != null) {
				metrics.incrementExecutionQueueDepth();
			}
			Future<?> future = executionPool.submit(() -> runExecutionJob(job));
			job.setFuture(future);
		} catch (RejectedExecutionException ex) {
			SyncPerformanceMetrics metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
			if (metrics != null) {
				metrics.decrementExecutionQueueDepth();
			}
			jobs.remove(executionId);
			throw new ExecutionQueueFullException(
					"Execution queue is at full capacity. Please retry in a few seconds.");
		}

		return job.toResponse();
	}

	@Autowired(required = false)
	public void setSyncPerformanceMetricsProvider(ObjectProvider<SyncPerformanceMetrics> provider) {
		this.metricsProvider = provider;
	}

	@Autowired(required = false)
	public void setMessagingTemplateProvider(ObjectProvider<SimpMessagingTemplate> provider) {
		this.messagingTemplateProvider = provider;
	}

	public boolean sendInteractiveStdin(
			String executionId,
			String userId,
			String input,
			boolean eof) {
		ExecutionJob job = requireOwnedJob(executionId, userId);
		if (job.isTerminal()) {
			return false;
		}
		ProviderStatus status = executionProvider.checkHealth(false);
		if (!status.interactiveStdinSupported()) {
			throw new IllegalArgumentException(
					"Interactive mid-run stdin is not supported by the current execution provider. "
							+ "Enter program input before clicking Run.");
		}
		return false;
	}

	public List<ExecutionHistoryItemResponse> listWorkspaceExecutionHistory(String workspaceId, String userId) {
		authorizationService.requireWorkspaceMember(workspaceId, userId);
		return jobs.values().stream()
				.filter(job -> workspaceId.equals(job.workspaceId()))
				.sorted(Comparator.comparing(ExecutionJob::createdAt).reversed())
				.limit(30)
				.map(ExecutionJob::toHistoryItem)
				.toList();
	}

	public ExecutionResponse getExecution(String executionId, String userId) {
		ExecutionJob job = requireOwnedJob(executionId, userId);
		return job.toResponse();
	}

	public ExecutionStatusResponse getExecutionStatus(String executionId, String userId) {
		ExecutionJob job = requireOwnedJob(executionId, userId);
		return job.toStatusResponse();
	}

	public ExecutionResponse cancelExecution(String executionId, String userId) {
		ExecutionJob job = requireOwnedJob(executionId, userId);
		job.requestCancel();
		Future<?> future = job.getFuture();
		if (future != null && !future.isDone()) {
			future.cancel(true);
		}
		Instant now = clock.instant();
		job.markCancelledIfActive(now);
		emitStreamEvent(job, "COMPLETE", null, now);
		emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", now);
		return job.toResponse();
	}

	@Scheduled(fixedDelay = 120_000L)
	public void evictExpiredJobs() {
		Instant cutoff = clock.instant().minus(JOB_RETENTION);
		jobs.entrySet().removeIf(entry -> {
			ExecutionJob job = entry.getValue();
			return job.isTerminal() && job.updatedAt().isBefore(cutoff);
		});
	}

	@PreDestroy
	public void shutdownExecutorPool() {
		executionPool.shutdownNow();
	}

	private ExecutionJob requireOwnedJob(String executionId, String userId) {
		if (executionId == null || !executionId.matches("^[a-fA-F0-9]{32}$")) {
			throw new IllegalArgumentException("Invalid execution ID format");
		}
		ExecutionJob job = jobs.get(executionId);
		if (job == null) {
			throw new ResourceNotFoundException("Execution job not found: " + executionId);
		}
		if (!job.ownerUserId().equals(userId)) {
			log.warn("Rejected unauthorized execution access user={} owner={} executionId={}",
					userId, job.ownerUserId(), executionId);
			throw new AccessDeniedException("You do not have permission to access this execution");
		}
		return job;
	}

	private void enforceUserQuotasAndRecordSubmission(String userId) {
		long activeForUser = jobs.values().stream()
				.filter(job -> job.ownerUserId().equals(userId) && !job.isTerminal())
				.count();
		if (activeForUser >= properties.maxPendingPerUser()) {
			throw new ExecutionQueueFullException(
					"Too many active executions for your account. Wait for current jobs to finish or cancel one.");
		}

		Instant now = clock.instant();
		Instant windowStart = now.minusSeconds(properties.rateLimitWindowSeconds());
		if (submissionTimestampsByUser.size() >= MAX_TRACKED_RATE_USERS) {
			submissionTimestampsByUser.entrySet().removeIf(entry -> {
				synchronized (entry.getValue()) {
					while (!entry.getValue().isEmpty() && entry.getValue().peekFirst().isBefore(windowStart)) {
						entry.getValue().pollFirst();
					}
					return entry.getValue().isEmpty();
				}
			});
		}
		Deque<Instant> timestamps = submissionTimestampsByUser.computeIfAbsent(userId, ignored -> new ArrayDeque<>());
		synchronized (timestamps) {
			while (!timestamps.isEmpty() && timestamps.peekFirst().isBefore(windowStart)) {
				timestamps.pollFirst();
			}
			if (timestamps.size() >= properties.maxSubmissionsPerWindow()) {
				log.warn("Execution rate limit exceeded user={}", userId);
				throw new ExecutionQueueFullException(
						"Execution rate limit exceeded. Please wait before submitting again.");
			}
			timestamps.addLast(now);
		}
	}

	private void runExecutionJob(ExecutionJob job) {
		long startedNanos = System.nanoTime();
		try {
			if (job.isCancelRequested()) {
				Instant now = clock.instant();
				job.markCancelledIfActive(now);
				emitStreamEvent(job, "COMPLETE", null, now);
				emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", now);
				return;
			}

			job.transitionTo(
					job.language().isCompilationRequired() ? ExecutionStatus.COMPILING : ExecutionStatus.RUNNING,
					clock.instant());
			emitStreamEvent(job, "STATUS", null, clock.instant());

			int memLimit = Math.min(job.language().defaultMemoryMb(), compilerProperties.memoryLimitMb());
			ProviderExecutionResult result = executionProvider.execute(new ProviderExecutionRequest(
					job.executionId(),
					job.language(),
					job.language().onlineCompilerId(),
					job.sourceCode(),
					job.stdin(),
					compilerProperties.timeLimitSeconds(),
					memLimit,
					job.compileOnly()));

			Instant finishedAt = clock.instant();
			if (job.isCancelRequested()) {
				job.markCancelledIfActive(finishedAt);
				emitStreamEvent(job, "COMPLETE", null, finishedAt);
				emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", finishedAt);
				return;
			}

			if (result.stdout() != null && !result.stdout().isEmpty()) {
				emitStreamEvent(job, "STDOUT", result.stdout(), finishedAt);
			}
			if (result.stderr() != null && !result.stderr().isEmpty()) {
				emitStreamEvent(job, "STDERR", result.stderr(), finishedAt);
			}

			long durationMs = result.executionTimeMs() > 0 ? result.executionTimeMs() : elapsedMs(startedNanos);
			job.completeWith(
					result.status(),
					result.stdout(),
					result.stderr(),
					result.compileOutput(),
					result.exitCode(),
					durationMs,
					result.timedOut(),
					result.outputTruncated(),
					result.errorMessage(),
					finishedAt);

			emitStreamEvent(job, "COMPLETE", null, finishedAt);
			emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", finishedAt);

			if (result.status() == ExecutionStatus.COMPLETED) {
				SyncPerformanceMetrics m = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
				if (m != null) {
					m.recordExecutionCompleted(durationMs);
				}
			}
		} catch (ExecutionProviderException ex) {
			log.warn("Execution provider failure for job {}: {}", job.executionId(), ex.getMessage());
			Instant now = clock.instant();
			if (job.isCancelRequested()) {
				job.markCancelledIfActive(now);
			} else {
				boolean timedOut = ex.suggestedStatus() == org.springframework.http.HttpStatus.GATEWAY_TIMEOUT;
				job.completeWith(
						timedOut ? ExecutionStatus.TIMEOUT : ExecutionStatus.FAILED,
						"",
						"",
						"",
						-1,
						elapsedMs(startedNanos),
						timedOut,
						false,
						ex.getMessage(),
						now);
			}
			emitStreamEvent(job, "COMPLETE", null, now);
			emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", now);
		} catch (Exception ex) {
			log.error("Unexpected execution orchestration error for job {}: {}", job.executionId(), ex.getMessage());
			Instant now = clock.instant();
			if (job.isCancelRequested()) {
				job.markCancelledIfActive(now);
			} else {
				job.completeWith(
						ExecutionStatus.FAILED,
						"",
						"",
						"",
						-1,
						elapsedMs(startedNanos),
						false,
						false,
						"Execution failed cleanly in backend orchestration.",
						now);
			}
			emitStreamEvent(job, "COMPLETE", null, now);
			emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", now);
		} finally {
			SyncPerformanceMetrics m = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
			if (m != null) {
				m.decrementExecutionQueueDepth();
			}
		}
	}

	private static String sanitizeFileName(String rawFileName) {
		if (rawFileName == null || rawFileName.isBlank()) {
			return null;
		}
		String trimmed = rawFileName.trim();
		if (trimmed.contains("\u0000") || trimmed.contains("..") || trimmed.contains("/") || trimmed.contains("\\")) {
			throw new IllegalArgumentException("Invalid file name");
		}
		return trimmed.length() > 120 ? trimmed.substring(0, 120) : trimmed;
	}

	private static long elapsedMs(long startedNanos) {
		return Math.max(0L, (System.nanoTime() - startedNanos) / 1_000_000L);
	}

	private void emitStreamEvent(ExecutionJob job, String type, String chunk, Instant timestamp) {
		if (messagingTemplateProvider == null) {
			return;
		}
		messagingTemplateProvider.ifAvailable(template -> {
			ExecutionResponse snapshot = job.toResponse();
			ExecutionStreamEvent event = new ExecutionStreamEvent(
					snapshot.executionId(),
					snapshot.workspaceId(),
					snapshot.fileId(),
					type,
					snapshot.status(),
					chunk,
					snapshot.exitCode(),
					snapshot.executionTimeMs(),
					snapshot.timedOut(),
					snapshot.outputTruncated(),
					snapshot.errorMessage(),
					timestamp);
			try {
				template.convertAndSendToUser(job.ownerPrincipalName(), "/queue/executions", event);
			} catch (Exception ex) {
				log.debug("Failed to push execution stream event for {}: {}", job.executionId(), ex.getMessage());
			}
		});
	}

	private void emitWorkspaceExecutionEvent(ExecutionJob job, String eventType, Instant timestamp) {
		if (messagingTemplateProvider == null || job.workspaceId() == null) {
			return;
		}
		messagingTemplateProvider.ifAvailable(template -> {
			ExecutionHistoryItemResponse summary = job.toHistoryItem();
			Map<String, Object> payload = new LinkedHashMap<>();
			payload.put("eventType", eventType);
			payload.put("executionId", summary.executionId());
			payload.put("workspaceId", summary.workspaceId());
			payload.put("fileId", summary.fileId());
			payload.put("fileName", summary.fileName());
			payload.put("language", summary.language());
			payload.put("status", summary.status().name());
			payload.put("exitCode", summary.exitCode());
			payload.put("executionTimeMs", summary.executionTimeMs());
			payload.put("actorId", job.ownerUserId());
			payload.put("actorUsername", summary.actorUsername());
			payload.put("timestamp", timestamp);
			try {
				template.convertAndSend("/topic/workspaces/" + job.workspaceId() + "/events", (Object) payload);
			} catch (Exception ex) {
				log.debug("Failed to broadcast workspace execution event for {}: {}",
						job.executionId(), ex.getMessage());
			}
		});
	}

	private static final class ExecutionJob {
		private final String executionId;
		private final String ownerUserId;
		private final String ownerPrincipalName;
		private final String actorUsername;
		private final String workspaceId;
		private final String fileId;
		private final String fileName;
		private final ExecutionLanguage language;
		private final String sourceCode;
		private final String stdin;
		private final boolean compileOnly;
		private final Instant createdAt;

		private volatile ExecutionStatus status = ExecutionStatus.QUEUED;
		private volatile String stdout = "";
		private volatile String stderr = "";
		private volatile String compileOutput = "";
		private volatile Integer exitCode;
		private volatile long executionTimeMs;
		private volatile boolean timedOut;
		private volatile boolean outputTruncated;
		private volatile String errorMessage;
		private volatile Instant updatedAt;
		private volatile Instant completedAt;
		private volatile boolean cancelRequested;
		private volatile Future<?> future;

		ExecutionJob(
				String executionId,
				String ownerUserId,
				String ownerPrincipalName,
				String actorUsername,
				String workspaceId,
				String fileId,
				String fileName,
				ExecutionLanguage language,
				String sourceCode,
				String stdin,
				boolean compileOnly,
				Instant createdAt) {
			this.executionId = executionId;
			this.ownerUserId = ownerUserId;
			this.ownerPrincipalName = ownerPrincipalName;
			this.actorUsername = actorUsername;
			this.workspaceId = workspaceId;
			this.fileId = fileId;
			this.fileName = fileName;
			this.language = language;
			this.sourceCode = sourceCode;
			this.stdin = stdin;
			this.compileOnly = compileOnly;
			this.createdAt = createdAt;
			this.updatedAt = createdAt;
		}

		boolean compileOnly() {
			return compileOnly;
		}

		synchronized void transitionTo(ExecutionStatus next, Instant timestamp) {
			if (this.status.isTerminal()) {
				return;
			}
			this.status = next;
			this.updatedAt = timestamp;
		}

		synchronized void markCancelledIfActive(Instant timestamp) {
			if (this.status.isTerminal()) {
				return;
			}
			this.status = ExecutionStatus.CANCELLED;
			this.errorMessage = "Execution cancelled by user.";
			this.updatedAt = timestamp;
			this.completedAt = timestamp;
		}

		synchronized void completeWith(
				ExecutionStatus terminalStatus,
				String stdout,
				String stderr,
				String compileOutput,
				Integer exitCode,
				long executionTimeMs,
				boolean timedOut,
				boolean outputTruncated,
				String errorMessage,
				Instant completedAt) {
			if (this.status.isTerminal()) {
				return;
			}
			this.status = terminalStatus;
			this.stdout = stdout != null ? stdout : "";
			this.stderr = stderr != null ? stderr : "";
			this.compileOutput = compileOutput != null ? compileOutput : "";
			this.exitCode = exitCode;
			this.executionTimeMs = executionTimeMs;
			this.timedOut = timedOut;
			this.outputTruncated = outputTruncated;
			this.errorMessage = errorMessage;
			this.updatedAt = completedAt;
			this.completedAt = completedAt;
		}

		synchronized ExecutionResponse toResponse() {
			return new ExecutionResponse(
					executionId,
					workspaceId,
					fileId,
					status,
					language.id(),
					stdout,
					stderr,
					compileOutput,
					exitCode,
					executionTimeMs,
					timedOut,
					outputTruncated,
					errorMessage,
					createdAt,
					completedAt);
		}

		synchronized ExecutionStatusResponse toStatusResponse() {
			return new ExecutionStatusResponse(
					executionId,
					status,
					language.id(),
					executionTimeMs,
					timedOut,
					status.isTerminal(),
					updatedAt);
		}

		synchronized ExecutionHistoryItemResponse toHistoryItem() {
			return new ExecutionHistoryItemResponse(
					executionId,
					workspaceId,
					fileId,
					fileName,
					language.id(),
					status,
					exitCode,
					executionTimeMs,
					actorUsername,
					createdAt,
					completedAt);
		}

		String executionId() {
			return executionId;
		}

		String ownerUserId() {
			return ownerUserId;
		}

		String ownerPrincipalName() {
			return ownerPrincipalName;
		}

		String workspaceId() {
			return workspaceId;
		}

		ExecutionLanguage language() {
			return language;
		}

		String sourceCode() {
			return sourceCode;
		}

		String stdin() {
			return stdin;
		}

		Instant createdAt() {
			return createdAt;
		}

		boolean isTerminal() {
			return status.isTerminal();
		}

		Instant updatedAt() {
			return updatedAt;
		}

		void requestCancel() {
			this.cancelRequested = true;
		}

		boolean isCancelRequested() {
			return cancelRequested;
		}

		void setFuture(Future<?> future) {
			this.future = future;
		}

		Future<?> getFuture() {
			return future;
		}
	}
}
