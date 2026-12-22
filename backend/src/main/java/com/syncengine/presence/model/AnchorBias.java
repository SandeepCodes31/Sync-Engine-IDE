package com.syncengine.presence.model;

/**
 * Tie-breaking affinity when a remote insertion splits the boundary between left and right anchors.
 */
public enum AnchorBias {
	AFTER_LEFT,
	BEFORE_RIGHT
}
