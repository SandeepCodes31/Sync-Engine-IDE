package com.syncengine.execution.sandbox;

import com.syncengine.execution.config.ExecutionProperties;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * Abstraction over container runtime execution so sandbox security, timeouts,
 * output ceilings, interactive stdin/stdout streaming, and cancellation can be
 * exercised cleanly across local Docker daemons, remote execution services, and tests.
 */
public interface SandboxCommandExecutor {

	SandboxProbeResult probe(ExecutionProperties properties, Set<String> requiredImages);

	ContainerExecutionResult executeCommand(ContainerExecutionSpec spec);

	default boolean writeStdin(String executionId, byte[] data, boolean closeEof, int maxTotalStdinBytes) {
		return false;
	}

	boolean cancelExecution(String executionId);

	default void cleanupExecution(String executionId) {
	}

	enum SandboxHealthState {
		DISABLED,
		CHECKING,
		READY,
		DEGRADED,
		DOCKER_UNAVAILABLE,
		EXECUTION_SERVICE_UNAVAILABLE
	}

	enum SandboxFailureCategory {
		NONE,
		DISABLED,
		DOCKER_DAEMON_CONNECTION,
		DOCKER_DAEMON_TLS_OR_AUTH,
		DOCKER_IMAGE_UNAVAILABLE,
		CONTAINER_CREATION,
		CONTAINER_STARTUP,
		EXECUTION_SERVICE_COMMUNICATION,
		INTERRUPTED
	}

	interface StreamListener {
		StreamListener NOOP = new StreamListener() {
			@Override
			public void onStdout(String chunk) {}

			@Override
			public void onStderr(String chunk) {}
		};

		void onStdout(String chunk);

		void onStderr(String chunk);
	}

	record ContainerExecutionSpec(
			String executionId,
			String containerName,
			String image,
			Path workDir,
			List<String> command,
			byte[] stdinBytes,
			long timeoutMs,
			int memoryMb,
			double cpus,
			int pidsLimit,
			int maxOutputBytes,
			boolean writableWorkDir,
			boolean interactive,
			StreamListener streamListener) {

		public ContainerExecutionSpec(
				String executionId,
				String containerName,
				String image,
				Path workDir,
				List<String> command,
				byte[] stdinBytes,
				long timeoutMs,
				int memoryMb,
				double cpus,
				int pidsLimit,
				int maxOutputBytes,
				boolean writableWorkDir) {
			this(
					executionId,
					containerName,
					image,
					workDir,
					command,
					stdinBytes,
					timeoutMs,
					memoryMb,
					cpus,
					pidsLimit,
					maxOutputBytes,
					writableWorkDir,
					false,
					StreamListener.NOOP);
		}
	}

	record ContainerExecutionResult(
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

	record SandboxProbeResult(
			boolean daemonAvailable,
			String statusMessage,
			Set<String> availableImages,
			SandboxHealthState state,
			SandboxFailureCategory failureCategory,
			String daemonVersion) {

		public SandboxProbeResult(
				boolean daemonAvailable,
				String statusMessage,
				Set<String> availableImages) {
			this(
					daemonAvailable,
					statusMessage,
					availableImages,
					daemonAvailable ? SandboxHealthState.READY : SandboxHealthState.DOCKER_UNAVAILABLE,
					daemonAvailable ? SandboxFailureCategory.NONE : SandboxFailureCategory.DOCKER_DAEMON_CONNECTION,
					null);
		}
	}
}
