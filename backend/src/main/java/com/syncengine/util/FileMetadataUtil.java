package com.syncengine.util;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class FileMetadataUtil {

	private static final int MAX_NAME_LENGTH = 128;

	private static final Set<String> SUPPORTED_LANGUAGES = Set.of(
			"java",
			"javascript",
			"typescript",
			"python",
			"c",
			"cpp",
			"html",
			"css",
			"json",
			"sql",
			"markdown",
			"yaml",
			"xml",
			"shell",
			"plaintext");

	private static final Map<String, String> EXTENSION_TO_LANGUAGE = Map.ofEntries(
			Map.entry("java", "java"),
			Map.entry("js", "javascript"),
			Map.entry("mjs", "javascript"),
			Map.entry("cjs", "javascript"),
			Map.entry("jsx", "javascript"),
			Map.entry("ts", "typescript"),
			Map.entry("mts", "typescript"),
			Map.entry("cts", "typescript"),
			Map.entry("tsx", "typescript"),
			Map.entry("py", "python"),
			Map.entry("c", "c"),
			Map.entry("h", "c"),
			Map.entry("cpp", "cpp"),
			Map.entry("cc", "cpp"),
			Map.entry("cxx", "cpp"),
			Map.entry("hpp", "cpp"),
			Map.entry("hxx", "cpp"),
			Map.entry("html", "html"),
			Map.entry("htm", "html"),
			Map.entry("css", "css"),
			Map.entry("json", "json"),
			Map.entry("sql", "sql"),
			Map.entry("md", "markdown"),
			Map.entry("markdown", "markdown"),
			Map.entry("yml", "yaml"),
			Map.entry("yaml", "yaml"),
			Map.entry("xml", "xml"),
			Map.entry("sh", "shell"),
			Map.entry("txt", "plaintext"));

	public String validateAndSanitizeName(String rawName) {
		if (rawName == null) {
			throw new IllegalArgumentException("Item name is required");
		}
		String trimmed = rawName.trim();
		if (trimmed.isEmpty()) {
			throw new IllegalArgumentException("Item name must not be blank");
		}
		if (trimmed.length() > MAX_NAME_LENGTH) {
			throw new IllegalArgumentException("Item name must be at most 128 characters");
		}
		if (".".equals(trimmed) || "..".equals(trimmed) || trimmed.contains("..")) {
			throw new IllegalArgumentException("Item name contains invalid path traversal sequence");
		}
		if (trimmed.contains("/") || trimmed.contains("\\")) {
			throw new IllegalArgumentException("Item name must not contain path separators");
		}
		for (int i = 0; i < trimmed.length(); i++) {
			char ch = trimmed.charAt(i);
			if (ch < 32 || ch == 127) {
				throw new IllegalArgumentException("Item name contains invalid control characters");
			}
		}
		return trimmed;
	}

	public String buildPath(String parentPath, String sanitizedName) {
		if (parentPath == null || parentPath.isBlank() || "/".equals(parentPath)) {
			return "/" + sanitizedName;
		}
		String normalizedParent = parentPath.endsWith("/")
				? parentPath.substring(0, parentPath.length() - 1)
				: parentPath;
		return normalizedParent + "/" + sanitizedName;
	}

	public String resolveLanguage(String fileName, String requestedLanguage) {
		if (requestedLanguage != null && !requestedLanguage.isBlank()) {
			String normalized = requestedLanguage.trim().toLowerCase(Locale.ROOT);
			if ("jsx".equals(normalized)) {
				return "javascript";
			}
			if ("tsx".equals(normalized)) {
				return "typescript";
			}
			if (SUPPORTED_LANGUAGES.contains(normalized)) {
				return normalized;
			}
			throw new IllegalArgumentException("Unsupported file language: " + requestedLanguage);
		}
		return detectLanguageFromFilename(fileName);
	}

	public String detectLanguageFromFilename(String fileName) {
		if (fileName == null) {
			return "plaintext";
		}
		int lastDot = fileName.lastIndexOf('.');
		if (lastDot < 0 || lastDot == fileName.length() - 1) {
			return "plaintext";
		}
		String ext = fileName.substring(lastDot + 1).toLowerCase(Locale.ROOT);
		return EXTENSION_TO_LANGUAGE.getOrDefault(ext, "plaintext");
	}
}
