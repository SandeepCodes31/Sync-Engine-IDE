package com.syncengine.presence.model;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe connection-scoped presence state owned by an authenticated WebSocket session.
 */
public final class PresenceConnectionRecord {

	private final String connectionId;
	private final String userId;
	private final String displayName;
	private final String workspaceId;
	private final String cursorColor;
	private final Instant connectedAt;
	private final AtomicReference<PresenceStatus> status;
	private final AtomicReference<String> activeDocumentId;
	private final AtomicReference<Instant> lastActivityAt;

	private long cursorWindowStartMs;
	private int cursorUpdatesInWindow;

	public PresenceConnectionRecord(
			String connectionId,
			String userId,
			String displayName,
			String workspaceId,
			String cursorColor,
			Instant now) {
		this.connectionId = connectionId;
		this.userId = userId;
		this.displayName = displayName;
		this.workspaceId = workspaceId;
		this.cursorColor = cursorColor;
		this.connectedAt = now;
		this.status = new AtomicReference<>(PresenceStatus.ACTIVE);
		this.activeDocumentId = new AtomicReference<>(null);
		this.lastActivityAt = new AtomicReference<>(now);
		this.cursorWindowStartMs = now.toEpochMilli();
		this.cursorUpdatesInWindow = 0;
	}

	public String getConnectionId() {
		return connectionId;
	}

	public String getUserId() {
		return userId;
	}

	public String getDisplayName() {
		return displayName;
	}

	public String getWorkspaceId() {
		return workspaceId;
	}

	public String getCursorColor() {
		return cursorColor;
	}

	public Instant getConnectedAt() {
		return connectedAt;
	}

	public PresenceStatus getStatus() {
		return status.get();
	}

	public void setStatus(PresenceStatus nextStatus) {
		status.set(nextStatus);
	}

	public String getActiveDocumentId() {
		return activeDocumentId.get();
	}

	public void setActiveDocumentId(String documentId) {
		activeDocumentId.set(documentId);
	}

	public Instant getLastActivityAt() {
		return lastActivityAt.get();
	}

	public void updateLastActivityAt(Instant now) {
		lastActivityAt.set(now);
	}

	/**
	 * Protects backend routing from abusive cursor/selection event floods per connection
	 * (max 60 updates per 1-second sliding window).
	 */
	public synchronized boolean allowCursorOrSelectionUpdate(Instant now, int maxPerSecond) {
		long nowMs = now.toEpochMilli();
		if (nowMs - cursorWindowStartMs >= 1000L) {
			cursorWindowStartMs = nowMs;
			cursorUpdatesInWindow = 1;
			return true;
		}
		if (cursorUpdatesInWindow >= maxPerSecond) {
			return false;
		}
		cursorUpdatesInWindow++;
		return true;
	}
}
