package com.syncengine.exception;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.HttpStatus;

@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record ErrorResponse(
		boolean success,
		int status,
		String error,
		String message,
		String path,
		Map<String, String> validationErrors,
		Instant timestamp) {

	public static ErrorResponse of(
			HttpStatus httpStatus,
			String message,
			String path,
			Map<String, String> validationErrors,
			Instant timestamp) {
		return new ErrorResponse(
				false,
				httpStatus.value(),
				httpStatus.getReasonPhrase(),
				message,
				path,
				validationErrors,
				timestamp);
	}
}
