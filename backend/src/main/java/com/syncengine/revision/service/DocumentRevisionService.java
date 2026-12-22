package com.syncengine.revision.service;

import com.syncengine.activity.service.WorkspaceActivityService;
import com.syncengine.collaboration.persistence.model.RgaDocumentEntity;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService.RecoveredDocumentState;
import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.collaboration.service.DocumentCollaborationManager.ServerRestorationResult;
import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.model.User;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.redis.service.InstanceIdentityService;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.revision.dto.CreateRevisionCheckpointRequest;
import com.syncengine.revision.dto.RestoreRevisionRequest;
import com.syncengine.revision.dto.RestoreRevisionResponse;
import com.syncengine.revision.dto.RevisionDetailResponse;
import com.syncengine.revision.dto.RevisionDiffResponse;
import com.syncengine.revision.dto.RevisionPageResponse;
import com.syncengine.revision.dto.RevisionSummaryResponse;
import com.syncengine.revision.model.DocumentRevisionEntity;
import com.syncengine.revision.model.RevisionAuthorType;
import com.syncengine.revision.model.RevisionType;
import com.syncengine.revision.repository.DocumentRevisionRepository;
import com.syncengine.revision.repository.DocumentRevisionRepository.SummaryView;
import com.syncengine.service.WorkspaceAuthorizationService;
import com.syncengine.service.WorkspaceFileEventPublisher;
import com.syncengine.util.DateTimeUtil;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Coordinates durable immutable document revisions in MongoDB, automatic activity-based
 * revision checkpointing, line-level comparisons, and CRDT-safe document restoration.
 */
@Service
public class DocumentRevisionService {

	private static final Logger log = LoggerFactory.getLogger(DocumentRevisionService.class);
	private static final int MAX_PAGE_SIZE = 100;
	private static final int MAX_MESSAGE_LENGTH = 240;

	private final DocumentRevisionRepository revisionRepository;
	private final WorkspaceFileRepository workspaceFileRepository;
	private final UserRepository userRepository;
	private final WorkspaceAuthorizationService authorizationService;
	private final RgaPersistenceService rgaPersistenceService;
	private final RevisionDiffService diffService;
	private final MongoTemplate mongoTemplate;
	private final DateTimeUtil dateTimeUtil;

	private final int autoOpThreshold;
	private final long inactivityMs;
	private final long maxIntervalMs;

	private ObjectProvider<DocumentCollaborationManager> collaborationManagerProvider;
	private ObjectProvider<WorkspaceFileEventPublisher> eventPublisherProvider;
	private ObjectProvider<InstanceIdentityService> instanceIdentityProvider;
	private ObjectProvider<WorkspaceActivityService> activityServiceProvider;

	private final ConcurrentHashMap<String, RevisionActivityState> pendingActivityByDoc =
			new ConcurrentHashMap<>();

	@Autowired
	public DocumentRevisionService(
			DocumentRevisionRepository revisionRepository,
			WorkspaceFileRepository workspaceFileRepository,
			UserRepository userRepository,
			WorkspaceAuthorizationService authorizationService,
			RgaPersistenceService rgaPersistenceService,
			RevisionDiffService diffService,
			MongoTemplate mongoTemplate,
			DateTimeUtil dateTimeUtil,
			@Value("${app.revisions.auto-op-threshold:15}") int autoOpThreshold,
			@Value("${app.revisions.inactivity-ms:12000}") long inactivityMs,
			@Value("${app.revisions.max-interval-ms:45000}") long maxIntervalMs) {
		this.revisionRepository = revisionRepository;
		this.workspaceFileRepository = workspaceFileRepository;
		this.userRepository = userRepository;
		this.authorizationService = authorizationService;
		this.rgaPersistenceService = rgaPersistenceService;
		this.diffService = diffService;
		this.mongoTemplate = mongoTemplate;
		this.dateTimeUtil = dateTimeUtil;
		this.autoOpThreshold = Math.max(1, autoOpThreshold);
		this.inactivityMs = Math.max(500L, inactivityMs);
		this.maxIntervalMs = Math.max(1000L, maxIntervalMs);
	}

	@Autowired(required = false)
	public void setCollaborationManagerProvider(
			ObjectProvider<DocumentCollaborationManager> collaborationManagerProvider) {
		this.collaborationManagerProvider = collaborationManagerProvider;
	}

	@Autowired(required = false)
	public void setEventPublisherProvider(
			ObjectProvider<WorkspaceFileEventPublisher> eventPublisherProvider) {
		this.eventPublisherProvider = eventPublisherProvider;
	}

	@Autowired(required = false)
	public void setInstanceIdentityProvider(
			ObjectProvider<InstanceIdentityService> instanceIdentityProvider) {
		this.instanceIdentityProvider = instanceIdentityProvider;
	}

