package com.syncengine.execution.dto;

import java.util.List;

/**
 * Reports live Docker sandbox availability, status category, verified executable languages,
 * and active resource limits without exposing internal infrastructure credentials or endpoints.
 */
public record ExecutionCapabilitiesResponse(
		boolean sandboxAvailable,
		String sandboxMessage,
		ExecutionLimitsDto limits,
		List<LanguageCapabilityDto> languages,
		String sandboxStatus) {

	public ExecutionCapabilitiesResponse(
			boolean sandboxAvailable,
			String sandboxMessage,
			ExecutionLimitsDto limits,
			List<LanguageCapabilityDto> languages) {
		this(
				sandboxAvailable,
				sandboxMessage,
				limits,
				languages,
				sandboxAvailable ? "READY" : "UNAVAILABLE");
	}

	public record ExecutionLimitsDto(
			long maxExecutionTimeMs,
			long maxCompileTimeMs,
			int maxSourceBytes,
			int maxStdinBytes,
			int maxOutputBytes,
			double cpus,
			int pidsLimit) {
	}

	public record LanguageCapabilityDto(
			String id,
			String label,
			String fileExtension,
			boolean compiles,
			boolean stdinSupported,
			boolean available,
			int memoryLimitMb,
			String unavailableReason) {
	}
}
