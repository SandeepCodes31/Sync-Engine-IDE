package com.syncengine.execution.dto;

import java.util.List;

/**
 * Reports live execution provider availability, status category, verified executable languages,
 * and active request/output limits without exposing provider API keys or internal secrets.
 */
public record ExecutionCapabilitiesResponse(
		boolean sandboxAvailable,
		String sandboxMessage,
		ExecutionLimitsDto limits,
		List<LanguageCapabilityDto> languages,
		String sandboxStatus,
		boolean interactiveStdinSupported,
		String provider) {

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
				sandboxAvailable ? "READY" : "PROVIDER_UNAVAILABLE",
				false,
				"onlinecompiler");
	}

	public ExecutionCapabilitiesResponse(
			boolean sandboxAvailable,
			String sandboxMessage,
			ExecutionLimitsDto limits,
			List<LanguageCapabilityDto> languages,
			String sandboxStatus) {
		this(
				sandboxAvailable,
				sandboxMessage,
				limits,
				languages,
				sandboxStatus,
				false,
				"onlinecompiler");
	}

	public record ExecutionLimitsDto(
			long maxExecutionTimeMs,
			long maxCompileTimeMs,
			int maxSourceBytes,
			int maxStdinBytes,
			int maxOutputBytes,
			int maxMemoryMb) {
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