	@Autowired(required = false)
	public void setActivityServiceProvider(
			ObjectProvider<WorkspaceActivityService> activityServiceProvider) {
		this.activityServiceProvider = activityServiceProvider;
	}

	private ObjectProvider<com.syncengine.service.CrdtPersistenceService> crdtPersistenceServiceProvider;
	private ObjectProvider<com.syncengine.service.YjsDistributedRelayService> yjsRelayServiceProvider;
	private ObjectProvider<com.syncengine.websocket.room.RoomManager> roomManagerProvider;

	@Autowired(required = false)
	public void setCrdtPersistenceServiceProvider(
			ObjectProvider<com.syncengine.service.CrdtPersistenceService> crdtPersistenceServiceProvider) {
		this.crdtPersistenceServiceProvider = crdtPersistenceServiceProvider;
	}

	@Autowired(required = false)
	public void setYjsRelayServiceProvider(
			ObjectProvider<com.syncengine.service.YjsDistributedRelayService> yjsRelayServiceProvider) {
		this.yjsRelayServiceProvider = yjsRelayServiceProvider;
	}

	@Autowired(required = false)
	public void setRoomManagerProvider(
			ObjectProvider<com.syncengine.websocket.room.RoomManager> roomManagerProvider) {
		this.roomManagerProvider = roomManagerProvider;
	}

	public static String buildDocumentId(String workspaceId, String fileId) {
		return workspaceId + ":" + fileId;
	}

	/**
	 * Creates immutable Revision #1 ({@link RevisionType#INITIAL}) when a file is created.
	 */
	public Optional<RevisionSummaryResponse> recordInitialRevision(
			WorkspaceFile file,
			String actorUserId,
			String actorUsername) {
		if (file == null || file.getType() != WorkspaceFileType.FILE) {
			return Optional.empty();
		}
		String docId = buildDocumentId(file.getWorkspaceId(), file.getId());
		if (revisionRepository.existsByDocumentId(docId)) {
			return revisionRepository.findTopByDocumentIdOrderByRevisionNumberDesc(docId)
					.map(this::toSummary);
		}
		String initialContent = file.getContent() != null ? file.getContent() : "";
		AuthorInfo author = resolveAuthor(actorUserId, actorUsername);
		return persistNewRevisionIfChanged(
				file.getWorkspaceId(),
				file.getId(),
				author,
				RevisionType.INITIAL,
				"Initial document creation",
				initialContent,
				initialContent.length(),
				0L,
				file.getRevision(),
				0,
				null,
				null,
				false);
	}

	/**
	 * Invoked only after MongoDB durability confirmation for newly persisted CRDT operations.
	 * Never records unacknowledged or failed operations as durable revisions.
	 */
	public void onPersistedOperations(
			String workspaceId,
			String fileId,
			String actorUserId,
			int newlyPersistedCount,
			long serverSequence,
			long snapshotVersion,
			Supplier<String> visibleTextSupplier) {
		if (newlyPersistedCount <= 0 || workspaceId == null || fileId == null) {
			return;
		}
		String docId = buildDocumentId(workspaceId, fileId);
		Instant now = dateTimeUtil.nowUtc();

		RevisionActivityState updated = pendingActivityByDoc.compute(docId, (ignored, existing) -> {
			if (existing == null) {
				return new RevisionActivityState(
						workspaceId,
						fileId,
						actorUserId,
						newlyPersistedCount,
						serverSequence,
						snapshotVersion,
						now,
						now);
			}
			return existing.accumulate(actorUserId, newlyPersistedCount, serverSequence, snapshotVersion, now);
		});

		boolean hitOpThreshold = updated.opCount() >= autoOpThreshold;
		boolean hitMaxInterval = now.toEpochMilli() - updated.firstPendingAt().toEpochMilli() >= maxIntervalMs;
		if (hitOpThreshold || hitMaxInterval) {
			tryFlushActivityRevision(docId, visibleTextSupplier);
		}
	}

