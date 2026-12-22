package com.syncengine.crdt.model;

/**
 * Outcome status produced when applying a remote or local {@link CrdtOperation}.
 */
public enum OperationStatus {
	APPLIED,
	DUPLICATE_IGNORED,
	PENDING_DEPENDENCY,
	REJECTED
}
