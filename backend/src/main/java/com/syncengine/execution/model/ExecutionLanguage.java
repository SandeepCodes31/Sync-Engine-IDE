package com.syncengine.execution.model;

import java.util.Locale;
import java.util.Optional;

/**
 * Canonical programming languages supported by Sync Engine and mapped cleanly
 * to OnlineCompiler.io runtime/compiler identifiers verified from /api/compilers/.
 */
public enum ExecutionLanguage {
	JAVA("java", "Java", ".java", true, true, "openjdk-25", 512),
	PYTHON("python", "Python", ".py", false, true, "python-3.14", 256),
	C("c", "C", ".c", true, true, "gcc-15", 256),
	CPP("cpp", "C++", ".cpp", true, true, "g++-15", 256),
	JAVASCRIPT("javascript", "JavaScript", ".js", false, true, "nodejs-24", 256),
	TYPESCRIPT("typescript", "TypeScript", ".ts", false, true, "typescript-deno", 512),
	GO("go", "Go", ".go", true, true, "go-1.26", 512),
	CSHARP("csharp", "C#", ".cs", true, true, "dotnet-csharp-10", 512),
	PHP("php", "PHP", ".php", false, true, "php-8.5", 256),
	RUBY("ruby", "Ruby", ".rb", false, true, "ruby-4.0", 256),
	RUST("rust", "Rust", ".rs", true, true, "rust-1.93", 512);

	private final String id;
	private final String displayName;
	private final String fileExtension;
	private final boolean compilationRequired;
	private final boolean stdinSupported;
	private final String onlineCompilerId;
	private final int defaultMemoryMb;

	ExecutionLanguage(
			String id,
			String displayName,
			String fileExtension,
			boolean compilationRequired,
			boolean stdinSupported,
			String onlineCompilerId,
			int defaultMemoryMb) {
		this.id = id;
		this.displayName = displayName;
		this.fileExtension = fileExtension;
		this.compilationRequired = compilationRequired;
		this.stdinSupported = stdinSupported;
		this.onlineCompilerId = onlineCompilerId;
		this.defaultMemoryMb = defaultMemoryMb;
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

	public String onlineCompilerId() {
		return onlineCompilerId;
	}

	public int defaultMemoryMb() {
		return defaultMemoryMb;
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
			case "typescript", "ts", "deno" -> Optional.of(TYPESCRIPT);
			case "go", "golang" -> Optional.of(GO);
			case "csharp", "c#", "cs" -> Optional.of(CSHARP);
			case "php" -> Optional.of(PHP);
			case "ruby", "rb" -> Optional.of(RUBY);
			case "rust", "rs" -> Optional.of(RUST);
			default -> Optional.empty();
		};
	}
}