	/**
	 * Hooks explicit/debounced REST saves into revision tracking using deduplication so unchanged
	 * saves never create spam revisions.
	 */
	public void onPersistedRestSave(
			WorkspaceFile savedFile,
			String actorUserId,
			String actorUsername) {
		if (savedFile == null || savedFile.getType() != WorkspaceFileType.FILE) {
			return;
		}
		String docId = buildDocumentId(savedFile.getWorkspaceId(), savedFile.getId());
		if (!revisionRepository.existsByDocumentId(docId)) {
			recordInitialRevision(savedFile, actorUserId, actorUsername);
			pendingActivityByDoc.remove(docId);
			return;
		}

		RevisionActivityState state = pendingActivityByDoc.get(docId);
		Instant now = dateTimeUtil.nowUtc();
		boolean shouldCheckpoint = state != null && state.opCount() > 0;
		if (!shouldCheckpoint) {
			Optional<DocumentRevisionEntity> latest =
					revisionRepository.findTopByDocumentIdOrderByRevisionNumberDesc(docId);
			String currentText = savedFile.getContent() != null ? savedFile.getContent() : "";
			String currentHash = sha256Hex(currentText);
			if (latest.isPresent() && !currentHash.equals(latest.get().getContentSha256())) {
				shouldCheckpoint = true;
			}
		}

		if (shouldCheckpoint) {
			String content = savedFile.getContent() != null ? savedFile.getContent() : "";
			AuthorInfo author = resolveAuthor(actorUserId, actorUsername);
			int opCount = state != null ? Math.max(1, state.opCount()) : 1;
			long seq = state != null ? state.lastServerSequence() : content.length();
			long snapVer = state != null ? state.lastSnapshotVersion() : 0L;
			Optional<RevisionSummaryResponse> created = persistNewRevisionIfChanged(
					savedFile.getWorkspaceId(),
					savedFile.getId(),
					author,
					RevisionType.AUTO,
					buildAutoMessage(author),
					content,
					seq,
					snapVer,
					savedFile.getRevision(),
					opCount,
					null,
					null,
					false);
			if (created.isPresent() || state != null) {
				pendingActivityByDoc.remove(docId, state);
			}
			created.ifPresent(rev -> withActivity(act -> act.recordRevisionCreated(
					savedFile.getWorkspaceId(),
					savedFile.getId(),
					savedFile.getName(),
					rev.revisionNumber(),
					rev.id(),
					actorUserId,
					actorUsername,
					false)));
		}
	}

	@Scheduled(fixedDelayString = "${app.revisions.flush-interval-ms:3000}")
	public void flushIdleRevisions() {
		if (pendingActivityByDoc.isEmpty()) {
			return;
		}
		Instant now = dateTimeUtil.nowUtc();
		for (var entry : pendingActivityByDoc.entrySet()) {
			RevisionActivityState state = entry.getValue();
			if (state.opCount() <= 0) {
				continue;
			}
			long idleElapsed = now.toEpochMilli() - state.lastActivityAt().toEpochMilli();
			long totalElapsed = now.toEpochMilli() - state.firstPendingAt().toEpochMilli();
			if (idleElapsed >= inactivityMs || totalElapsed >= maxIntervalMs) {
				tryFlushActivityRevision(entry.getKey(), null);
			}
		}
	}

	public RevisionPageResponse getRevisionHistory(
			String workspaceId,
			String fileId,
			String actorUserId,
			int page,
			int size) {
		authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		WorkspaceFile file = requireFile(workspaceId, fileId);
		ensureInitialRevisionBackfillIfNeeded(file);

		int safePage = Math.max(0, page);
		int safeSize = Math.min(MAX_PAGE_SIZE, Math.max(1, size));
		PageRequest pageable = PageRequest.of(
				safePage, safeSize, Sort.by(Sort.Direction.DESC, "revisionNumber"));
		Page<SummaryView> result = revisionRepository.findSummariesByWorkspaceIdAndFileId(
				workspaceId, file.getId(), pageable);

		List<RevisionSummaryResponse> summaries = result.getContent().stream()
				.map(this::toSummary)
				.toList();
		return new RevisionPageResponse(
				summaries,
				result.getNumber(),
				result.getSize(),
				result.getTotalElements(),
				result.getTotalPages(),
				result.hasNext());
	}

	public RevisionDetailResponse getRevisionDetail(
			String workspaceId,
			String fileId,
			String revisionId,
			String actorUserId) {
		authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		WorkspaceFile file = requireFile(workspaceId, fileId);
		DocumentRevisionEntity revision = requireScopedRevision(workspaceId, file.getId(), revisionId);
		boolean intact = verifyIntegrity(revision);
		return toDetail(revision, intact);
	}

	public RevisionDiffResponse compareRevisions(
			String workspaceId,
			String fileId,
			String baseRevisionId,
			String targetRevisionId,
			String actorUserId) {
		authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		WorkspaceFile file = requireFile(workspaceId, fileId);
		if (baseRevisionId == null || baseRevisionId.isBlank()
				|| targetRevisionId == null || targetRevisionId.isBlank()) {
			throw new IllegalArgumentException("Both baseRevisionId and targetRevisionId are required");
		}
		DocumentRevisionEntity base = requireScopedRevision(workspaceId, file.getId(), baseRevisionId);
		DocumentRevisionEntity target = requireScopedRevision(workspaceId, file.getId(), targetRevisionId);
		if (!verifyIntegrity(base) || !verifyIntegrity(target)) {
			throw new IllegalStateException("One or more stored revision snapshots failed integrity verification");
		}
		return diffService.compare(
				toSummary(base),
				base.getContent() != null ? base.getContent() : "",
				toSummary(target),
				target.getContent() != null ? target.getContent() : "");
	}

