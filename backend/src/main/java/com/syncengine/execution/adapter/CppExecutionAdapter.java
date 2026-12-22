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
public class CppExecutionAdapter implements LanguageExecutionAdapter {

	@Override
	public ExecutionLanguage language() {
		return ExecutionLanguage.CPP;
	}

	@Override
	public PreparedExecution prepare(
			Path workDir,
			String sourceCode,
			String requestedFileName,
			ExecutionProperties properties) throws IOException {
		Files.writeString(workDir.resolve("main.cpp"), sourceCode, StandardCharsets.UTF_8);
		return new PreparedExecution(
				Optional.of(List.of("g++", "-std=c++17", "-O2", "-pipe", "/work/main.cpp", "-o", "/work/main")),
				List.of("/usr/bin/stdbuf", "-o0", "-e0", "/work/main"),
				true,
				false);
	}
}
