package com.syncengine.execution.service;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.execution.adapter.LanguageExecutionAdapter;
import com.syncengine.execution.adapter.LanguageExecutionAdapter.PreparedExecution;
import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.dto.ExecutionCapabilitiesResponse;
import com.syncengine.execution.dto.ExecutionCapabilitiesResponse.ExecutionLimitsDto;
import com.syncengine.execution.dto.ExecutionCapabilitiesResponse.LanguageCapabilityDto;
import com.syncengine.execution.dto.ExecutionHistoryItemResponse;
import com.syncengine.execution.dto.ExecutionResponse;
import com.syncengine.execution.dto.ExecutionStatusResponse;
import com.syncengine.execution.dto.ExecutionStreamEvent;
import com.syncengine.execution.dto.SubmitExecutionRequest;
import com.syncengine.execution.exception.ExecutionQueueFullException;
import com.syncengine.execution.exception.ExecutionUnavailableException;
import com.syncengine.execution.health.SandboxHealthMonitor;
import com.syncengine.execution.model.ExecutionLanguage;
import com.syncengine.execution.model.ExecutionStatus;
import com.syncengine.execution.sandbox.SandboxCommandExecutor;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.ContainerExecutionResult;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.ContainerExecutionSpec;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.SandboxHealthState;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.SandboxProbeResult;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.StreamListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.service.WorkspaceAuthorizationService;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Orchestrates request validation, capability probing, bounded async queuing,
 * ownership enforcement, and isolated sandboxed execution without storing code
 * permanently or mutating collaborative document/revision history.
 */
@Service
public class CodeExecutionService {

	private static final Logger log = LoggerFactory.getLogger(CodeExecutionService.class);
	private static final Duration JOB_RETENTION = Duration.ofMinutes(15);
	private static final int MAX_TRACKED_RATE_USERS = 10_000;

	private final ExecutionProperties properties;
	private final SandboxCommandExecutor sandboxExecutor;
	private final WorkspaceAuthorizationService authorizationService;
	private final WorkspaceFileRepository workspaceFileRepository;
	private final Clock clock;
	private final Map<ExecutionLanguage, LanguageExecutionAdapter> adaptersByLanguage =
			new EnumMap<>(ExecutionLanguage.class);
	private final ThreadPoolExecutor executionPool;
	private final ConcurrentHashMap<String, ExecutionJob> jobs = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<String, Deque<Instant>> submissionTimestampsByUser =
			new ConcurrentHashMap<>();
	private final AtomicReference<CachedProbe> cachedProbeRef = new AtomicReference<>();
	private ObjectProvider<SandboxHealthMonitor> healthMonitorProvider;
	private ObjectProvider<SyncPerformanceMetrics> metricsProvider;
	private ObjectProvider<SimpMessagingTemplate> messagingTemplateProvider;

	@Autowired
	public CodeExecutionService(
			ExecutionProperties properties,
			SandboxCommandExecutor sandboxExecutor,
			WorkspaceAuthorizationService authorizationService,
			WorkspaceFileRepository workspaceFileRepository,
			Clock clock,
			List<LanguageExecutionAdapter> adapters) {
		this.properties = properties;
		this.sandboxExecutor = sandboxExecutor;
		this.authorizationService = authorizationService;
		this.workspaceFileRepository = workspaceFileRepository;
		this.clock = clock;
		for (LanguageExecutionAdapter adapter : adapters) {
			this.adaptersByLanguage.put(adapter.language(), adapter);
		}
		this.executionPool = new ThreadPoolExecutor(
				properties.maxConcurrentExecutions(),
				properties.maxConcurrentExecutions(),
				60L,
				TimeUnit.SECONDS,
				new LinkedBlockingQueue<>(properties.maxQueuedExecutions()),
				Thread.ofPlatform().name("exec-worker-", 0).factory());
	}

