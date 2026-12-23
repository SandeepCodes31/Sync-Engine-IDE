package com.syncengine.execution.service;

import com.syncengine.execution.model.ExecutionLanguage;
import com.syncengine.execution.model.ExecutionStatus;
import java.util.Set;

/**
 * Provider-agnostic contract for remote/external code compilation and execution engines.
 */
public interface ExecutionProvider {

	String providerId();

	ProviderStatus checkHealth(boolean forceRefresh);

	ProviderExecutionResult execute(ProviderExecutionRequest request);

	record ProviderStatus(
			boolean available,
			String state,
			String message,
			Set<String> availableLanguageIds,
			boolean interactiveStdinSupported,
			String providerId) {
	}

	record ProviderExecutionRequest(
			String executionId,
			ExecutionLanguage language,
			String compilerId,
			String sourceCode,
			String stdin,
			int timeLimitSeconds,
			int memoryLimitMb,
			boolean compileOnly) {
	}

	record ProviderExecutionResult(
			ExecutionStatus status,
			String stdout,
			String stderr,
			String compileOutput,
			Integer exitCode,
			long executionTimeMs,
			boolean timedOut,
			boolean outputTruncated,
			String errorMessage) {
	}
}