	public RevisionSummaryResponse createManualCheckpoint(
			String workspaceId,
			String fileId,
			String actorUserId,
			String actorUsername,
			CreateRevisionCheckpointRequest request) {
		authorizationService.requireEditorAccess(workspaceId, actorUserId);
		WorkspaceFile file = requireFile(workspaceId, fileId);
		ensureInitialRevisionBackfillIfNeeded(file);

		AuthorInfo author = resolveAuthor(actorUserId, actorUsername);
		String customMessage = sanitizeMessage(request != null ? request.message() : null);
		String effectiveMessage = customMessage != null
				? customMessage
				: "Checkpoint by " + author.displayName();

		LiveDocumentSnapshot live = resolveAuthoritativeLiveContent(file);
		String docId = buildDocumentId(workspaceId, file.getId());
		String contentHash = sha256Hex(live.content());

		// Avoid duplicate manual checkpoints if content AND normalized message match the newest revision
		Optional<DocumentRevisionEntity> latestOpt =
				revisionRepository.findTopByDocumentIdOrderByRevisionNumberDesc(docId);
		if (latestOpt.isPresent()) {
			DocumentRevisionEntity latest = latestOpt.get();
			boolean sameContent = contentHash.equals(latest.getContentSha256());
			boolean sameMessage = effectiveMessage.equals(latest.getMessage());
			if (sameContent && (sameMessage || customMessage == null) && latest.getType() == RevisionType.MANUAL) {
				return toSummary(latest);
			}
		}

		RevisionSummaryResponse saved = persistNewRevisionIfChanged(
				workspaceId,
				file.getId(),
				author,
				RevisionType.MANUAL,
				effectiveMessage,
				live.content(),
				live.crdtSequence(),
				live.snapshotVersion(),
				file.getRevision(),
				pendingActivityByDoc.containsKey(docId)
						? Math.max(1, pendingActivityByDoc.get(docId).opCount())
						: 0,
				null,
				null,
				true)
				.orElseThrow(() -> new IllegalStateException("Failed to persist manual revision checkpoint"));

		pendingActivityByDoc.remove(docId);
		withActivity(act -> act.recordRevisionCreated(
				workspaceId,
				file.getId(),
				file.getName(),
				saved.revisionNumber(),
				saved.id(),
				actorUserId,
				actorUsername,
				true));
		return saved;
	}