	public ExecutionCapabilitiesResponse getCapabilities(boolean forceRefresh) {
		SandboxProbeResult probe = probeCapabilities(forceRefresh);
		List<LanguageCapabilityDto> languageDtos = Arrays.stream(ExecutionLanguage.values())
				.map(lang -> {
					LanguageExecutionAdapter adapter = adaptersByLanguage.get(lang);
					String image = lang.resolveImage(properties);
					boolean available = adapter != null
							&& probe.daemonAvailable()
							&& probe.availableImages().contains(image);
					String reason = null;
					if (!probe.daemonAvailable()) {
						reason = probe.statusMessage();
					} else if (adapter == null) {
						reason = "Execution adapter is not registered for " + lang.displayName();
					} else if (!probe.availableImages().contains(image)) {
						reason = "Sandbox image (" + image + ") is not available on this host.";
					}
					return new LanguageCapabilityDto(
							lang.id(),
							lang.displayName(),
							lang.fileExtension(),
							lang.isCompilationRequired(),
							lang.isStdinSupported(),
							available,
							lang.resolveMemoryMb(properties),
							reason);
				})
				.toList();

		boolean anyLanguageAvailable = probe.daemonAvailable()
				&& languageDtos.stream().anyMatch(LanguageCapabilityDto::available);
		ExecutionLimitsDto limits = new ExecutionLimitsDto(
				properties.defaultTimeoutMs(),
				properties.compileTimeoutMs(),
				properties.maxSourceBytes(),
				properties.maxStdinBytes(),
				properties.maxOutputBytes(),
				properties.cpus(),
				properties.pidsLimit());

		String message = !probe.daemonAvailable()
				? probe.statusMessage()
				: anyLanguageAvailable
						? probe.statusMessage()
						: "Docker daemon is reachable, but no verified language images are pulled yet.";

		String statusCode = resolvePublicSandboxStatus(probe, anyLanguageAvailable);
		return new ExecutionCapabilitiesResponse(anyLanguageAvailable, message, limits, languageDtos, statusCode);
	}

