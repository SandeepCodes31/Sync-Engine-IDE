package com.syncengine.execution.adapter;

import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.model.ExecutionLanguage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class JavaExecutionAdapter implements LanguageExecutionAdapter {

	private static final Pattern PACKAGE_PATTERN =
			Pattern.compile("(?m)^\\s*package\\s+([A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*)\\s*;");
	private static final Pattern PUBLIC_CLASS_PATTERN =
			Pattern.compile("(?m)^\\s*public\\s+(?:final\\s+|abstract\\s+)?class\\s+([A-Za-z_][A-Za-z0-9_]*)\\b");
	private static final Pattern ANY_CLASS_PATTERN =
			Pattern.compile("(?m)^\\s*(?:final\\s+|abstract\\s+)?class\\s+([A-Za-z_][A-Za-z0-9_]*)\\b");

	@Override
	public ExecutionLanguage language() {
		return ExecutionLanguage.JAVA;
	}

	@Override
	public PreparedExecution prepare(
			Path workDir,
			String sourceCode,
			String requestedFileName,
			ExecutionProperties properties) throws IOException {
		String className = resolveClassName(sourceCode, requestedFileName);
		String packageName = resolvePackageName(sourceCode);
		String fqcn = packageName != null ? packageName + "." + className : className;

		String sourceFileName = className + ".java";
		Path sourceFile = workDir.resolve(sourceFileName).normalize();
		if (!sourceFile.startsWith(workDir)) {
			throw new IllegalArgumentException("Invalid Java class name");
		}
		Files.writeString(sourceFile, sourceCode, StandardCharsets.UTF_8);

		int heapMb = Math.max(64, properties.javaMemoryMb() - 64);
		return new PreparedExecution(
				Optional.of(List.of("javac", "-encoding", "UTF-8", "-d", "/work", "/work/" + sourceFileName)),
				List.of("java", "-Xmx" + heapMb + "m", "-cp", "/work", fqcn),
				true,
				false);
	}

	static String resolveClassName(String sourceCode, String requestedFileName) {
		Matcher pubMatcher = PUBLIC_CLASS_PATTERN.matcher(sourceCode);
		if (pubMatcher.find()) {
			return sanitizeIdentifier(pubMatcher.group(1));
		}
		Matcher anyMatcher = ANY_CLASS_PATTERN.matcher(sourceCode);
		if (anyMatcher.find()) {
			return sanitizeIdentifier(anyMatcher.group(1));
		}
		if (requestedFileName != null && requestedFileName.endsWith(".java")) {
			String stem = requestedFileName.substring(0, requestedFileName.length() - ".java".length());
			if (stem.matches("^[A-Za-z_][A-Za-z0-9_]{0,63}$")) {
				return stem;
			}
		}
		return "Main";
	}

	private static String resolvePackageName(String sourceCode) {
		Matcher pkgMatcher = PACKAGE_PATTERN.matcher(sourceCode);
		if (pkgMatcher.find()) {
			String candidate = pkgMatcher.group(1);
			if (candidate.length() <= 120) {
				return candidate;
			}
		}
		return null;
	}

	private static String sanitizeIdentifier(String id) {
		if (id != null && id.matches("^[A-Za-z_][A-Za-z0-9_]{0,63}$")) {
			return id;
		}
		return "Main";
	}
}
