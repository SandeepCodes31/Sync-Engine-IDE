package com.syncengine.presence.manager;

import com.syncengine.collaboration.model.DocumentKey;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.presence.dto.PresencePayloads.CollaboratorPresenceView;
import com.syncengine.presence.dto.PresencePayloads.DocumentViewerView;
import com.syncengine.presence.model.PresenceConnectionRecord;
import com.syncengine.presence.model.PresenceStatus;
import com.syncengine.redis.presence.DistributedPresenceRecord;
import com.syncengine.redis.presence.DistributedPresenceStore;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.settings.model.UserPreferencesEntity;
import com.syncengine.settings.service.UserPreferencesService;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Coordinates connection-level and deduplicated user-level presence across
 * workspace/room and document scopes.
 */
@Service
public class PresenceManager {

	private final Map<String, PresenceConnectionRecord> recordsByConnection = new ConcurrentHashMap<>();
	private final Map<String, Set<String>> connectionsByRoom = new ConcurrentHashMap<>();
	private final Map<String, Set<String>> viewersByDocument = new ConcurrentHashMap<>();
	private final Map<String, Set<String>> connectionsByUser = new ConcurrentHashMap<>();
	private final Object stateLock = new Object();

	private final RoomManager roomManager;
	private final WorkspaceFileRepository fileRepository;
	private final DateTimeUtil dateTimeUtil;
	private ObjectProvider<DistributedPresenceStore> distributedStoreProvider;
	private ObjectProvider<UserPreferencesService> preferencesServiceProvider;

	public PresenceManager(
			RoomManager roomManager,
			WorkspaceFileRepository fileRepository,
			DateTimeUtil dateTimeUtil) {
		this.roomManager = roomManager;
		this.fileRepository = fileRepository;
		this.dateTimeUtil = dateTimeUtil;
	}

	@Autowired(required = false)
	public void setDistributedStoreProvider(ObjectProvider<DistributedPresenceStore> distributedStoreProvider) {
		this.distributedStoreProvider = distributedStoreProvider;
	}

	@Autowired(required = false)
	public void setPreferencesServiceProvider(ObjectProvider<UserPreferencesService> preferencesServiceProvider) {
		this.preferencesServiceProvider = preferencesServiceProvider;
	}

	public List<PresenceConnectionRecord> getLocalConnectionRecordsSnapshot() {
		return List.copyOf(recordsByConnection.values());
	}