	public RestoreRevisionResponse restoreRevision(
			String workspaceId,
			String fileId,
			String revisionId,
			String actorUserId,
			String actorUsername,
			RestoreRevisionRequest request) {
		authorizationService.requireEditorAccess(workspaceId, actorUserId);
		WorkspaceFile file = requireFile(workspaceId, fileId);
		DocumentRevisionEntity target = requireScopedRevision(workspaceId, file.getId(), revisionId);
		if (!verifyIntegrity(target)) {
			throw new IllegalStateException("Target revision snapshot failed integrity verification");
		}
		ensureInitialRevisionBackfillIfNeeded(file);

		String targetContent = target.getContent() != null ? target.getContent() : "";
		AuthorInfo author = resolveAuthor(actorUserId, actorUsername);
		String docId = buildDocumentId(workspaceId, file.getId());

		// Step 1: Preserve live state in a safety checkpoint before applying restoration operations
		LiveDocumentSnapshot preRestoreLive = resolveAuthoritativeLiveContent(file);
		RevisionSummaryResponse safetyCheckpoint = null;
		Optional<DocumentRevisionEntity> latestBeforeOpt =
				revisionRepository.findTopByDocumentIdOrderByRevisionNumberDesc(docId);
		String preRestoreHash = sha256Hex(preRestoreLive.content());
		if (latestBeforeOpt.isEmpty() || !preRestoreHash.equals(latestBeforeOpt.get().getContentSha256())) {
			safetyCheckpoint = persistNewRevisionIfChanged(
					workspaceId,
					file.getId(),
					author,
					RevisionType.AUTO,
					"Pre-restore snapshot before restoring Revision #" + target.getRevisionNumber(),
					preRestoreLive.content(),
					preRestoreLive.crdtSequence(),
					preRestoreLive.snapshotVersion(),
					file.getRevision(),
					pendingActivityByDoc.containsKey(docId)
							? Math.max(1, pendingActivityByDoc.get(docId).opCount())
							: 1,
					null,
					null,
					true)
					.orElse(null);
		}
		pendingActivityByDoc.remove(docId);

		// Step 2: Restore via existing CRDT engine & durable MongoDB pipeline
		DocumentCollaborationManager collabManager = collaborationManagerProvider != null
				? collaborationManagerProvider.getIfAvailable()
				: null;
		ServerRestorationResult restorationResult;
		if (collabManager != null) {
			restorationResult = collabManager.restoreDocumentContent(file, targetContent, actorUserId);
		} else {
			restorationResult = new ServerRestorationResult(
					List.of(),
					preRestoreLive.crdtSequence(),
					preRestoreLive.snapshotVersion(),
					targetContent);
		}

		// Step 3: Update materialized WorkspaceFile state cleanly
		file.setContent(restorationResult.resultingText());
		file.setRevision(file.getRevision() + 1L);
		file.setLastModifiedBy(actorUserId);
		file.setUpdatedAt(dateTimeUtil.nowUtc());
		WorkspaceFile updatedFile = workspaceFileRepository.save(file);
		rgaPersistenceService.synchronizeFromRestSave(updatedFile, actorUserId, false);
		com.syncengine.model.CrdtDocumentMetadata resetYjsMeta = null;
		boolean hasActiveRoomClients = false;
		if (roomManagerProvider != null) {
			com.syncengine.websocket.room.RoomManager rm = roomManagerProvider.getIfAvailable();
			if (rm != null && !rm.getRoomConnectionIds(workspaceId).isEmpty()) {
				hasActiveRoomClients = true;
			}
		}
		if (!hasActiveRoomClients && crdtPersistenceServiceProvider != null) {
			com.syncengine.service.CrdtPersistenceService yjsPersistence =
					crdtPersistenceServiceProvider.getIfAvailable();
			if (yjsPersistence != null) {
				resetYjsMeta = yjsPersistence.resetForRestoredContent(workspaceId, updatedFile.getId());
			}
		}
		if (collabManager != null) {
			collabManager.notifyFileRevisionSaved(workspaceId, updatedFile.getId(), updatedFile.getRevision());
		}

		// Step 4: Record immutable RESTORATION revision after persistence confirmed
		String customMsg = sanitizeMessage(request != null ? request.message() : null);
		String restoreMsg = customMsg != null
				? customMsg
				: "Restored to Revision #" + target.getRevisionNumber();
		RevisionSummaryResponse restoredSummary = persistNewRevisionIfChanged(
				workspaceId,
				file.getId(),
				author,
				RevisionType.RESTORATION,
				restoreMsg,
				restorationResult.resultingText(),
				restorationResult.serverSequence(),
				restorationResult.snapshotVersion(),
				updatedFile.getRevision(),
				restorationResult.generatedOperations().size(),
				target.getId(),
				target.getRevisionNumber(),
				true)
				.orElseThrow(() -> new IllegalStateException("Failed to save restoration revision metadata"));

		if (collabManager != null && !restorationResult.generatedOperations().isEmpty()) {
			collabManager.broadcastServerRestoration(
					workspaceId,
					updatedFile.getId(),
					actorUserId,
					restorationResult.generatedOperations(),
					restorationResult.serverSequence());
		}
		if (yjsRelayServiceProvider != null) {
			long restoredYjsSeq = resetYjsMeta != null ? resetYjsMeta.getUpdateSequence() : updatedFile.getRevision();
			long restoredYjsSnapshotVersion = resetYjsMeta != null ? resetYjsMeta.getLatestSnapshotVersion() : 1L;
			yjsRelayServiceProvider.ifAvailable(relay -> relay.publishLocalAndBroadcast(
					com.syncengine.dto.response.CrdtProtocolMessageResponse.documentRestored(
							buildDocumentId(workspaceId, updatedFile.getId()),
							workspaceId,
							updatedFile.getId(),
							actorUserId,
							author.displayName(),
							restoredYjsSeq,
							restoredYjsSnapshotVersion,
							restorationResult.resultingText(),
							dateTimeUtil.nowUtc()),
					actorUserId,
					null));
		}
		if (eventPublisherProvider != null) {
			eventPublisherProvider.ifAvailable(
					pub -> pub.publishFileSaved(updatedFile, actorUserId, author.displayName()));
		}
		withActivity(act -> act.recordRevisionRestored(
				workspaceId,
				updatedFile.getId(),
				updatedFile.getName(),
				target.getRevisionNumber(),
				restoredSummary.revisionNumber(),
				restoredSummary.id(),
				actorUserId,
				author.displayName()));

		return new RestoreRevisionResponse(
				restoredSummary,
				safetyCheckpoint,
				updatedFile.getRevision(),
				restorationResult.serverSequence(),
				restorationResult.generatedOperations().size(),
				restorationResult.resultingText());
	}

	public void deleteByWorkspaceId(String workspaceId) {
		revisionRepository.deleteByWorkspaceId(workspaceId);
		pendingActivityByDoc.keySet().removeIf(k -> k.startsWith(workspaceId + ":"));
	}

	public void deleteByWorkspaceIdAndFileIds(String workspaceId, Collection<String> fileIds) {
		if (fileIds == null || fileIds.isEmpty()) {
			return;
		}
		revisionRepository.deleteByWorkspaceIdAndFileIdIn(workspaceId, fileIds);
		for (String fileId : fileIds) {
			pendingActivityByDoc.remove(buildDocumentId(workspaceId, fileId));
		}
	}

