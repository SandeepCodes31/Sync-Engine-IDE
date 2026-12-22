package com.syncengine.websocket.session;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe metadata and protective traffic accounting for a single WebSocket connection.
 */
public final class WebSocketConnectionMetadata {

	private final String connectionId;
	private final String userId;
	private final String principalName;
	private final String username;
	private final Instant connectedAt;
	private final AtomicReference<Instant> lastHeartbeatAt;
	private final AtomicReference<ConnectionStatus> status;
	private final Set<String> joinedRooms = ConcurrentHashMap.newKeySet();

	private final int maxSeenMessages;
	private final Map<String, Instant> seenMessageIds;

	private long rateWindowStartMillis;
	private int messagesInCurrentWindow;

	public WebSocketConnectionMetadata(
			String connectionId,
			String userId,
			String principalName,
			String username,
			Instant connectedAt,
			int maxSeenMessages) {
		this.connectionId = connectionId;
		this.userId = userId;
		this.principalName = principalName;
		this.username = username;
		this.connectedAt = connectedAt;
		this.lastHeartbeatAt = new AtomicReference<>(connectedAt);
		this.status = new AtomicReference<>(ConnectionStatus.CONNECTED);
		this.maxSeenMessages = Math.max(16, maxSeenMessages);
		this.seenMessageIds = new LinkedHashMap<>(64, 0.75f, false) {
			@Override
			protected boolean removeEldestEntry(Map.Entry<String, Instant> eldest) {
				return size() > WebSocketConnectionMetadata.this.maxSeenMessages;
			}
		};
		this.rateWindowStartMillis = connectedAt.toEpochMilli();
		this.messagesInCurrentWindow = 0;
	}

	public String getConnectionId() {
		return connectionId;
	}

	public String getUserId() {
		return userId;
	}

	public String getPrincipalName() {
		return principalName;
	}

	public String getUsername() {
		return username;
	}

	public Instant getConnectedAt() {
		return connectedAt;
	}

	public Instant getLastHeartbeatAt() {
		return lastHeartbeatAt.get();
	}

	public void updateLastHeartbeatAt(Instant now) {
		lastHeartbeatAt.set(now);
	}

	public ConnectionStatus getStatus() {
		return status.get();
	}

	public void markDisconnected() {
		status.set(ConnectionStatus.DISCONNECTED);
	}

	public Set<String> getJoinedRoomsSnapshot() {
		return Collections.unmodifiableSet(Set.copyOf(joinedRooms));
	}

	public void addRoom(String roomId) {
		joinedRooms.add(roomId);
	}

	public void removeRoom(String roomId) {
		joinedRooms.remove(roomId);
	}

	public int getJoinedRoomCount() {
		return joinedRooms.size();
	}

	public synchronized boolean checkRateLimit(Instant now, int windowSeconds, int maxMessages) {
		long nowMillis = now.toEpochMilli();
		long windowMillis = windowSeconds * 1000L;
		if (nowMillis - rateWindowStartMillis >= windowMillis) {
			rateWindowStartMillis = nowMillis;
			messagesInCurrentWindow = 1;
			return true;
		}
		if (messagesInCurrentWindow >= maxMessages) {
			return false;
		}
		messagesInCurrentWindow++;
		return true;
	}

	/**
	 * Records {@code messageId} in this connection's bounded recent-message window.
	 *
	 * @return {@code true} if {@code messageId} was already seen (duplicate), {@code false} if newly recorded
	 */
	public synchronized boolean markMessageSeenIfNew(String messageId, Instant timestamp) {
		if (seenMessageIds.containsKey(messageId)) {
			return true;
		}
		seenMessageIds.put(messageId, timestamp);
		return false;
	}
}