	public JoinPresenceResult joinRoomPresence(
			WebSocketConnectionMetadata connection,
			String roomId,
			String optionalActiveDocumentId) {
		if (!roomManager.isConnectionInRoom(connection.getConnectionId(), roomId)) {
			throw new WebSocketProtocolException(
					"NOT_IN_ROOM",
					"Join the workspace room before registering presence",
					true,
					false,
					true);
		}
		if (optionalActiveDocumentId != null && !optionalActiveDocumentId.isBlank()) {
			validateFileAccess(roomId, optionalActiveDocumentId);
		}

		Instant now = dateTimeUtil.nowUtc();
		PresenceConnectionRecord updatedRecord;
		String prevDocId;
		boolean hadLocalUserBefore;
		Set<String> roomConnSnapshot;
		synchronized (stateLock) {
			hadLocalUserBefore = hasAnyConnectionInRoomLocked(roomId, connection.getUserId());
			String color = PresenceColorAssigner.colorForUserId(connection.getUserId());

			PresenceConnectionRecord existing = recordsByConnection.get(connection.getConnectionId());
			if (existing != null && !roomId.equals(existing.getWorkspaceId())) {
				removeConnectionLocked(connection.getConnectionId());
				existing = null;
			}

			PresenceConnectionRecord record = existing != null
					? existing
					: new PresenceConnectionRecord(
							connection.getConnectionId(),
							connection.getUserId(),
							connection.getUsername(),
							roomId,
							color,
							now);
			record.setStatus(PresenceStatus.ACTIVE);
			record.updateLastActivityAt(now);

			prevDocId = record.getActiveDocumentId();
			String nextDocId = (optionalActiveDocumentId != null && !optionalActiveDocumentId.isBlank())
					? optionalActiveDocumentId
					: prevDocId;

			if (prevDocId != null && !prevDocId.equals(nextDocId)) {
				removeDocumentViewerLocked(connection.getConnectionId(), roomId, prevDocId);
			}
			if (nextDocId != null) {
				record.setActiveDocumentId(nextDocId);
				viewersByDocument
						.computeIfAbsent(docKey(roomId, nextDocId), ignored -> ConcurrentHashMap.newKeySet())
						.add(connection.getConnectionId());
			}

			recordsByConnection.put(connection.getConnectionId(), record);
			connectionsByRoom
					.computeIfAbsent(roomId, ignored -> ConcurrentHashMap.newKeySet())
					.add(connection.getConnectionId());
			connectionsByUser
					.computeIfAbsent(connection.getUserId(), ignored -> ConcurrentHashMap.newKeySet())
					.add(connection.getConnectionId());

			updatedRecord = record;
			roomConnSnapshot = Set.copyOf(connectionsByRoom.getOrDefault(roomId, Set.of()));
		}

		boolean hadRemoteUserBefore = false;
		DistributedPresenceStore store = distributedStoreProvider != null
				? distributedStoreProvider.getIfAvailable()
				: null;
		if (store != null && store.isActive()) {
			List<DistributedPresenceRecord> preJoinRemote = store.findLiveRoomRecords(roomId);
			hadRemoteUserBefore = preJoinRemote.stream()
					.anyMatch(r -> !r.connectionId().equals(updatedRecord.getConnectionId())
							&& r.userId().equals(updatedRecord.getUserId()));
			store.syncConnection(updatedRecord, prevDocId);
		}

		List<CollaboratorPresenceView> roomCollaborators = getRoomCollaborators(roomId);
		CollaboratorPresenceView selfView = roomCollaborators.stream()
				.filter(v -> v.userId().equals(connection.getUserId()))
				.findFirst()
				.orElse(null);

		return new JoinPresenceResult(
				updatedRecord,
				!(hadLocalUserBefore || hadRemoteUserBefore),
				selfView,
				roomCollaborators,
				roomConnSnapshot);
	}

	public Optional<LeavePresenceResult> leaveRoomPresence(String connectionId) {
		LeavePresenceResult localResult;
		synchronized (stateLock) {
			localResult = removeConnectionLocked(connectionId);
		}
		if (localResult == null) {
			return Optional.empty();
		}

		String roomId = localResult.removedRecord().getWorkspaceId();
		String prevDocId = localResult.previousDocumentId();
		DistributedPresenceStore store = distributedStoreProvider != null
				? distributedStoreProvider.getIfAvailable()
				: null;
		if (store != null && store.isActive()) {
			store.removeOwnedConnection(connectionId, roomId, prevDocId);
			List<CollaboratorPresenceView> mergedCollaborators = getRoomCollaborators(roomId);
			List<DocumentViewerView> mergedDocViewers = prevDocId != null
					? getDocumentViewers(roomId, prevDocId)
					: List.of();
			boolean userOfflineAcrossAllInstances = mergedCollaborators.stream()
					.noneMatch(c -> c.userId().equals(localResult.removedRecord().getUserId()));
			return Optional.of(new LeavePresenceResult(
					localResult.removedRecord(),
					prevDocId,
					userOfflineAcrossAllInstances,
					mergedCollaborators,
					mergedDocViewers,
					localResult.remainingRoomConnectionIds()));
		}
		return Optional.of(localResult);
	}

