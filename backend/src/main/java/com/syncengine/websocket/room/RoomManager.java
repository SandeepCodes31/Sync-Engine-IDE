package com.syncengine.websocket.room;

import com.syncengine.service.WorkspaceAuthorizationService;
import com.syncengine.websocket.config.WebSocketProperties;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import com.syncengine.websocket.protocol.WsPayloads.RoomEventPayload;
import com.syncengine.websocket.session.ConnectionRegistry;
import com.syncengine.websocket.session.ConnectionStatus;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/**
 * Thread-safe manager tracking authenticated connection membership across collaborative rooms.
 *
 * <p>In Sync Engine, each room corresponds to an authorized workspace ({@code workspaceId} as a
 * 24-hex Mongo ObjectId). Authorization is never trusted from frontend payloads and is always
 * verified against {@link WorkspaceAuthorizationService}.
 */
@Service
public class RoomManager {

	private static final Pattern ROOM_ID_PATTERN = Pattern.compile("^[a-fA-F0-9]{24}$");

	private final Map<String, Set<String>> connectionsByRoom = new ConcurrentHashMap<>();
	private final Object membershipLock = new Object();

	private final ConnectionRegistry connectionRegistry;
	private final WorkspaceAuthorizationService authorizationService;
	private final WebSocketProperties properties;

	public RoomManager(
			ConnectionRegistry connectionRegistry,
			WorkspaceAuthorizationService authorizationService,
			WebSocketProperties properties) {
		this.connectionRegistry = connectionRegistry;
		this.authorizationService = authorizationService;
		this.properties = properties;
	}

	public void validateRoomIdFormat(String roomId) {
		if (roomId == null || !ROOM_ID_PATTERN.matcher(roomId).matches()) {
			throw new WebSocketProtocolException(
					"INVALID_ROOM_ID",
					"Room ID must be a valid 24-character hex identifier",
					true);
		}
	}

	/**
	 * Authorizes workspace membership and registers the connection in {@code roomId}.
	 * Duplicate joins from the same connection are handled idempotently.
	 */
	public RoomEventPayload joinRoom(String connectionId, String userId, String roomId) {
		validateRoomIdFormat(roomId);
		try {
			authorizationService.requireWorkspaceMember(roomId, userId);
		} catch (AccessDeniedException ex) {
			throw new WebSocketProtocolException(
					"ROOM_ACCESS_DENIED",
					"You do not have permission to join this room",
					false);
		} catch (RuntimeException ex) {
			throw new WebSocketProtocolException(
					"ROOM_NOT_FOUND",
					"Requested workspace room does not exist",
					false);
		}

		synchronized (membershipLock) {
			WebSocketConnectionMetadata connection = connectionRegistry.findByConnectionId(connectionId)
					.filter(c -> c.getStatus() == ConnectionStatus.CONNECTED)
					.orElseThrow(() -> new WebSocketProtocolException(
							"CONNECTION_NOT_ACTIVE",
							"WebSocket connection is no longer active",
							true));

			Set<String> roomConnections = connectionsByRoom.computeIfAbsent(
					roomId, ignored -> ConcurrentHashMap.newKeySet());

			boolean alreadyJoined = roomConnections.contains(connectionId);
			if (!alreadyJoined && connection.getJoinedRoomCount() >= properties.maxRoomsPerConnection()) {
				throw new WebSocketProtocolException(
						"MAX_ROOMS_EXCEEDED",
						"Maximum joined rooms per connection exceeded",
						true);
			}

			roomConnections.add(connectionId);
			connection.addRoom(roomId);
			return buildRoomEventLocked(roomId, connection);
		}
	}

	/**
	 * Removes {@code connectionId} from {@code roomId} without affecting its other joined rooms.
	 */
	public RoomEventPayload leaveRoom(String connectionId, String roomId) {
		validateRoomIdFormat(roomId);
		synchronized (membershipLock) {
			WebSocketConnectionMetadata connection = connectionRegistry.findByConnectionId(connectionId)
					.orElseThrow(() -> new WebSocketProtocolException(
							"CONNECTION_NOT_ACTIVE",
							"WebSocket connection is not active",
							false));

			Set<String> roomConnections = connectionsByRoom.get(roomId);
			if (roomConnections == null || !roomConnections.remove(connectionId)) {
				connection.removeRoom(roomId);
				throw new WebSocketProtocolException(
						"NOT_IN_ROOM",
						"Connection is not currently a member of room " + roomId,
						true);
			}

			connection.removeRoom(roomId);
			RoomEventPayload payload = buildRoomEventLocked(roomId, connection);
			if (roomConnections.isEmpty()) {
				connectionsByRoom.remove(roomId, roomConnections);
			}
			return payload;
		}
	}

