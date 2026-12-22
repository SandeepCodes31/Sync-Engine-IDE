package com.syncengine.execution.model;

import com.syncengine.execution.config.ExecutionProperties;
import java.util.Locale;
import java.util.Optional;

/**
 * Canonical programming languages supported by Sync Engine's sandboxed execution adapters.
 */
public enum ExecutionLanguage {
	JAVA("java", "Java", ".java", true, true),
	PYTHON("python", "Python", ".py", false, true),
	C("c", "C", ".c", true, true),
	CPP("cpp", "C++", ".cpp", true, true),
	JAVASCRIPT("javascript", "JavaScript", ".js", false, true);

	private final String id;
	private final String displayName;
	private final String fileExtension;
	private final boolean compilationRequired;
	private final boolean stdinSupported;

	ExecutionLanguage(
			String id,
			String displayName,
			String fileExtension,
			boolean compilationRequired,
			boolean stdinSupported) {
		this.id = id;
		this.displayName = displayName;
		this.fileExtension = fileExtension;
		this.compilationRequired = compilationRequired;
		this.stdinSupported = stdinSupported;
	}

	public String id() {
		return id;
	}

	public String displayName() {
		return displayName;
	}

	public String fileExtension() {
		return fileExtension;
	}

	public boolean isCompilationRequired() {
		return compilationRequired;
	}

	public boolean isStdinSupported() {
		return stdinSupported;
	}

	public String resolveImage(ExecutionProperties props) {
		return switch (this) {
			case JAVA -> props.javaImage();
			case PYTHON -> props.pythonImage();
			case C, CPP -> props.cppImage();
			case JAVASCRIPT -> props.javascriptImage();
		};
	}

	public int resolveMemoryMb(ExecutionProperties props) {
		return switch (this) {
			case JAVA -> props.javaMemoryMb();
			case PYTHON -> props.pythonMemoryMb();
			case C, CPP -> props.cppMemoryMb();
			case JAVASCRIPT -> props.javascriptMemoryMb();
		};
	}

	public static Optional<ExecutionLanguage> fromId(String raw) {
		if (raw == null || raw.isBlank()) {
			return Optional.empty();
		}
		String normalized = raw.trim().toLowerCase(Locale.ROOT);
		return switch (normalized) {
			case "java" -> Optional.of(JAVA);
			case "python", "py" -> Optional.of(PYTHON);
			case "c" -> Optional.of(C);
			case "cpp", "c++", "cc", "cxx" -> Optional.of(CPP);
			case "javascript", "js", "node" -> Optional.of(JAVASCRIPT);
			default -> Optional.empty();
		};
	}
}
