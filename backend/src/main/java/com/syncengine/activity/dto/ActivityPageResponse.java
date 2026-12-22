package com.syncengine.activity.dto;

import java.util.List;

public record ActivityPageResponse(
		List<ActivityResponse> activities,
		int page,
		int size,
		long totalElements,
		int totalPages,
		boolean hasNext) {
}
