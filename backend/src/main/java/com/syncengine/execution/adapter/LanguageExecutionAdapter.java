package com.syncengine.execution.adapter;

import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.model.ExecutionLanguage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Defines compilation and execution preparation for a single trusted programming language.
 */
public interface LanguageExecutionAdapter {

	ExecutionLanguage language();

	/**
	 * Writes trusted source artifacts into the isolated per-execution directory and returns
	 * compilation (optional) and execution container commands.
	 */
	PreparedExecution prepare(Path workDir, String sourceCode, String requestedFileName, ExecutionProperties properties)
			throws IOException;

	record PreparedExecution(
			Optional<List<String>> compileCommand,
			List<String> runCommand,
			boolean compileNeedsWritableWorkDir,
			boolean runNeedsWritableWorkDir) {
	}
}
