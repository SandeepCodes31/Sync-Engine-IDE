package com.syncengine.revision.dto;

import java.util.List;

/**
 * Paginated response for document revision history listings.
 */
public record RevisionPageResponse(
		List<RevisionSummaryResponse> revisions,
		int page,
		int size,
		long totalElements,
		int totalPages,
		boolean hasNext) {
}
