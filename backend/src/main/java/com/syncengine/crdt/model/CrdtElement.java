package com.syncengine.crdt.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Objects;

/**
 * Immutable snapshot view of a single CRDT element inside an RGA document,
 * retaining tombstone metadata so concurrent and late operations resolve consistently.
 */
public record CrdtElement(
		@JsonProperty("id") ElementId id,
		@JsonProperty("predecessorId") ElementId predecessorId,
		@JsonProperty("value") String value,
		@JsonProperty("deleted") boolean deleted) {

	@JsonCreator
	public CrdtElement {
		Objects.requireNonNull(id, "CrdtElement id must not be null");
		if (value == null || value.length() != 1) {
			throw new IllegalArgumentException("CrdtElement value must be a single UTF-16 code unit");
		}
	}
}
