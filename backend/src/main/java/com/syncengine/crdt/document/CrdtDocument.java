package com.syncengine.crdt.document;

import com.syncengine.crdt.model.CrdtElement;
import com.syncengine.crdt.model.ElementId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * In-memory RGA (Replicated Growable Array) sequence CRDT document representation.
 *
 * <p>Uses a doubly-linked sequence bounded by {@code head} and {@code tail} sentinels plus an
 * {@link ElementId} hash index so predecessor lookup and tombstone updates execute in O(1) time.
 * Deleted elements are retained as tombstones so concurrent insertions referencing deleted
 * predecessors still resolve to their exact deterministic position.
 */
public final class CrdtDocument {

	private static final class Node {
		private final ElementId id;
		private final ElementId predecessorId;
		private final String value;
		private boolean deleted;
		private Node prev;
		private Node next;

		private Node(ElementId id, ElementId predecessorId, String value, boolean deleted) {
			this.id = id;
			this.predecessorId = predecessorId;
			this.value = value;
			this.deleted = deleted;
		}
	}

	private final String documentId;
	private final Node head;
	private final Node tail;
	private final Map<ElementId, Node> indexById;
	private int visibleLength;

	public CrdtDocument(String documentId) {
		if (documentId == null || documentId.isBlank()) {
			throw new IllegalArgumentException("documentId must not be blank");
		}
		this.documentId = documentId;
		this.head = new Node(null, null, null, false);
		this.tail = new Node(null, null, null, false);
		this.head.next = this.tail;
		this.tail.prev = this.head;
		this.indexById = new HashMap<>();
		this.visibleLength = 0;
	}

	public String getDocumentId() {
		return documentId;
	}

	public boolean containsElement(ElementId id) {
		return id != null && indexById.containsKey(id);
	}

	public int getVisibleLength() {
		return visibleLength;
	}

	public int getTotalElementCount() {
		return indexById.size();
	}

	/**
	 * Finds the predecessor element id for inserting at {@code visibleIndex} (0..visibleLength).
	 * Returns {@code null} when inserting at the beginning of the document ({@code HEAD}).
	 */
	public ElementId findPredecessorIdAtVisibleIndex(int visibleIndex) {
		if (visibleIndex < 0 || visibleIndex > visibleLength) {
			throw new IndexOutOfBoundsException(
					"Insert index " + visibleIndex + " out of bounds for visible length " + visibleLength);
		}
		if (visibleIndex == 0) {
			return null;
		}
		int seenVisible = 0;
		for (Node cursor = head.next; cursor != tail; cursor = cursor.next) {
			if (!cursor.deleted) {
				seenVisible++;
				if (seenVisible == visibleIndex) {
					return cursor.id;
				}
			}
		}
		throw new IllegalStateException("Inconsistent visibleLength state for document " + documentId);
	}

	/**
	 * Resolves the {@link ElementId} values for {@code length} visible characters starting at
	 * {@code visibleIndex}.
	 */
	public List<ElementId> findVisibleElementIds(int visibleIndex, int length) {
		if (visibleIndex < 0 || length < 0 || visibleIndex + length > visibleLength) {
			throw new IndexOutOfBoundsException(
					"Delete range [" + visibleIndex + ", " + (visibleIndex + length)
							+ ") out of bounds for visible length " + visibleLength);
		}
		List<ElementId> targets = new ArrayList<>(length);
		if (length == 0) {
			return targets;
		}
		int seenVisible = 0;
		for (Node cursor = head.next; cursor != tail && targets.size() < length; cursor = cursor.next) {
			if (!cursor.deleted) {
				if (seenVisible >= visibleIndex) {
					targets.add(cursor.id);
				}
				seenVisible++;
			}
		}
		return targets;
	}

	/**
	 * Applies an RGA insert anchored immediately after {@code predecessorId} (or {@code HEAD}
	 * when {@code null}), scanning past any concurrent siblings/subtrees whose {@link ElementId}
	 * is greater than {@code elementId}.
	 */
	public void insertElement(ElementId elementId, ElementId predecessorId, String value) {
		Objects.requireNonNull(elementId, "elementId must not be null");
		if (value == null || value.length() != 1) {
			throw new IllegalArgumentException("Element value must be a single UTF-16 code unit");
		}
		if (indexById.containsKey(elementId)) {
			throw new IllegalStateException("Duplicate ElementId: " + elementId);
		}

		Node anchor = resolveAnchor(predecessorId);
		Node scan = anchor.next;
		while (scan != tail && scan.id.compareTo(elementId) > 0) {
			scan = scan.next;
		}

		Node inserted = new Node(elementId, predecessorId, value, false);
		spliceBefore(inserted, scan);
		indexById.put(elementId, inserted);
		visibleLength++;
	}

	/**
	 * Marks {@code targetId} as tombstoned (idempotent if already deleted).
	 *
	 * @return {@code true} if the target existed and became newly deleted, {@code false} if already deleted
	 */
	public boolean tombstoneElement(ElementId targetId) {
		Node target = indexById.get(targetId);
		if (target == null) {
			throw new IllegalStateException("Missing target ElementId for tombstone: " + targetId);
		}
		if (target.deleted) {
			return false;
		}
		target.deleted = true;
		visibleLength--;
		return true;
	}

	/**
	 * Restores a serialized element sequence directly in preserved document order.
	 */
	public void appendSerializedElement(CrdtElement element) {
		Objects.requireNonNull(element, "element must not be null");
		if (indexById.containsKey(element.id())) {
			throw new IllegalArgumentException("Serialized snapshot contains duplicate element id: " + element.id());
		}
		Node node = new Node(element.id(), element.predecessorId(), element.value(), element.deleted());
		spliceBefore(node, tail);
		indexById.put(element.id(), node);
		if (!element.deleted()) {
			visibleLength++;
		}
	}

	/**
	 * Validates snapshot structural integrity after {@link #appendSerializedElement(CrdtElement)}.
	 */
	public void validateRestoredStructure() {
		for (Node cursor = head.next; cursor != tail; cursor = cursor.next) {
			if (cursor.predecessorId != null && !indexById.containsKey(cursor.predecessorId)) {
				throw new IllegalArgumentException(
						"Serialized element " + cursor.id + " references missing predecessor " + cursor.predecessorId);
			}
		}
	}

	public String getVisibleText() {
		StringBuilder sb = new StringBuilder(visibleLength);
		for (Node cursor = head.next; cursor != tail; cursor = cursor.next) {
			if (!cursor.deleted) {
				sb.append(cursor.value);
			}
		}
		return sb.toString();
	}

	public List<CrdtElement> getElementsSnapshot() {
		List<CrdtElement> elements = new ArrayList<>(indexById.size());
		for (Node cursor = head.next; cursor != tail; cursor = cursor.next) {
			elements.add(new CrdtElement(cursor.id, cursor.predecessorId, cursor.value, cursor.deleted));
		}
		return List.copyOf(elements);
	}

	private Node resolveAnchor(ElementId predecessorId) {
		if (predecessorId == null) {
			return head;
		}
		Node anchor = indexById.get(predecessorId);
		if (anchor == null) {
			throw new IllegalStateException("Missing predecessor ElementId: " + predecessorId);
		}
		return anchor;
	}

	private void spliceBefore(Node newNode, Node nextNode) {
		Node before = nextNode.prev;
		newNode.prev = before;
		newNode.next = nextNode;
		before.next = newNode;
		nextNode.prev = newNode;
	}
}