	private void tryFlushActivityRevision(String docId, Supplier<String> visibleTextSupplier) {
		RevisionActivityState snapshotState = pendingActivityByDoc.get(docId);
		if (snapshotState == null || snapshotState.opCount() <= 0) {
			return;
		}
		WorkspaceFile file = workspaceFileRepository
				.findByIdAndWorkspaceId(snapshotState.fileId(), snapshotState.workspaceId())
				.orElse(null);
		if (file == null || file.getType() != WorkspaceFileType.FILE) {
			pendingActivityByDoc.remove(docId, snapshotState);
			return;
		}

		ensureInitialRevisionBackfillIfNeeded(file);

		String content = null;
		if (visibleTextSupplier != null) {
			content = visibleTextSupplier.get();
		}
		if (content == null) {
			content = resolveAuthoritativeLiveContent(file).content();
		}
		AuthorInfo author = resolveAuthor(snapshotState.lastActorUserId(), null);

		try {
			Optional<RevisionSummaryResponse> created = persistNewRevisionIfChanged(
					snapshotState.workspaceId(),
					snapshotState.fileId(),
					author,
					RevisionType.AUTO,
					buildAutoMessage(author),
					content,
					snapshotState.lastServerSequence(),
					snapshotState.lastSnapshotVersion(),
					file.getRevision(),
					snapshotState.opCount(),
					null,
					null,
					false);
			created.ifPresent(rev -> withActivity(act -> act.recordRevisionCreated(
					snapshotState.workspaceId(),
					snapshotState.fileId(),
					file.getName(),
					rev.revisionNumber(),
					rev.id(),
					author.authorId(),
					author.displayName(),
					false)));
			pendingActivityByDoc.computeIfPresent(docId, (ignored, current) -> {
				int remaining = current.opCount() - snapshotState.opCount();
				if (remaining <= 0) {
					return null;
				}
				return new RevisionActivityState(
						current.workspaceId(),
						current.fileId(),
						current.lastActorUserId(),
						remaining,
						current.lastServerSequence(),
						current.lastSnapshotVersion(),
						dateTimeUtil.nowUtc(),
						current.lastActivityAt());
			});
		} catch (Exception ex) {
			log.warn("Deferring auto-revision creation for doc {}: {}", docId, ex.getMessage());
		}
	}

	private void withActivity(java.util.function.Consumer<WorkspaceActivityService> consumer) {
		if (activityServiceProvider != null) {
			activityServiceProvider.ifAvailable(consumer);
		}
	}

	private void ensureInitialRevisionBackfillIfNeeded(WorkspaceFile file) {
		String docId = buildDocumentId(file.getWorkspaceId(), file.getId());
		if (revisionRepository.existsByDocumentId(docId)) {
			return;
		}
		String initialContent = resolveAuthoritativeLiveContent(file).content();
		AuthorInfo author = resolveAuthor(file.getCreatedBy(), null);
		persistNewRevisionIfChanged(
				file.getWorkspaceId(),
				file.getId(),
				author,
				RevisionType.INITIAL,
				"Initial document creation",
				initialContent,
				0L,
				0L,
				file.getRevision(),
				0,
				null,
				null,
				false);
	}

	private Optional<RevisionSummaryResponse> persistNewRevisionIfChanged(
			String workspaceId,
			String fileId,
			AuthorInfo author,
			RevisionType type,
			String message,
			String content,
			long crdtSequence,
			long snapshotVersion,
			long fileRevision,
			int sourceOpCount,
			String restoredFromRevisionId,
			Long restoredFromRevisionNumber,
			boolean allowIdenticalContent) {
		String safeContent = content != null ? content : "";
		String contentHash = sha256Hex(safeContent);
		String docId = buildDocumentId(workspaceId, fileId);
		Instant now = dateTimeUtil.nowUtc();

		ensureDocumentCoordinationRow(workspaceId, fileId, fileRevision);

		Query claimQuery = allowIdenticalContent
				? Query.query(Criteria.where("_id").is(docId))
				: Query.query(Criteria.where("_id").is(docId)
						.and("lastRevisionContentHash").ne(contentHash));

		Update claimUpdate = new Update()
				.inc("latestRevisionNumber", 1L)
				.set("lastRevisionContentHash", contentHash)
				.set("lastRevisionAt", now)
				.set("updatedAt", now);

		RgaDocumentEntity claimed = mongoTemplate.findAndModify(
				claimQuery,
				claimUpdate,
				FindAndModifyOptions.options().returnNew(true),
				RgaDocumentEntity.class);
		if (claimed == null) {
			return Optional.empty();
		}

		long revisionNumber = claimed.getLatestRevisionNumber();
		String parentRevisionId = revisionRepository
				.findTopByDocumentIdOrderByRevisionNumberDesc(docId)
				.map(DocumentRevisionEntity::getId)
				.orElse(null);

		long byteSize = safeContent.getBytes(StandardCharsets.UTF_8).length;
		int lineCount = safeContent.isEmpty() ? 0 : safeContent.split("\n", -1).length;
		String instanceId = instanceIdentityProvider != null && instanceIdentityProvider.getIfAvailable() != null
				? instanceIdentityProvider.getIfAvailable().getInstanceId()
				: "local-instance";

		DocumentRevisionEntity entity = new DocumentRevisionEntity(
				docId,
				workspaceId,
				fileId,
				revisionNumber,
				author.authorId(),
				author.displayName(),
				author.authorType(),
				type,
				message,
				safeContent,
				contentHash,
				byteSize,
				lineCount,
				safeContent.length(),
				crdtSequence,
				snapshotVersion,
				fileRevision,
				sourceOpCount,
				parentRevisionId,
				restoredFromRevisionId,
				restoredFromRevisionNumber,
				instanceId,
				now);

		DocumentRevisionEntity saved = revisionRepository.save(entity);
		return Optional.of(toSummary(saved));
	}

