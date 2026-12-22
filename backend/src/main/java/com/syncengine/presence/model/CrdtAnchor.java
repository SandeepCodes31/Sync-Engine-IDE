package com.syncengine.presence.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.syncengine.crdt.model.ElementId;

/**
 * CRDT-anchored document boundary referencing immutable RGA neighbor identifiers so cursors
 * and selections remain accurate across concurrent remote insertions and deletions.
 */
public record CrdtAnchor(
		@JsonProperty("leftElementId") ElementId leftElementId,
		@JsonProperty("rightElementId") ElementId rightElementId,
		@JsonProperty("bias") AnchorBias bias) {

	@JsonCreator
	public CrdtAnchor {
		bias = bias == null ? AnchorBias.AFTER_LEFT : bias;
	}
}