	public Optional<ActivityUpdateResult> updateActivity(
			String connectionId,
			PresenceStatus nextStatus,
			String optionalActiveDocumentId) {
		if (nextStatus == PresenceStatus.DISCONNECTED || nextStatus == null) {
			throw new WebSocketProtocolException(
					"INVALID_PRESENCE_STATUS",
					"Activity updates support ACTIVE or IDLE status",
					true,
					false,
					true);
		}
		Instant now = dateTimeUtil.nowUtc();
		PresenceConnectionRecord updatedRecord;
		String roomId;
		Set<String> roomConnSnapshot;
		synchronized (stateLock) {
			PresenceConnectionRecord record = recordsByConnection.get(connectionId);
			if (record == null) {
				return Optional.empty();
			}
			roomId = record.getWorkspaceId();
			if (optionalActiveDocumentId != null && !optionalActiveDocumentId.isBlank()) {
				validateFileAccess(roomId, optionalActiveDocumentId);
			}
			record.setStatus(nextStatus);
			record.updateLastActivityAt(now);
			updatedRecord = record;
			roomConnSnapshot = Set.copyOf(connectionsByRoom.getOrDefault(roomId, Set.of()));
		}

		DistributedPresenceStore store = distributedStoreProvider != null
				? distributedStoreProvider.getIfAvailable()
				: null;
		if (store != null && store.isActive()) {
			store.syncConnection(updatedRecord, null);
		}

		List<CollaboratorPresenceView> collaborators = getRoomCollaborators(roomId);
		CollaboratorPresenceView updatedSelf = collaborators.stream()
				.filter(c -> c.userId().equals(updatedRecord.getUserId()))
				.findFirst()
				.orElse(null);
		return Optional.of(new ActivityUpdateResult(
				roomId,
				updatedSelf,
				collaborators,
				roomConnSnapshot));
	}

	public DocumentViewChangeResult startDocumentView(String connectionId, String roomId, String documentId) {
		validateFileAccess(roomId, documentId);
		Instant now = dateTimeUtil.nowUtc();
		PresenceConnectionRecord updatedRecord;
		String previousDocumentId;
		Set<String> roomTargets;
		synchronized (stateLock) {
			PresenceConnectionRecord record = recordsByConnection.get(connectionId);
			if (record == null || !roomId.equals(record.getWorkspaceId())) {
				throw new WebSocketProtocolException(
						"PRESENCE_NOT_REGISTERED",
						"Join room presence before opening a collaborative document view",
						true,
						false,
						true);
			}

			previousDocumentId = record.getActiveDocumentId();
			if (previousDocumentId != null && !previousDocumentId.equals(documentId)) {
				removeDocumentViewerLocked(connectionId, roomId, previousDocumentId);
			}

			record.setActiveDocumentId(documentId);
			record.setStatus(PresenceStatus.ACTIVE);
			record.updateLastActivityAt(now);

			viewersByDocument
					.computeIfAbsent(docKey(roomId, documentId), ignored -> ConcurrentHashMap.newKeySet())
					.add(connectionId);

			updatedRecord = record;
			roomTargets = Set.copyOf(connectionsByRoom.getOrDefault(roomId, Set.of()));
		}

		DistributedPresenceStore store = distributedStoreProvider != null
				? distributedStoreProvider.getIfAvailable()
				: null;
		if (store != null && store.isActive()) {
			store.syncConnection(updatedRecord, previousDocumentId);
		}

		List<DocumentViewerView> previousDocViewers = previousDocumentId != null && !previousDocumentId.equals(documentId)
				? getDocumentViewers(roomId, previousDocumentId)
				: null;
		return new DocumentViewChangeResult(
				roomId,
				documentId,
				previousDocumentId,
				getDocumentViewers(roomId, documentId),
				previousDocViewers,
				getRoomCollaborators(roomId),
				roomTargets);
	}

	public Optional<DocumentViewStopResult> stopDocumentView(String connectionId, String roomId, String documentId) {
		PresenceConnectionRecord updatedRecord;
		Set<String> roomTargets;
		synchronized (stateLock) {
			PresenceConnectionRecord record = recordsByConnection.get(connectionId);
			if (record == null || !roomId.equals(record.getWorkspaceId())) {
				return Optional.empty();
			}
			removeDocumentViewerLocked(connectionId, roomId, documentId);
			if (documentId.equals(record.getActiveDocumentId())) {
				record.setActiveDocumentId(null);
			}
			updatedRecord = record;
			roomTargets = Set.copyOf(connectionsByRoom.getOrDefault(roomId, Set.of()));
		}

		DistributedPresenceStore store = distributedStoreProvider != null
				? distributedStoreProvider.getIfAvailable()
				: null;
		if (store != null && store.isActive()) {
			store.syncConnection(updatedRecord, documentId);
		}

		return Optional.of(new DocumentViewStopResult(
				roomId,
				documentId,
				getDocumentViewers(roomId, documentId),
				getRoomCollaborators(roomId),
				roomTargets));
	}

