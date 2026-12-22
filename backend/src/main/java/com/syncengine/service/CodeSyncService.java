package com.syncengine.service;

import com.syncengine.dto.request.CodeSyncMessageRequest;
import com.syncengine.dto.response.CodeSyncEventResponse;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.security.UserPrincipal;
import com.syncengine.util.DateTimeUtil;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Coordinates real-time file synchronization across WebSocket sessions.
 * Designed as an isolated boundary so Phase 7 can swap in CRDT state merging
 * without changing REST file persistence or WebSocket security.
 */
@Service
public class CodeSyncService {

	private static final Logger log = LoggerFactory.getLogger(CodeSyncService.class);

	private final Map<String, LiveSyncState> syncStatesByFile = new ConcurrentHashMap<>();

	private final WorkspaceFileService workspaceFileService;
	private final DateTimeUtil dateTimeUtil;

	public CodeSyncService(WorkspaceFileService workspaceFileService, DateTimeUtil dateTimeUtil) {
		this.workspaceFileService = workspaceFileService;
		this.dateTimeUtil = dateTimeUtil;
	}

	public Optional<CodeSyncEventResponse> processSyncUpdate(
			String workspaceId,
			UserPrincipal principal,
			CodeSyncMessageRequest request) {
		WorkspaceFile persistedFile = workspaceFileService.requireAuthorizedFile(
				workspaceId, request.fileId(), principal.getId());

		String key = stateKey(workspaceId, persistedFile.getId());
		LiveSyncState state = syncStatesByFile.computeIfAbsent(
				key,
				ignored -> new LiveSyncState(persistedFile.getRevision(), persistedFile.getContent()));

		synchronized (state) {
			if (persistedFile.getRevision() > state.revision) {
				state.revision = persistedFile.getRevision();
			}

			if (request.baseRevision() != null
					&& request.baseRevision() < state.revision
					&& !request.clientSessionId().equals(state.lastSenderSessionId)) {
				log.debug(
						"Ignored stale sync update for file {} in workspace {} (baseRevision={}, current={})",
						persistedFile.getId(),
						workspaceId,
						request.baseRevision(),
						state.revision);
				return Optional.empty();
			}

			if (Objects.equals(state.lastContent, request.content())) {
				return Optional.empty();
			}

			state.revision = state.revision + 1;
			state.lastContent = request.content();
			state.lastSenderSessionId = request.clientSessionId();

			return Optional.of(new CodeSyncEventResponse(
					workspaceId,
					persistedFile.getId(),
					request.content(),
					state.revision,
					principal.getId(),
					principal.getDisplayUsername(),
					request.clientSessionId(),
					dateTimeUtil.nowUtc()));
		}
	}

	public void syncFromPersistedSave(String workspaceId, String fileId, long persistedRevision, String content) {
		String key = stateKey(workspaceId, fileId);
		LiveSyncState state = syncStatesByFile.computeIfAbsent(
				key,
				ignored -> new LiveSyncState(persistedRevision, content));
		synchronized (state) {
			state.revision = Math.max(state.revision, persistedRevision);
			state.lastContent = content;
			state.lastSenderSessionId = null;
		}
	}

	public void evictFiles(String workspaceId, Collection<String> fileIds) {
		for (String fileId : fileIds) {
			syncStatesByFile.remove(stateKey(workspaceId, fileId));
		}
	}

	private String stateKey(String workspaceId, String fileId) {
		return workspaceId + ":" + fileId;
	}

	private static final class LiveSyncState {
		private long revision;
		private String lastContent;
		private String lastSenderSessionId;

		private LiveSyncState(long revision, String lastContent) {
			this.revision = revision;
			this.lastContent = lastContent;
		}
	}
}
