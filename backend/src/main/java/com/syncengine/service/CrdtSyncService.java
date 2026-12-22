package com.syncengine.service;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.dto.request.CrdtAwarenessUpdateRequest;
import com.syncengine.dto.request.CrdtJoinDocumentRequest;
import com.syncengine.dto.request.CrdtSnapshotSaveRequest;
import com.syncengine.dto.request.CrdtSyncReplyRequest;
import com.syncengine.dto.request.CrdtUpdateMessageRequest;
import com.syncengine.dto.response.CrdtProtocolMessageResponse;
import com.syncengine.dto.response.CrdtSerializedUpdateResponse;
import com.syncengine.model.CrdtDocumentMetadata;
import com.syncengine.model.CrdtSnapshot;
import com.syncengine.model.CrdtUpdateRecord;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.presence.manager.PresenceColorAssigner;
import com.syncengine.security.UserPrincipal;
import com.syncengine.service.CrdtPersistenceService.PersistedUpdateResult;
import com.syncengine.service.CrdtPersistenceService.RecoveryState;
import com.syncengine.util.DateTimeUtil;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

@Service
public class CrdtSyncService {

	private static final Logger log = LoggerFactory.getLogger(CrdtSyncService.class);

	public static final int MAX_UPDATE_BYTES = 256 * 1024;
	public static final int MAX_SNAPSHOT_BYTES = 2 * 1024 * 1024;
	public static final int MAX_STATE_VECTOR_BYTES = 32 * 1024;
	public static final int MAX_AWARENESS_BYTES = 16 * 1024;

	private final WorkspaceFileService workspaceFileService;
	private final CrdtPersistenceService crdtPersistenceService;
	private final DateTimeUtil dateTimeUtil;
	private ObjectProvider<WorkspaceAuthorizationService> authorizationServiceProvider;
	private ObjectProvider<SyncPerformanceMetrics> metricsProvider;

