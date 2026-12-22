package com.syncengine.execution.adapter;

import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.model.ExecutionLanguage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class JavaScriptExecutionAdapter implements LanguageExecutionAdapter {

	@Override
	public ExecutionLanguage language() {
		return ExecutionLanguage.JAVASCRIPT;
	}

	@Override
	public PreparedExecution prepare(
			Path workDir,
			String sourceCode,
			String requestedFileName,
			ExecutionProperties properties) throws IOException {
		Files.writeString(workDir.resolve("main.js"), sourceCode, StandardCharsets.UTF_8);
		int heapMb = Math.max(32, properties.javascriptMemoryMb() - 32);
		return new PreparedExecution(
				Optional.empty(),
				List.of("node", "--max-old-space-size=" + heapMb, "/work/main.js"),
				false,
				false);
	}
}