	private void ensureDocumentCoordinationRow(String workspaceId, String fileId, long fileRevision) {
		String docId = buildDocumentId(workspaceId, fileId);
		if (mongoTemplate.exists(Query.query(Criteria.where("_id").is(docId)), RgaDocumentEntity.class)) {
			return;
		}
		WorkspaceFile file = workspaceFileRepository.findByIdAndWorkspaceId(fileId, workspaceId).orElse(null);
		if (file != null) {
			rgaPersistenceService.initializeFileBaseline(file, file.getLastModifiedBy());
		} else {
			Instant now = dateTimeUtil.nowUtc();
			try {
				mongoTemplate.save(new RgaDocumentEntity(
						docId, workspaceId, fileId, fileId, null, 0L, 0L, 0L, 0, 0L,
						fileRevision, "SEEDED", now, now));
			} catch (org.springframework.dao.DuplicateKeyException ignored) {
				// Already created concurrently by another instance/thread
			}
		}
	}

	private LiveDocumentSnapshot resolveAuthoritativeLiveContent(WorkspaceFile file) {
		DocumentCollaborationManager collabManager = collaborationManagerProvider != null
				? collaborationManagerProvider.getIfAvailable()
				: null;
		if (collabManager != null) {
			Optional<String> inMemory = collabManager.getAuthoritativeVisibleText(file.getWorkspaceId(), file.getId());
			if (inMemory.isPresent()) {
				long seq = collabManager.getAuthoritativeServerSequence(file.getWorkspaceId(), file.getId())
						.orElse(0L);
				return new LiveDocumentSnapshot(inMemory.get(), seq, 0L);
			}
		}
		RecoveredDocumentState recovered = rgaPersistenceService.recoverDocumentSession(file);
		if (recovered.recoveredFromRgaStore()) {
			return new LiveDocumentSnapshot(
					recovered.crdtSession().getVisibleText(),
					recovered.serverSequence(),
					recovered.snapshotVersion());
		}
		String content = file.getContent() != null ? file.getContent() : "";
		return new LiveDocumentSnapshot(content, content.length(), 0L);
	}

	private WorkspaceFile requireFile(String workspaceId, String fileId) {
		authorizationService.validateObjectId(fileId, "Invalid file ID format");
		WorkspaceFile file = workspaceFileRepository.findByIdAndWorkspaceId(fileId, workspaceId)
				.orElseThrow(() -> new ResourceNotFoundException("Workspace file was not found"));
		if (file.getType() != WorkspaceFileType.FILE) {
			throw new IllegalArgumentException("Revision history is only supported for files");
		}
		return file;
	}

	private DocumentRevisionEntity requireScopedRevision(
			String workspaceId,
			String fileId,
			String revisionId) {
		authorizationService.validateObjectId(revisionId, "Invalid revision ID format");
		return revisionRepository.findByIdAndWorkspaceIdAndFileId(revisionId, workspaceId, fileId)
				.orElseThrow(() -> new ResourceNotFoundException("Revision was not found for this document"));
	}

	private AuthorInfo resolveAuthor(String actorUserId, String knownUsername) {
		if (actorUserId == null || actorUserId.isBlank() || "system".equalsIgnoreCase(actorUserId)) {
			return new AuthorInfo("system", "System", RevisionAuthorType.SYSTEM);
		}
		if (knownUsername != null && !knownUsername.isBlank()) {
			return new AuthorInfo(actorUserId, knownUsername.trim(), RevisionAuthorType.USER);
		}
		Optional<User> userOpt = userRepository.findById(actorUserId);
		if (userOpt.isPresent()) {
			String name = userOpt.get().getUsername();
			return new AuthorInfo(
					actorUserId,
					name != null && !name.isBlank() ? name : "Collaborator",
					RevisionAuthorType.USER);
		}
		return new AuthorInfo("system", "System", RevisionAuthorType.SYSTEM);
	}

