package com.syncengine.dto.response;

import java.time.Instant;

public record ApiResponse<T>(
		boolean success,
		String message,
		T data,
		Instant timestamp) {

	public static <T> ApiResponse<T> success(String message, T data, Instant timestamp) {
		return new ApiResponse<>(true, message, data, timestamp);
	}

	public static <T> ApiResponse<T> success(String message, T data) {
		return success(message, data, Instant.now());
	}

	public static <T> ApiResponse<T> error(String message, T data, Instant timestamp) {
		return new ApiResponse<>(false, message, data, timestamp);
	}

	public static ApiResponse<Void> error(String message, Instant timestamp) {
		return error(message, null, timestamp);
	}

	public static ApiResponse<Void> error(String message) {
		return error(message, null, Instant.now());
	}
}