	public PresenceConnectionRecord requireDocumentViewer(String connectionId, String roomId, String documentId) {
		synchronized (stateLock) {
			PresenceConnectionRecord record = recordsByConnection.get(connectionId);
			if (record == null || !roomId.equals(record.getWorkspaceId())) {
				throw new WebSocketProtocolException(
						"NOT_IN_ROOM_PRESENCE",
						"Connection must register presence in workspace before cursor updates",
						true,
						false,
						true);
			}
			Set<String> viewers = viewersByDocument.get(docKey(roomId, documentId));
			if (viewers == null || !viewers.contains(connectionId)) {
				throw new WebSocketProtocolException(
						"NOT_VIEWING_DOCUMENT",
						"Open document view before publishing cursor or selection updates",
						true,
						false,
						true);
			}
			return record;
		}
	}

	public Set<String> getDocumentViewerConnectionIds(String roomId, String documentId, String excludedConnectionId) {
		synchronized (stateLock) {
			Set<String> viewers = viewersByDocument.get(docKey(roomId, documentId));
			if (viewers == null || viewers.isEmpty()) {
				return Set.of();
			}
			Set<String> result = new LinkedHashSet<>();
			for (String connId : viewers) {
				if (excludedConnectionId == null || !excludedConnectionId.equals(connId)) {
					result.add(connId);
				}
			}
			return Set.copyOf(result);
		}
	}

	public List<DocumentViewerView> getDocumentViewers(String roomId, String documentId) {
		List<PresenceConnectionRecord> localRecords;
		synchronized (stateLock) {
			Set<String> viewers = viewersByDocument.get(docKey(roomId, documentId));
			if (viewers == null || viewers.isEmpty()) {
				localRecords = List.of();
			} else {
				List<PresenceConnectionRecord> copy = new ArrayList<>(viewers.size());
				for (String connId : viewers) {
					PresenceConnectionRecord rec = recordsByConnection.get(connId);
					if (rec != null) {
						copy.add(rec);
					}
				}
				localRecords = copy;
			}
		}

		DistributedPresenceStore store = distributedStoreProvider != null
				? distributedStoreProvider.getIfAvailable()
				: null;
		List<DistributedPresenceRecord> remoteRecords = (store != null && store.isActive())
				? store.findLiveDocumentRecords(roomId, documentId)
				: List.of();

		Map<String, CollaboratorAggregate> grouped = mergeLocalAndRemote(localRecords, remoteRecords);
		if (grouped.isEmpty()) {
			return List.of();
		}
		Map<String, UserPreferencesEntity> prefsMap = loadPrivacyPreferences(grouped.keySet());
		List<DocumentViewerView> result = new ArrayList<>(grouped.size());
		for (CollaboratorAggregate agg : grouped.values()) {
			if (!isDocumentVisibleInPrefs(prefsMap.get(agg.userId))) {
				continue;
			}
			result.add(new DocumentViewerView(
					agg.userId,
					agg.displayName,
					agg.cursorColor,
					agg.status,
					agg.connectionCount));
		}
		result.sort(Comparator.comparing(DocumentViewerView::displayName, String.CASE_INSENSITIVE_ORDER));
		return List.copyOf(result);
	}

	public List<CollaboratorPresenceView> getRoomCollaborators(String roomId) {
		List<PresenceConnectionRecord> localRecords;
		synchronized (stateLock) {
			Set<String> roomConns = connectionsByRoom.get(roomId);
			if (roomConns == null || roomConns.isEmpty()) {
				localRecords = List.of();
			} else {
				List<PresenceConnectionRecord> copy = new ArrayList<>(roomConns.size());
				for (String connId : roomConns) {
					PresenceConnectionRecord rec = recordsByConnection.get(connId);
					if (rec != null) {
						copy.add(rec);
					}
				}
				localRecords = copy;
			}
		}

		DistributedPresenceStore store = distributedStoreProvider != null
				? distributedStoreProvider.getIfAvailable()
				: null;
		List<DistributedPresenceRecord> remoteRecords = (store != null && store.isActive())
				? store.findLiveRoomRecords(roomId)
				: List.of();

		Map<String, CollaboratorAggregate> grouped = mergeLocalAndRemote(localRecords, remoteRecords);
		if (grouped.isEmpty()) {
			return List.of();
		}
		Map<String, UserPreferencesEntity> prefsMap = loadPrivacyPreferences(grouped.keySet());
		List<CollaboratorPresenceView> result = new ArrayList<>(grouped.size());
		for (CollaboratorAggregate agg : grouped.values()) {
			UserPreferencesEntity prefs = prefsMap.get(agg.userId);
			if (!isPresenceVisibleInPrefs(prefs)) {
				continue;
			}
			result.add(isDocumentVisibleInPrefs(prefs) ? agg.toView() : agg.toViewWithHiddenDocument());
		}
		result.sort(Comparator.comparing(CollaboratorPresenceView::displayName, String.CASE_INSENSITIVE_ORDER));
		return List.copyOf(result);
	}

