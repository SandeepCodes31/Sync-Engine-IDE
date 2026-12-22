package com.syncengine.revision.dto;

/**
 * Response returned when a historical revision has been safely restored through the CRDT pipeline.
 */
public record RestoreRevisionResponse(
		RevisionSummaryResponse restoredRevision,
		RevisionSummaryResponse preRestoreSafetyCheckpoint,
		long updatedFileRevision,
		long crdtSequence,
		int generatedOperationCount,
		String content) {
}