	public CrdtSyncService(
			WorkspaceFileService workspaceFileService,
			CrdtPersistenceService crdtPersistenceService,
			DateTimeUtil dateTimeUtil) {
		this.workspaceFileService = workspaceFileService;
		this.crdtPersistenceService = crdtPersistenceService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@Autowired(required = false)
	public void setAuthorizationServiceProvider(
			ObjectProvider<WorkspaceAuthorizationService> authorizationServiceProvider) {
		this.authorizationServiceProvider = authorizationServiceProvider;
	}

	@Autowired(required = false)
	public void setMetricsProvider(ObjectProvider<SyncPerformanceMetrics> metricsProvider) {
		this.metricsProvider = metricsProvider;
	}

	private boolean canEditWorkspace(String workspaceId, String userId) {
		if (authorizationServiceProvider == null) {
			return true;
		}
		WorkspaceAuthorizationService auth = authorizationServiceProvider.getIfAvailable();
		if (auth == null) {
			return true;
		}
		try {
			auth.requireEditorAccess(workspaceId, userId);
			return true;
		} catch (AccessDeniedException ex) {
			return false;
		}
	}

	private void requireEditorIfConfigured(String workspaceId, String userId) {
		if (authorizationServiceProvider == null) {
			return;
		}
		WorkspaceAuthorizationService auth = authorizationServiceProvider.getIfAvailable();
		if (auth != null) {
			auth.requireEditorAccess(workspaceId, userId);
		}
	}

	public JoinResult joinDocument(
			String workspaceId,
			String fileId,
			UserPrincipal principal,
			CrdtJoinDocumentRequest request) {
		WorkspaceFile file = workspaceFileService.requireAuthorizedFile(
				workspaceId, fileId, principal.getId());
		String documentId = CrdtPersistenceService.buildDocumentId(workspaceId, file.getId());

		if (request.stateVectorBase64() != null && !request.stateVectorBase64().isBlank()) {
			decodeBase64Payload(request.stateVectorBase64(), MAX_STATE_VECTOR_BYTES, "state vector");
		}

		RecoveryState recovery = crdtPersistenceService.loadRecoveryState(workspaceId, file.getId());
		CrdtDocumentMetadata meta = recovery.metadata();
		CrdtSnapshot snapshot = recovery.latestSnapshot();
		List<CrdtUpdateRecord> updates = recovery.pendingUpdates();

		String seedContent = null;
		if (snapshot == null
				&& updates.isEmpty()
				&& !meta.isInitialized()
				&& file.getContent() != null
				&& !file.getContent().isEmpty()) {
			if (canEditWorkspace(workspaceId, principal.getId())) {
				if (crdtPersistenceService.claimInitialSeedOwnership(workspaceId, file.getId())) {
					seedContent = file.getContent();
				}
			} else {
				// Viewers receive initial file content transiently without claiming seed ownership
				seedContent = file.getContent();
			}
		}

		String snapshotBase64 = snapshot != null
				? Base64.getEncoder().encodeToString(snapshot.getSnapshotPayload())
				: null;
		long snapshotVersion = snapshot != null ? snapshot.getSnapshotVersion() : 0L;
		long snapshotBaseSequence = snapshot != null ? snapshot.getBaseSequence() : 0L;

		List<CrdtSerializedUpdateResponse> serializedUpdates = updates.stream()
				.map(record -> new CrdtSerializedUpdateResponse(
						record.getSequence(),
						record.getUpdateId(),
						Base64.getEncoder().encodeToString(record.getUpdatePayload())))
				.toList();

		Instant now = dateTimeUtil.nowUtc();
		CrdtProtocolMessageResponse syncResponse = CrdtProtocolMessageResponse.syncResponse(
				documentId,
				workspaceId,
				file.getId(),
				request.clientSessionId(),
				snapshotBase64,
				snapshotVersion,
				snapshotBaseSequence,
				serializedUpdates,
				meta.getUpdateSequence(),
				seedContent,
				now);

		CrdtProtocolMessageResponse peerSyncRequest =
				(request.stateVectorBase64() != null && !request.stateVectorBase64().isBlank())
						? CrdtProtocolMessageResponse.syncRequest(
								documentId,
								workspaceId,
								file.getId(),
								principal.getId(),
								principal.getDisplayUsername(),
								request.clientSessionId(),
								request.stateVectorBase64(),
								now)
						: null;

		return new JoinResult(syncResponse, peerSyncRequest);
	}

	private WorkspaceFile requireAuthorizedFileFast(String workspaceId, String fileId, String userId) {
		WorkspaceFile cached = workspaceFileService.requireAuthorizedFileCached(workspaceId, fileId, userId);
		return cached != null ? cached : workspaceFileService.requireAuthorizedFile(workspaceId, fileId, userId);
	}

	public ValidatedUpdatePayload authorizeAndDecodeUpdate(
			String workspaceId,
			String fileId,
			UserPrincipal principal,
			CrdtUpdateMessageRequest request) {
		WorkspaceFile file = requireAuthorizedFileFast(workspaceId, fileId, principal.getId());
		String documentId = CrdtPersistenceService.buildDocumentId(workspaceId, file.getId());
		try {
			requireEditorIfConfigured(workspaceId, principal.getId());
		} catch (AccessDeniedException ex) {
			CrdtProtocolMessageResponse errorResponse = CrdtProtocolMessageResponse.error(
					documentId,
					workspaceId,
					file.getId(),
					request.clientSessionId(),
					request.updateId(),
					"FORBIDDEN",
					"Read-only collaborators cannot modify this document",
					dateTimeUtil.nowUtc());
			return new ValidatedUpdatePayload(file.getId(), null, errorResponse);
		}
		byte[] decodedBytes = decodeBase64Payload(
				request.updatePayloadBase64(), MAX_UPDATE_BYTES, "CRDT update");
		return new ValidatedUpdatePayload(file.getId(), decodedBytes, null);
	}

	public ValidatedSnapshotPayload authorizeAndDecodeSnapshot(
			String workspaceId,
			String fileId,
			UserPrincipal principal,
			CrdtSnapshotSaveRequest request) {
		WorkspaceFile file = requireAuthorizedFileFast(workspaceId, fileId, principal.getId());
		String documentId = CrdtPersistenceService.buildDocumentId(workspaceId, file.getId());
		try {
			requireEditorIfConfigured(workspaceId, principal.getId());
		} catch (AccessDeniedException ex) {
			CrdtProtocolMessageResponse err = CrdtProtocolMessageResponse.error(
					documentId,
					workspaceId,
					file.getId(),
					request.clientSessionId(),
					null,
					"FORBIDDEN",
					"Read-only collaborators cannot save document snapshots",
					dateTimeUtil.nowUtc());
			return new ValidatedSnapshotPayload(file.getId(), null, null, err);
		}
		byte[] snapshotBytes = decodeBase64Payload(
				request.snapshotPayloadBase64(), MAX_SNAPSHOT_BYTES, "CRDT snapshot");
		byte[] stateVectorBytes = (request.stateVectorBase64() != null && !request.stateVectorBase64().isBlank())
				? decodeBase64Payload(request.stateVectorBase64(), MAX_STATE_VECTOR_BYTES, "state vector")
				: null;
		return new ValidatedSnapshotPayload(file.getId(), snapshotBytes, stateVectorBytes, null);
	}

	public UpdateHandlingResult handleDocumentUpdate(
			String workspaceId,
			String fileId,
			UserPrincipal principal,
			CrdtUpdateMessageRequest request) {
		ValidatedUpdatePayload validated =
				authorizeAndDecodeUpdate(workspaceId, fileId, principal, request);
		if (validated.errorResponse() != null) {
			return new UpdateHandlingResult(null, null, validated.errorResponse());
		}
		String resolvedFileId = validated.resolvedFileId();
		String documentId = CrdtPersistenceService.buildDocumentId(workspaceId, resolvedFileId);
		Instant now = dateTimeUtil.nowUtc();
		byte[] decodedBytes = validated.decodedBytes();

		long startedNanos = System.nanoTime();
		try {
			PersistedUpdateResult persisted = crdtPersistenceService.appendUpdate(
					workspaceId,
					resolvedFileId,
					request.updateId(),
					decodedBytes,
					principal.getId(),
					request.clientSessionId());

			CrdtUpdateRecord record = persisted.record();
			if (metricsProvider != null) {
				long elapsedNanos = System.nanoTime() - startedNanos;
				metricsProvider.ifAvailable(m -> m.recordCrdtProcessNanos(elapsedNanos, 1));
			}
			CrdtProtocolMessageResponse ack = CrdtProtocolMessageResponse.syncComplete(
					documentId,
					workspaceId,
					resolvedFileId,
					request.clientSessionId(),
					record.getUpdateId(),
					record.getSequence(),
					persisted.latestSnapshotVersion(),
					persisted.snapshotRecommended(),
					now);

			CrdtProtocolMessageResponse relay = persisted.duplicate()
					? null
					: CrdtProtocolMessageResponse.documentUpdate(
							documentId,
							workspaceId,
							resolvedFileId,
							principal.getId(),
							principal.getDisplayUsername(),
							request.clientSessionId(),
							null,
							record.getUpdateId(),
							record.getSequence(),
							request.updatePayloadBase64(),
							now);

			return new UpdateHandlingResult(ack, relay, null);
		} catch (DataAccessException ex) {
			if (metricsProvider != null) {
				metricsProvider.ifAvailable(SyncPerformanceMetrics::recordPersistenceFailure);
			}
			log.error(
					"Failed to persist CRDT update {} for document {} in workspace {}",
					request.updateId(),
					documentId,
					workspaceId,
					ex);
			CrdtProtocolMessageResponse errorResponse = CrdtProtocolMessageResponse.error(
					documentId,
					workspaceId,
					resolvedFileId,
					request.clientSessionId(),
					request.updateId(),
					"PERSISTENCE_FAILED",
					"Failed to persist CRDT update. Local state retained for retry.",
					now);
			return new UpdateHandlingResult(null, null, errorResponse);
		}
	}

	public Optional<CrdtProtocolMessageResponse> handleSyncReply(
			String workspaceId,
			String fileId,
			UserPrincipal principal,
			CrdtSyncReplyRequest request) {
		WorkspaceFile file = requireAuthorizedFileFast(workspaceId, fileId, principal.getId());
		requireEditorIfConfigured(workspaceId, principal.getId());
		String documentId = CrdtPersistenceService.buildDocumentId(workspaceId, file.getId());

		byte[] diffBytes = decodeBase64Payload(
				request.diffUpdateBase64(), MAX_SNAPSHOT_BYTES, "sync diff");
		if (diffBytes.length == 0) {
			return Optional.empty();
		}

		// Peer diff reply routes directly to requesting session; authoritative changes persist via /update
		return Optional.of(CrdtProtocolMessageResponse.documentUpdate(
				documentId,
				workspaceId,
				file.getId(),
				principal.getId(),
				principal.getDisplayUsername(),
				request.clientSessionId(),
				request.targetClientSessionId(),
				"sync-diff",
				0L,
				request.diffUpdateBase64(),
				dateTimeUtil.nowUtc()));
	}

	public Optional<CrdtProtocolMessageResponse> handleSnapshotSave(
			String workspaceId,
			String fileId,
			UserPrincipal principal,
			CrdtSnapshotSaveRequest request) {
		WorkspaceFile file = requireAuthorizedFileFast(workspaceId, fileId, principal.getId());
		String documentId = CrdtPersistenceService.buildDocumentId(workspaceId, file.getId());
		try {
			requireEditorIfConfigured(workspaceId, principal.getId());
		} catch (AccessDeniedException ex) {
			return Optional.of(CrdtProtocolMessageResponse.error(
					documentId,
					workspaceId,
					file.getId(),
					request.clientSessionId(),
					null,
					"FORBIDDEN",
					"Read-only collaborators cannot save document snapshots",
					dateTimeUtil.nowUtc()));
		}

		byte[] snapshotBytes = decodeBase64Payload(
				request.snapshotPayloadBase64(), MAX_SNAPSHOT_BYTES, "CRDT snapshot");
		byte[] stateVectorBytes = (request.stateVectorBase64() != null && !request.stateVectorBase64().isBlank())
				? decodeBase64Payload(request.stateVectorBase64(), MAX_STATE_VECTOR_BYTES, "state vector")
				: null;

		try {
			return crdtPersistenceService.saveSnapshotAndCompact(
							workspaceId,
							file.getId(),
							request.baseSequence(),
							snapshotBytes,
							stateVectorBytes,
							principal.getId())
					.map(saved -> CrdtProtocolMessageResponse.snapshotSaved(
							documentId,
							workspaceId,
							file.getId(),
							principal.getId(),
							principal.getDisplayUsername(),
							request.clientSessionId(),
							saved.getSnapshotVersion(),
							saved.getBaseSequence(),
							dateTimeUtil.nowUtc()));
		} catch (DataAccessException ex) {
			if (metricsProvider != null) {
				metricsProvider.ifAvailable(SyncPerformanceMetrics::recordPersistenceFailure);
			}
			log.error("Failed to save CRDT snapshot for document {}", documentId, ex);
			return Optional.of(CrdtProtocolMessageResponse.error(
					documentId,
					workspaceId,
					file.getId(),
					request.clientSessionId(),
					null,
					"SNAPSHOT_FAILED",
					"Failed to persist CRDT snapshot.",
					dateTimeUtil.nowUtc()));
		}
	}

	public Optional<CrdtProtocolMessageResponse> handleAwarenessUpdate(
			String workspaceId,
			String fileId,
			UserPrincipal principal,
			CrdtAwarenessUpdateRequest request) {
		WorkspaceFile file = requireAuthorizedFileFast(workspaceId, fileId, principal.getId());
		decodeBase64Payload(request.awarenessPayloadBase64(), MAX_AWARENESS_BYTES, "awareness update");
		String documentId = CrdtPersistenceService.buildDocumentId(workspaceId, file.getId());
		String color = PresenceColorAssigner.colorForUserId(principal.getId());
		String targetSession = (request.targetClientSessionId() != null && !request.targetClientSessionId().isBlank())
				? request.targetClientSessionId()
				: null;
		return Optional.of(CrdtProtocolMessageResponse.awarenessUpdate(
				documentId,
				workspaceId,
				file.getId(),
				principal.getId(),
				principal.getDisplayUsername(),
				request.clientSessionId(),
				targetSession,
				request.awarenessPayloadBase64(),
				color,
				dateTimeUtil.nowUtc()));
	}

	private byte[] decodeBase64Payload(String rawBase64, int maxBytes, String label) {
		byte[] decoded;
		try {
			decoded = Base64.getDecoder().decode(rawBase64);
		} catch (IllegalArgumentException ex) {
			throw new IllegalArgumentException("Malformed Base64 encoding for " + label);
		}
		if (decoded.length == 0) {
			throw new IllegalArgumentException("Empty payload for " + label);
		}
		if (decoded.length > maxBytes) {
			throw new IllegalArgumentException(
					"Payload size exceeds maximum allowed bytes (" + maxBytes + ") for " + label);
		}
		return decoded;
	}

	public record JoinResult(
			CrdtProtocolMessageResponse syncResponse,
			CrdtProtocolMessageResponse peerSyncRequest) {
	}

	public record UpdateHandlingResult(
			CrdtProtocolMessageResponse ackResponse,
			CrdtProtocolMessageResponse relayMessage,
			CrdtProtocolMessageResponse errorResponse) {
	}

	public record ValidatedUpdatePayload(
			String resolvedFileId,
			byte[] decodedBytes,
			CrdtProtocolMessageResponse errorResponse) {
	}

	public record ValidatedSnapshotPayload(
			String resolvedFileId,
			byte[] snapshotBytes,
			byte[] stateVectorBytes,
			CrdtProtocolMessageResponse errorResponse) {
	}
}