	private static String resolvePublicSandboxStatus(SandboxProbeResult probe, boolean anyLanguageAvailable) {
		if (probe.state() == SandboxHealthState.DISABLED) {
			return "DISABLED";
		}
		if (anyLanguageAvailable && probe.daemonAvailable()) {
			return "READY";
		}
		if (probe.state() != null) {
			return probe.state().name();
		}
		return "UNAVAILABLE";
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
		LanguageExecutionAdapter adapter = adaptersByLanguage.get(language);
		if (adapter == null) {
			throw new IllegalArgumentException("Unsupported execution language: " + language.id());
		}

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

		SandboxProbeResult probe = probeCapabilities(false);
		if (!probe.daemonAvailable()) {
			throw new ExecutionUnavailableException(probe.statusMessage());
		}
		String requiredImage = language.resolveImage(properties);
		if (!probe.availableImages().contains(requiredImage)) {
			throw new ExecutionUnavailableException(
					"Execution sandbox for " + language.displayName()
							+ " is unavailable because container image '" + requiredImage + "' is missing.");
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
				stdinBytes,
				request.isInteractive(),
				request.isCompileOnly(),
				now);
		jobs.put(executionId, job);
		emitWorkspaceExecutionEvent(job, "EXECUTION_STARTED", now);

		try {
			SyncPerformanceMetrics metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
			if (metrics != null) {
				metrics.incrementExecutionQueueDepth();
			}
			Future<?> future = executionPool.submit(() -> runExecutionJob(job, adapter, requiredImage));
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
	public void setSandboxHealthMonitorProvider(ObjectProvider<SandboxHealthMonitor> provider) {
		this.healthMonitorProvider = provider;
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
		if (!job.interactive()) {
			throw new IllegalArgumentException("Interactive stdin is not enabled for this execution");
		}
		byte[] chunk = input != null ? input.getBytes(StandardCharsets.UTF_8) : new byte[0];
		if (chunk.length > properties.maxStdinBytes()) {
			throw new IllegalArgumentException(
					"Standard input exceeds maximum allowed size of " + properties.maxStdinBytes() + " bytes");
		}
		return sandboxExecutor.writeStdin(executionId, chunk, eof, properties.maxStdinBytes());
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
		sandboxExecutor.cancelExecution(executionId);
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

	private SandboxProbeResult probeCapabilities(boolean forceRefresh) {
		SandboxHealthMonitor monitor = healthMonitorProvider != null ? healthMonitorProvider.getIfAvailable() : null;
		if (monitor != null) {
			return monitor.probeCapabilities(forceRefresh);
		}
		Instant now = clock.instant();
		CachedProbe cached = cachedProbeRef.get();
		if (!forceRefresh
				&& cached != null
				&& Duration.between(cached.probedAt(), now).toMillis() < properties.capabilityCacheMs()) {
			return cached.result();
		}

		Set<String> requiredImages = new HashSet<>();
		for (ExecutionLanguage lang : ExecutionLanguage.values()) {
			requiredImages.add(lang.resolveImage(properties));
		}
		SandboxProbeResult fresh = sandboxExecutor.probe(properties, requiredImages);
		cachedProbeRef.set(new CachedProbe(fresh, now));
		return fresh;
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

	private void runExecutionJob(
			ExecutionJob job,
			LanguageExecutionAdapter adapter,
			String image) {
		Path workDir = null;
		long startedNanos = System.nanoTime();
		try {
			if (job.isCancelRequested()) {
				Instant now = clock.instant();
				job.markCancelledIfActive(now);
				emitStreamEvent(job, "COMPLETE", null, now);
				emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", now);
				return;
			}
			job.transitionTo(ExecutionStatus.STARTING, clock.instant());
			emitStreamEvent(job, "STATUS", null, clock.instant());
			workDir = createIsolatedWorkDir(job.executionId(), job.language().isCompilationRequired());
			PreparedExecution prepared = adapter.prepare(
					workDir, job.sourceCode(), job.fileName(), properties);

			if (job.isCancelRequested()) {
				Instant now = clock.instant();
				job.markCancelledIfActive(now);
				emitStreamEvent(job, "COMPLETE", null, now);
				emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", now);
				return;
			}

			String compileOutput = "";
			int memoryMb = job.language().resolveMemoryMb(properties);

			if (prepared.compileCommand().isPresent()) {
				job.transitionTo(ExecutionStatus.COMPILING, clock.instant());
				emitStreamEvent(job, "STATUS", null, clock.instant());
				ContainerExecutionResult compileResult = sandboxExecutor.executeCommand(
						new ContainerExecutionSpec(
								job.executionId(),
								"sync-exec-compile-" + job.executionId().substring(0, 16),
								image,
								workDir,
								prepared.compileCommand().get(),
								new byte[0],
								properties.compileTimeoutMs(),
								memoryMb,
								properties.cpus(),
								properties.pidsLimit(),
								properties.maxOutputBytes(),
								prepared.compileNeedsWritableWorkDir(),
								false,
								StreamListener.NOOP));

				compileOutput = combineCompileOutput(compileResult.stdout(), compileResult.stderr());

				if (job.isCancelRequested() || compileResult.cancelled()) {
					Instant now = clock.instant();
					job.markCancelledIfActive(now);
					emitStreamEvent(job, "COMPLETE", null, now);
					emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", now);
					return;
				}
				if (compileResult.sandboxStartupFailed()) {
					Instant now = clock.instant();
					job.completeWith(
							ExecutionStatus.FAILED,
							"",
							"",
							compileOutput,
							compileResult.exitCode(),
							elapsedMs(startedNanos),
							false,
							false,
							compileResult.startupFailureMessage(),
							now);
					emitStreamEvent(job, "COMPLETE", null, now);
					emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", now);
					return;
				}
				if (compileResult.timedOut()) {
					Instant now = clock.instant();
					job.completeWith(
							ExecutionStatus.TIMEOUT,
							"",
							"",
							compileOutput.isEmpty() ? "Compilation timed out." : compileOutput,
							compileResult.exitCode(),
							elapsedMs(startedNanos),
							true,
							compileResult.outputLimitExceeded(),
							"Compilation exceeded configured time limit.",
							now);
					emitStreamEvent(job, "COMPLETE", null, now);
					emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", now);
					return;
				}
				if (compileResult.exitCode() != 0 || compileResult.outputLimitExceeded()) {
					Instant now = clock.instant();
					job.completeWith(
							ExecutionStatus.COMPILATION_ERROR,
							"",
							"",
							compileOutput.isEmpty() ? "Compilation failed." : compileOutput,
							compileResult.exitCode(),
							elapsedMs(startedNanos),
							false,
							compileResult.outputLimitExceeded(),
							"Compilation failed.",
							now);
					emitStreamEvent(job, "COMPLETE", null, now);
					emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", now);
					return;
				}
				if (job.compileOnly()) {
					long totalMs = elapsedMs(startedNanos);
					Instant finishedAt = clock.instant();
					job.completeWith(
							ExecutionStatus.COMPLETED,
							"",
							"",
							compileOutput,
							0,
							totalMs,
							false,
							false,
							null,
							finishedAt);
					emitStreamEvent(job, "COMPLETE", null, finishedAt);
					emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", finishedAt);
					SyncPerformanceMetrics m = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
					if (m != null) {
						m.recordExecutionCompleted(totalMs);
					}
					return;
				}
			}

			if (job.isCancelRequested()) {
				Instant now = clock.instant();
				job.markCancelledIfActive(now);
				emitStreamEvent(job, "COMPLETE", null, now);
				emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", now);
				return;
			}

			job.transitionTo(ExecutionStatus.RUNNING, clock.instant());
			emitStreamEvent(job, "STATUS", null, clock.instant());

			StreamListener liveListener = new StreamListener() {
				@Override
				public void onStdout(String chunk) {
					job.appendStdout(chunk, clock.instant());
					emitStreamEvent(job, "STDOUT", chunk, clock.instant());
				}

				@Override
				public void onStderr(String chunk) {
					job.appendStderr(chunk, clock.instant());
					emitStreamEvent(job, "STDERR", chunk, clock.instant());
				}
			};

			long runTimeoutMs = job.interactive()
					? properties.interactiveTimeoutMs()
					: properties.defaultTimeoutMs();

			ContainerExecutionResult runResult = sandboxExecutor.executeCommand(
					new ContainerExecutionSpec(
							job.executionId(),
							"sync-exec-run-" + job.executionId().substring(0, 16),
							image,
							workDir,
							prepared.runCommand(),
							job.stdinBytes(),
							runTimeoutMs,
							memoryMb,
							properties.cpus(),
							properties.pidsLimit(),
							properties.maxOutputBytes(),
							prepared.runNeedsWritableWorkDir(),
							job.interactive(),
							liveListener));

			long totalMs = elapsedMs(startedNanos);
			Instant finishedAt = clock.instant();
			if (job.isCancelRequested() || runResult.cancelled()) {
				job.completeWith(
						ExecutionStatus.CANCELLED,
						runResult.stdout(),
						runResult.stderr(),
						compileOutput,
						runResult.exitCode(),
						totalMs,
						false,
						runResult.outputLimitExceeded(),
						"Execution cancelled by user.",
						finishedAt);
				emitStreamEvent(job, "COMPLETE", null, finishedAt);
				emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", finishedAt);
				return;
			}
			if (runResult.sandboxStartupFailed()) {
				job.completeWith(
						ExecutionStatus.FAILED,
						runResult.stdout(),
						runResult.stderr(),
						compileOutput,
						runResult.exitCode(),
						totalMs,
						false,
						runResult.outputLimitExceeded(),
						runResult.startupFailureMessage(),
						finishedAt);
				emitStreamEvent(job, "COMPLETE", null, finishedAt);
				emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", finishedAt);
				return;
			}
			if (runResult.timedOut()) {
				job.completeWith(
						ExecutionStatus.TIMEOUT,
						runResult.stdout(),
						runResult.stderr(),
						compileOutput,
						runResult.exitCode(),
						totalMs,
						true,
						runResult.outputLimitExceeded(),
						"Execution timed out after " + runTimeoutMs + " ms.",
						finishedAt);
				emitStreamEvent(job, "COMPLETE", null, finishedAt);
				emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", finishedAt);
				return;
			}
			if (runResult.outputLimitExceeded() || runResult.exitCode() != 0) {
				String errMsg = runResult.outputLimitExceeded()
						? "Execution output exceeded maximum allowed size of " + properties.maxOutputBytes() + " bytes."
						: (runResult.exitCode() == 137
								? "Process was terminated after exceeding sandbox resource/memory limits."
								: "Process exited with non-zero code " + runResult.exitCode() + ".");
				job.completeWith(
						ExecutionStatus.RUNTIME_ERROR,
						runResult.stdout(),
						runResult.stderr(),
						compileOutput,
						runResult.exitCode(),
						totalMs,
						false,
						runResult.outputLimitExceeded(),
						errMsg,
						finishedAt);
				emitStreamEvent(job, "COMPLETE", null, finishedAt);
				emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", finishedAt);
				return;
			}

			job.completeWith(
					ExecutionStatus.COMPLETED,
					runResult.stdout(),
					runResult.stderr(),
					compileOutput,
					0,
					totalMs,
					false,
					false,
					null,
					finishedAt);
			emitStreamEvent(job, "COMPLETE", null, finishedAt);
			emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", finishedAt);
			SyncPerformanceMetrics m = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
			if (m != null) {
				m.recordExecutionCompleted(totalMs);
			}
		} catch (Exception ex) {
			log.error("Execution failure for job {}: {}", job.executionId(), ex.getMessage());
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
						"Execution failed cleanly in sandbox orchestration.",
						now);
			}
			emitStreamEvent(job, "COMPLETE", null, now);
			emitWorkspaceExecutionEvent(job, "EXECUTION_FINISHED", now);
		} finally {
			SyncPerformanceMetrics m = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
			if (m != null) {
				m.decrementExecutionQueueDepth();
			}
			sandboxExecutor.cleanupExecution(job.executionId());
			deleteRecursivelyQuietly(workDir);
		}
	}

	private Path createIsolatedWorkDir(String executionId, boolean writableForCompilation) throws IOException {
		Path baseDir;
		if (properties.tempBaseDir() != null && !properties.tempBaseDir().isBlank()) {
			baseDir = Path.of(properties.tempBaseDir()).toAbsolutePath().normalize();
			Files.createDirectories(baseDir);
		} else {
			baseDir = Path.of(System.getProperty("java.io.tmpdir"), "sync-engine-exec")
					.toAbsolutePath()
					.normalize();
			Files.createDirectories(baseDir);
		}
		try {
			// Traverse-only for non-owners so sibling execution directories cannot be enumerated on POSIX hosts
			Files.setPosixFilePermissions(baseDir, PosixFilePermissions.fromString("rwx--x--x"));
		} catch (UnsupportedOperationException ignored) {
			// Windows host filesystems do not expose POSIX permissions
		}
		Path execDir = Files.createDirectory(baseDir.resolve("exec-" + executionId));
		try {
			// Compiled languages need non-root container UID 65534 write access inside /work; interpreted ones stay read-only
			String mode = writableForCompilation ? "rwxrwxrwx" : "rwxr-xr-x";
			Files.setPosixFilePermissions(execDir, PosixFilePermissions.fromString(mode));
		} catch (UnsupportedOperationException ignored) {
			// Windows host filesystems do not expose POSIX permissions; Docker Desktop handles mapping
		}
		return execDir;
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

	private static void deleteRecursivelyQuietly(Path dir) {
		if (dir == null || !Files.exists(dir)) {
			return;
		}
		try (var stream = Files.walk(dir)) {
			stream.sorted(Comparator.reverseOrder()).forEach(path -> {
				try {
					Files.deleteIfExists(path);
				} catch (IOException ignored) {
					// Best-effort cleanup of temp workspace
				}
			});
		} catch (IOException ignored) {
			// Best-effort cleanup
		}
	}

	private static String combineCompileOutput(String stdout, String stderr) {
		String a = stdout != null ? stdout.trim() : "";
		String b = stderr != null ? stderr.trim() : "";
		if (a.isEmpty()) return b;
		if (b.isEmpty()) return a;
		return a + "\n" + b;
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
			Map<String, Object> payload = new java.util.LinkedHashMap<>();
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

	private record CachedProbe(SandboxProbeResult result, Instant probedAt) {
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
		private final byte[] stdinBytes;
		private final boolean interactive;
		private final boolean compileOnly;
		private final Instant createdAt;

		private final StringBuilder liveStdout = new StringBuilder();
		private final StringBuilder liveStderr = new StringBuilder();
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
				byte[] stdinBytes,
				boolean interactive,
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
			this.stdinBytes = stdinBytes;
			this.interactive = interactive;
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

		synchronized void appendStdout(String chunk, Instant timestamp) {
			if (this.status.isTerminal() || chunk == null || chunk.isEmpty()) {
				return;
			}
			liveStdout.append(chunk);
			this.stdout = liveStdout.toString();
			this.updatedAt = timestamp;
		}

		synchronized void appendStderr(String chunk, Instant timestamp) {
			if (this.status.isTerminal() || chunk == null || chunk.isEmpty()) {
				return;
			}
			liveStderr.append(chunk);
			this.stderr = liveStderr.toString();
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

		String fileName() {
			return fileName;
		}

		ExecutionLanguage language() {
			return language;
		}

		String sourceCode() {
			return sourceCode;
		}

		byte[] stdinBytes() {
			return stdinBytes;
		}

		boolean interactive() {
			return interactive;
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