	public Set<String> getActiveLocalRoomIds() {
		synchronized (stateLock) {
			return Set.copyOf(connectionsByRoom.keySet());
		}
	}

	public Set<String> getActiveLocalDocumentIds(String roomId) {
		synchronized (stateLock) {
			Set<String> docIds = new LinkedHashSet<>();
			String prefix = roomId + ":";
			for (String key : viewersByDocument.keySet()) {
				if (key.startsWith(prefix)) {
					docIds.add(key.substring(prefix.length()));
				}
			}
			return Set.copyOf(docIds);
		}
	}

	private static Map<String, CollaboratorAggregate> mergeLocalAndRemote(
			List<PresenceConnectionRecord> localRecords,
			List<DistributedPresenceRecord> remoteRecords) {
		Map<String, CollaboratorAggregate> grouped = new LinkedHashMap<>();
		Set<String> seenConnIds = new LinkedHashSet<>();

		for (PresenceConnectionRecord rec : localRecords) {
			seenConnIds.add(rec.getConnectionId());
			CollaboratorAggregate agg = grouped.computeIfAbsent(
					rec.getUserId(),
					ignored -> new CollaboratorAggregate(
							rec.getUserId(),
							rec.getDisplayName(),
							rec.getCursorColor(),
							rec.getLastActivityAt()));
			agg.merge(rec);
		}
		for (DistributedPresenceRecord rem : remoteRecords) {
			if (!seenConnIds.add(rem.connectionId())) {
				continue;
			}
			CollaboratorAggregate agg = grouped.computeIfAbsent(
					rem.userId(),
					ignored -> new CollaboratorAggregate(
							rem.userId(),
							rem.displayName(),
							rem.cursorColor(),
							rem.lastActivityAt()));
			agg.mergeDistributed(rem);
		}
		return grouped;
	}

	public Set<String> getRoomConnectionIds(String roomId) {
		synchronized (stateLock) {
			return Set.copyOf(connectionsByRoom.getOrDefault(roomId, Set.of()));
		}
	}

	public boolean isUserOnlineAnywhere(String userId) {
		synchronized (stateLock) {
			Set<String> conns = connectionsByUser.get(userId);
			return conns != null && !conns.isEmpty();
		}
	}

	private LeavePresenceResult removeConnectionLocked(String connectionId) {
		PresenceConnectionRecord removed = recordsByConnection.remove(connectionId);
		if (removed == null) {
			return null;
		}
		String roomId = removed.getWorkspaceId();
		String previousDocId = removed.getActiveDocumentId();

		Set<String> roomConns = connectionsByRoom.get(roomId);
		if (roomConns != null) {
			roomConns.remove(connectionId);
			if (roomConns.isEmpty()) {
				connectionsByRoom.remove(roomId, roomConns);
			}
		}

		if (previousDocId != null) {
			removeDocumentViewerLocked(connectionId, roomId, previousDocId);
		}

		Set<String> userConns = connectionsByUser.get(removed.getUserId());
		if (userConns != null) {
			userConns.remove(connectionId);
			if (userConns.isEmpty()) {
				connectionsByUser.remove(removed.getUserId(), userConns);
			}
		}

		boolean userStillInRoom = hasAnyConnectionInRoomLocked(roomId, removed.getUserId());
		List<CollaboratorPresenceView> remainingCollaborators = buildRoomCollaboratorsLocked(roomId);
		List<DocumentViewerView> remainingDocViewers = previousDocId != null
				? buildDocumentViewersLocked(roomId, previousDocId)
				: List.of();
		Set<String> targetRoomConns = Set.copyOf(connectionsByRoom.getOrDefault(roomId, Set.of()));

		return new LeavePresenceResult(
				removed,
				previousDocId,
				!userStillInRoom,
				remainingCollaborators,
				remainingDocViewers,
				targetRoomConns);
	}

