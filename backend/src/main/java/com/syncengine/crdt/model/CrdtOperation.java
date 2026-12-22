package com.syncengine.crdt.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Objects;

/**
 * Immutable operation descriptor exchanged between replicas in the custom RGA CRDT engine.
 *
 * <p>For {@link CrdtOperationType#INSERT}: {@code elementId} identifies the new element,
 * {@code predecessorId} identifies its left-neighbor anchor ({@code null} means document start),
 * and {@code content} holds the single UTF-16 unit inserted.
 *
 * <p>For {@link CrdtOperationType#DELETE}: {@code elementId} records the issuing replica's
 * Lamport clock coordinate, and {@code targetElementId} identifies the element to tombstone.
 */
public record CrdtOperation(
		@JsonProperty("operationId") String operationId,
		@JsonProperty("documentId") String documentId,
		@JsonProperty("type") CrdtOperationType type,
		@JsonProperty("elementId") ElementId elementId,
		@JsonProperty("predecessorId") ElementId predecessorId,
		@JsonProperty("targetElementId") ElementId targetElementId,
		@JsonProperty("content") String content) {

	public static final int MAX_ID_LENGTH = 160;

	@JsonCreator
	public CrdtOperation {
		if (operationId == null || operationId.isBlank() || operationId.length() > MAX_ID_LENGTH) {
			throw new IllegalArgumentException("operationId must be non-blank and <= " + MAX_ID_LENGTH + " chars");
		}
		if (documentId == null || documentId.isBlank() || documentId.length() > MAX_ID_LENGTH) {
			throw new IllegalArgumentException("documentId must be non-blank and <= " + MAX_ID_LENGTH + " chars");
		}
		Objects.requireNonNull(type, "type must not be null");
		Objects.requireNonNull(elementId, "elementId must not be null");

		if (type == CrdtOperationType.INSERT) {
			if (content == null || content.length() != 1) {
				throw new IllegalArgumentException("INSERT operation requires single-unit content");
			}
			if (targetElementId != null) {
				throw new IllegalArgumentException("INSERT operation must not set targetElementId");
			}
		} else if (type == CrdtOperationType.DELETE) {
			Objects.requireNonNull(targetElementId, "DELETE operation requires targetElementId");
			if (predecessorId != null || content != null) {
				throw new IllegalArgumentException("DELETE operation must not set predecessorId or content");
			}
		}
	}

	public static CrdtOperation insert(
			String operationId,
			String documentId,
			ElementId elementId,
			ElementId predecessorId,
			String content) {
		return new CrdtOperation(operationId, documentId, CrdtOperationType.INSERT, elementId, predecessorId, null, content);
	}

	public static CrdtOperation delete(
			String operationId,
			String documentId,
			ElementId clockId,
			ElementId targetElementId) {
		return new CrdtOperation(operationId, documentId, CrdtOperationType.DELETE, clockId, null, targetElementId, null);
	}
}
