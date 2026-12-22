package com.syncengine.execution.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Execution submission payload supplied by an authenticated workspace member.
 */
public record SubmitExecutionRequest(
		@NotBlank(message = "workspaceId is required") String workspaceId,
		String fileId,
		@Size(max = 128, message = "fileName must not exceed 128 characters") String fileName,
		@NotBlank(message = "language is required") String language,
		@NotNull(message = "sourceCode is required") String sourceCode,
		String stdin,
		Boolean interactive,
		Boolean compileOnly) {

	public SubmitExecutionRequest(
			String workspaceId,
			String fileId,
			String fileName,
			String language,
			String sourceCode,
			String stdin) {
		this(workspaceId, fileId, fileName, language, sourceCode, stdin, Boolean.FALSE, Boolean.FALSE);
	}

	public SubmitExecutionRequest(
			String workspaceId,
			String fileId,
			String fileName,
			String language,
			String sourceCode,
			String stdin,
			Boolean interactive) {
		this(workspaceId, fileId, fileName, language, sourceCode, stdin, interactive, Boolean.FALSE);
	}

	public boolean isInteractive() {
		return Boolean.TRUE.equals(interactive);
	}

	public boolean isCompileOnly() {
		return Boolean.TRUE.equals(compileOnly);
	}
}
