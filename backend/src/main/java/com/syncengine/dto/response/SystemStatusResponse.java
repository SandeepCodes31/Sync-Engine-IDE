package com.syncengine.dto.response;

import java.time.Instant;

public record SystemStatusResponse(
		String application,
		String version,
		String status,
		String environment,
		Instant timestamp) {
}