	private void removeDocumentViewerLocked(String connectionId, String roomId, String documentId) {
		String key = docKey(roomId, documentId);
		Set<String> viewers = viewersByDocument.get(key);
		if (viewers != null) {
			viewers.remove(connectionId);
			if (viewers.isEmpty()) {
				viewersByDocument.remove(key, viewers);
			}
		}
	}

	private boolean hasAnyConnectionInRoomLocked(String roomId, String userId) {
		Set<String> roomConns = connectionsByRoom.get(roomId);
		if (roomConns == null) {
			return false;
		}
		for (String connId : roomConns) {
			PresenceConnectionRecord rec = recordsByConnection.get(connId);
			if (rec != null && userId.equals(rec.getUserId())) {
				return true;
			}
		}
		return false;
	}

	private List<CollaboratorPresenceView> buildRoomCollaboratorsLocked(String roomId) {
		Set<String> roomConns = connectionsByRoom.get(roomId);
		if (roomConns == null || roomConns.isEmpty()) {
			return List.of();
		}

		Map<String, CollaboratorAggregate> grouped = new LinkedHashMap<>();
		for (String connId : roomConns) {
			PresenceConnectionRecord rec = recordsByConnection.get(connId);
			if (rec == null) {
				continue;
			}
			CollaboratorAggregate agg = grouped.computeIfAbsent(
					rec.getUserId(),
					ignored -> new CollaboratorAggregate(
							rec.getUserId(),
							rec.getDisplayName(),
							rec.getCursorColor(),
							rec.getLastActivityAt()));
			agg.merge(rec);
		}

		List<CollaboratorPresenceView> result = new ArrayList<>(grouped.size());
		for (CollaboratorAggregate agg : grouped.values()) {
			result.add(agg.toView());
		}
		result.sort(Comparator.comparing(CollaboratorPresenceView::displayName, String.CASE_INSENSITIVE_ORDER));
		return List.copyOf(result);
	}

	private List<DocumentViewerView> buildDocumentViewersLocked(String roomId, String documentId) {
		Set<String> viewers = viewersByDocument.get(docKey(roomId, documentId));
		if (viewers == null || viewers.isEmpty()) {
			return List.of();
		}
		Map<String, CollaboratorAggregate> grouped = new LinkedHashMap<>();
		for (String connId : viewers) {
			PresenceConnectionRecord rec = recordsByConnection.get(connId);
			if (rec == null) {
				continue;
			}
			CollaboratorAggregate agg = grouped.computeIfAbsent(
					rec.getUserId(),
					ignored -> new CollaboratorAggregate(
							rec.getUserId(),
							rec.getDisplayName(),
							rec.getCursorColor(),
							rec.getLastActivityAt()));
			agg.merge(rec);
		}

		List<DocumentViewerView> result = new ArrayList<>(grouped.size());
		for (CollaboratorAggregate agg : grouped.values()) {
			result.add(new DocumentViewerView(
					agg.userId,
					agg.displayName,
					agg.cursorColor,
					agg.status,
					agg.connectionCount));
		}
		result.sort(Comparator.comparing(DocumentViewerView::displayName, String.CASE_INSENSITIVE_ORDER));
		return List.copyOf(result);
	}

	private void validateFileAccess(String roomId, String documentId) {
		new DocumentKey(roomId, documentId);
		WorkspaceFile file = fileRepository.findByIdAndWorkspaceId(documentId, roomId)
				.orElseThrow(() -> new WebSocketProtocolException(
						"DOCUMENT_NOT_FOUND",
						"Requested file does not exist in workspace",
						false,
						false,
						true));
		if (file.getType() != WorkspaceFileType.FILE) {
			throw new WebSocketProtocolException(
					"INVALID_DOCUMENT_TYPE",
					"Folders cannot host cursor or selection presence",
					false,
					false,
					true);
		}
	}

	private static String docKey(String roomId, String documentId) {
		return roomId + ":" + documentId;
	}

