package com.syncengine.revision.dto;

/**
 * Single aligned diff line entry produced when comparing two immutable revisions.
 */
public record RevisionDiffLineResponse(
		DiffChangeType type,
		Integer baseLineNumber,
		Integer targetLineNumber,
		String baseLine,
		String targetLine) {

	public enum DiffChangeType {
		UNCHANGED,
		ADDED,
		DELETED,
		MODIFIED
	}
}