	/**
	 * Removes a disconnected connection cleanly from every joined room and returns affected room snapshots.
	 */
	public List<RoomEventPayload> removeConnectionFromAllRooms(WebSocketConnectionMetadata connection) {
		if (connection == null) {
			return List.of();
		}
		synchronized (membershipLock) {
			Set<String> joinedRooms = connection.getJoinedRoomsSnapshot();
			if (joinedRooms.isEmpty()) {
				return List.of();
			}
			List<RoomEventPayload> leftEvents = new ArrayList<>(joinedRooms.size());
			for (String roomId : joinedRooms) {
				Set<String> roomConnections = connectionsByRoom.get(roomId);
				if (roomConnections != null) {
					roomConnections.remove(connection.getConnectionId());
					if (roomConnections.isEmpty()) {
						connectionsByRoom.remove(roomId, roomConnections);
					}
				}
				connection.removeRoom(roomId);
				leftEvents.add(buildRoomEventLocked(roomId, connection));
			}
			return leftEvents;
		}
	}

	public boolean isConnectionInRoom(String connectionId, String roomId) {
		if (connectionId == null || roomId == null) {
			return false;
		}
		Set<String> roomConnections = connectionsByRoom.get(roomId);
		return roomConnections != null && roomConnections.contains(connectionId);
	}

	public Set<String> getRoomConnectionIds(String roomId) {
		Set<String> roomConnections = connectionsByRoom.get(roomId);
		if (roomConnections == null || roomConnections.isEmpty()) {
			return Set.of();
		}
		return Collections.unmodifiableSet(Set.copyOf(roomConnections));
	}

	public List<String> getRoomParticipantUserIds(String roomId) {
		synchronized (membershipLock) {
			return collectParticipantUserIdsLocked(roomId);
		}
	}

	/**
	 * Immediately revokes active room membership for every connection belonging to {@code userId}
	 * in {@code roomId} (used when access is revoked, member leaves, or workspace is deleted).
	 */
	public List<RoomEventPayload> evictUserFromRoom(String roomId, String userId) {
		if (roomId == null || userId == null) {
			return List.of();
		}
		synchronized (membershipLock) {
			Set<String> roomConnections = connectionsByRoom.get(roomId);
			if (roomConnections == null || roomConnections.isEmpty()) {
				return List.of();
			}
			List<WebSocketConnectionMetadata> matching = new ArrayList<>();
			for (String connId : List.copyOf(roomConnections)) {
				connectionRegistry.findByConnectionId(connId)
						.filter(c -> userId.equals(c.getUserId()))
						.ifPresent(matching::add);
			}
			if (matching.isEmpty()) {
				return List.of();
			}
			List<RoomEventPayload> events = new ArrayList<>(matching.size());
			for (WebSocketConnectionMetadata conn : matching) {
				roomConnections.remove(conn.getConnectionId());
				conn.removeRoom(roomId);
				events.add(buildRoomEventLocked(roomId, conn));
			}
			if (roomConnections.isEmpty()) {
				connectionsByRoom.remove(roomId, roomConnections);
			}
			return events;
		}
	}

	public int getActiveRoomCount() {
		return connectionsByRoom.size();
	}

	private RoomEventPayload buildRoomEventLocked(String roomId, WebSocketConnectionMetadata actor) {
		List<String> participantUserIds = collectParticipantUserIdsLocked(roomId);
		return new RoomEventPayload(
				roomId,
				actor.getConnectionId(),
				actor.getUserId(),
				actor.getUsername(),
				participantUserIds.size(),
				participantUserIds);
	}

	private List<String> collectParticipantUserIdsLocked(String roomId) {
		Set<String> roomConnections = connectionsByRoom.get(roomId);
		if (roomConnections == null || roomConnections.isEmpty()) {
			return List.of();
		}
		Set<String> uniqueUsers = new LinkedHashSet<>();
		for (String connId : roomConnections) {
			connectionRegistry.findByConnectionId(connId)
					.filter(c -> c.getStatus() == ConnectionStatus.CONNECTED)
					.ifPresent(c -> uniqueUsers.add(c.getUserId()));
		}
		return List.copyOf(uniqueUsers);
	}
}