	private static String buildAutoMessage(AuthorInfo author) {
		if (author.authorType() == RevisionAuthorType.SYSTEM) {
			return "System checkpoint";
		}
		return "Changes made by " + author.displayName();
	}

	private static String sanitizeMessage(String raw) {
		if (raw == null) {
			return null;
		}
		String cleaned = raw
				.replaceAll("[\\p{Cntrl}&&[^\t]]", " ")
				.replaceAll("[<>]", "")
				.trim()
				.replaceAll("\\s{2,}", " ");
		if (cleaned.isEmpty()) {
			return null;
		}
		return cleaned.length() > MAX_MESSAGE_LENGTH
				? cleaned.substring(0, MAX_MESSAGE_LENGTH)
				: cleaned;
	}

	private static boolean verifyIntegrity(DocumentRevisionEntity revision) {
		if (revision.getContent() == null) {
			return false;
		}
		if (revision.getContentSha256() == null || revision.getContentSha256().isBlank()) {
			return true;
		}
		return sha256Hex(revision.getContent()).equals(revision.getContentSha256());
	}

	public static String sha256Hex(String content) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] hash = digest.digest((content != null ? content : "").getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(hash);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 unavailable", ex);
		}
	}

	private RevisionSummaryResponse toSummary(DocumentRevisionEntity entity) {
		return new RevisionSummaryResponse(
				entity.getId(),
				entity.getWorkspaceId(),
				entity.getFileId(),
				entity.getRevisionNumber(),
				entity.getAuthorId(),
				entity.getAuthorDisplayName(),
				entity.getAuthorType(),
				entity.getType(),
				entity.getMessage(),
				entity.getContentSha256(),
				entity.getByteSize(),
				entity.getLineCount(),
				entity.getVisibleLength(),
				entity.getCrdtSequence(),
				entity.getFileRevision(),
				entity.getSourceOperationCount(),
				entity.getParentRevisionId(),
				entity.getRestoredFromRevisionId(),
				entity.getRestoredFromRevisionNumber(),
				entity.getCreatedAt());
	}

	private RevisionSummaryResponse toSummary(SummaryView view) {
		return new RevisionSummaryResponse(
				view.getId(),
				view.getWorkspaceId(),
				view.getFileId(),
				view.getRevisionNumber(),
				view.getAuthorId(),
				view.getAuthorDisplayName(),
				view.getAuthorType(),
				view.getType(),
				view.getMessage(),
				view.getContentSha256(),
				view.getByteSize(),
				view.getLineCount(),
				view.getVisibleLength(),
				view.getCrdtSequence(),
				view.getFileRevision(),
				view.getSourceOperationCount(),
				view.getParentRevisionId(),
				view.getRestoredFromRevisionId(),
				view.getRestoredFromRevisionNumber(),
				view.getCreatedAt());
	}

	private RevisionDetailResponse toDetail(DocumentRevisionEntity entity, boolean integrityVerified) {
		return new RevisionDetailResponse(
				entity.getId(),
				entity.getWorkspaceId(),
				entity.getFileId(),
				entity.getRevisionNumber(),
				entity.getAuthorId(),
				entity.getAuthorDisplayName(),
				entity.getAuthorType(),
				entity.getType(),
				entity.getMessage(),
				entity.getContent() != null ? entity.getContent() : "",
				entity.getContentSha256(),
				integrityVerified,
				entity.getByteSize(),
				entity.getLineCount(),
				entity.getVisibleLength(),
				entity.getCrdtSequence(),
				entity.getFileRevision(),
				entity.getSourceOperationCount(),
				entity.getParentRevisionId(),
				entity.getRestoredFromRevisionId(),
				entity.getRestoredFromRevisionNumber(),
				entity.getCreatedAt());
	}

	private record AuthorInfo(String authorId, String displayName, RevisionAuthorType authorType) {
	}

	private record LiveDocumentSnapshot(String content, long crdtSequence, long snapshotVersion) {
	}

	private record RevisionActivityState(
			String workspaceId,
			String fileId,
			String lastActorUserId,
			int opCount,
			long lastServerSequence,
			long lastSnapshotVersion,
			Instant firstPendingAt,
			Instant lastActivityAt) {

		RevisionActivityState accumulate(
				String nextActorUserId,
				int deltaOps,
				long nextSeq,
				long nextSnapVer,
				Instant now) {
			String resolvedActor = (nextActorUserId != null && !nextActorUserId.isBlank())
					? nextActorUserId
					: lastActorUserId;
			return new RevisionActivityState(
					workspaceId,
					fileId,
					resolvedActor,
					opCount + deltaOps,
					Math.max(lastServerSequence, nextSeq),
					Math.max(lastSnapshotVersion, nextSnapVer),
					firstPendingAt,
					now);
		}
	}
}
