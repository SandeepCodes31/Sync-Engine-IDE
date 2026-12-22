package com.syncengine.crdt.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Objects;

/**
 * Globally unique, totally ordered identifier for a CRDT sequence element.
 *
 * <p>Ordering compares Lamport {@code counter} descending/ascending consistently:
 * natural ordering places smaller counters before larger counters, breaking ties
 * lexicographically by {@code replicaId}. The RGA placement rule orders concurrent
 * siblings with greater {@code ElementId} ahead of siblings with smaller {@code ElementId}.
 */
public final class ElementId implements Comparable<ElementId> {

	public static final int MAX_REPLICA_ID_LENGTH = 128;

	private final long counter;
	private final String replicaId;

	@JsonCreator
	public ElementId(
			@JsonProperty("counter") long counter,
			@JsonProperty("replicaId") String replicaId) {
		if (counter <= 0) {
			throw new IllegalArgumentException("ElementId counter must be positive, got: " + counter);
		}
		if (replicaId == null || replicaId.isBlank()) {
			throw new IllegalArgumentException("ElementId replicaId must not be blank");
		}
		if (replicaId.length() > MAX_REPLICA_ID_LENGTH) {
			throw new IllegalArgumentException(
					"ElementId replicaId exceeds max length of " + MAX_REPLICA_ID_LENGTH);
		}
		this.counter = counter;
		this.replicaId = replicaId;
	}

	public long getCounter() {
		return counter;
	}

	public String getReplicaId() {
		return replicaId;
	}

	@Override
	public int compareTo(ElementId other) {
		Objects.requireNonNull(other, "Cannot compare ElementId to null");
		int counterCmp = Long.compare(this.counter, other.counter);
		if (counterCmp != 0) {
			return counterCmp;
		}
		return this.replicaId.compareTo(other.replicaId);
	}

	@Override
	public boolean equals(Object o) {
		if (this == o) {
			return true;
		}
		if (!(o instanceof ElementId that)) {
			return false;
		}
		return counter == that.counter && replicaId.equals(that.replicaId);
	}

	@Override
	public int hashCode() {
		return Objects.hash(counter, replicaId);
	}

	@Override
	public String toString() {
		return replicaId + ":" + counter;
	}
}
