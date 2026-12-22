package com.syncengine.revision.dto;

import java.util.List;

/**
 * Structured line-level comparison between a base (older) and target (newer) revision.
 */
public record RevisionDiffResponse(
		RevisionSummaryResponse baseRevision,
		RevisionSummaryResponse targetRevision,
		boolean identical,
		int addedLines,
		int deletedLines,
		int modifiedLines,
		int unchangedLines,
		List<RevisionDiffLineResponse> lines) {
}