	private static final class CollaboratorAggregate {
		private final String userId;
		private final String displayName;
		private final String cursorColor;
		private PresenceStatus status = PresenceStatus.IDLE;
		private int connectionCount = 0;
		private final Set<String> activeDocumentIds = new LinkedHashSet<>();
		private Instant lastActivityAt;

		private CollaboratorAggregate(
				String userId,
				String displayName,
				String cursorColor,
				Instant initialActivity) {
			this.userId = userId;
			this.displayName = displayName;
			this.cursorColor = cursorColor;
			this.lastActivityAt = initialActivity;
		}

		private void merge(PresenceConnectionRecord rec) {
			this.connectionCount += 1;
			if (rec.getStatus() == PresenceStatus.ACTIVE) {
				this.status = PresenceStatus.ACTIVE;
			}
			if (rec.getActiveDocumentId() != null) {
				this.activeDocumentIds.add(rec.getActiveDocumentId());
			}
			if (rec.getLastActivityAt().isAfter(this.lastActivityAt)) {
				this.lastActivityAt = rec.getLastActivityAt();
			}
		}

		private void mergeDistributed(DistributedPresenceRecord rec) {
			this.connectionCount += 1;
			if (rec.status() == PresenceStatus.ACTIVE) {
				this.status = PresenceStatus.ACTIVE;
			}
			if (rec.activeDocumentId() != null) {
				this.activeDocumentIds.add(rec.activeDocumentId());
			}
			if (rec.lastActivityAt() != null && rec.lastActivityAt().isAfter(this.lastActivityAt)) {
				this.lastActivityAt = rec.lastActivityAt();
			}
		}

		private CollaboratorPresenceView toView() {
			return new CollaboratorPresenceView(
					userId,
					displayName,
					cursorColor,
					status,
					connectionCount,
					List.copyOf(activeDocumentIds),
					lastActivityAt);
		}

		private CollaboratorPresenceView toViewWithHiddenDocument() {
			return new CollaboratorPresenceView(
					userId,
					displayName,
					cursorColor,
					status,
					connectionCount,
					List.of(),
					lastActivityAt);
		}
	}

	private Map<String, UserPreferencesEntity> loadPrivacyPreferences(Set<String> userIds) {
		UserPreferencesService svc = preferencesServiceProvider != null
				? preferencesServiceProvider.getIfAvailable()
				: null;
		if (svc == null || userIds == null || userIds.isEmpty()) {
			return Map.of();
		}
		return svc.getPreferencesMap(userIds);
	}

	private static boolean isPresenceVisibleInPrefs(UserPreferencesEntity prefs) {
		return prefs == null || prefs.getPrivacy().isShowOnlinePresence();
	}

	private static boolean isDocumentVisibleInPrefs(UserPreferencesEntity prefs) {
		if (prefs == null) {
			return true;
		}
		return prefs.getPrivacy().isShowOnlinePresence()
				&& prefs.getPrivacy().isShowCurrentDocumentInPresence();
	}

	public record JoinPresenceResult(
			PresenceConnectionRecord selfRecord,
			boolean userNewlyEnteredRoom,
			CollaboratorPresenceView selfView,
			List<CollaboratorPresenceView> collaborators,
			Set<String> roomConnectionIds) {
	}

	public record LeavePresenceResult(
			PresenceConnectionRecord removedRecord,
			String previousDocumentId,
			boolean userFullyOfflineInRoom,
			List<CollaboratorPresenceView> remainingCollaborators,
			List<DocumentViewerView> remainingDocumentViewers,
			Set<String> remainingRoomConnectionIds) {
	}

	public record ActivityUpdateResult(
			String roomId,
			CollaboratorPresenceView updatedUser,
			List<CollaboratorPresenceView> collaborators,
			Set<String> roomConnectionIds) {
	}

	public record DocumentViewChangeResult(
			String roomId,
			String documentId,
			String previousDocumentId,
			List<DocumentViewerView> currentDocumentViewers,
			List<DocumentViewerView> previousDocumentViewers,
			List<CollaboratorPresenceView> roomCollaborators,
			Set<String> roomConnectionIds) {
	}

	public record DocumentViewStopResult(
			String roomId,
			String documentId,
			List<DocumentViewerView> remainingViewers,
			List<CollaboratorPresenceView> roomCollaborators,
			Set<String> roomConnectionIds) {
	}
}
