package com.syncengine.activity.service;

import com.syncengine.activity.dto.ActivityPageResponse;
import com.syncengine.activity.dto.ActivityResponse;
import com.syncengine.activity.dto.ActivitySummaryResponse;
import com.syncengine.activity.dto.ActivitySummaryResponse.ActorFilterOption;
import com.syncengine.activity.dto.ActivitySummaryResponse.WorkspaceFilterOption;
import com.syncengine.activity.model.WorkspaceActivityCategory;
import com.syncengine.activity.model.WorkspaceActivityEntity;
import com.syncengine.activity.model.WorkspaceActivityType;
import com.syncengine.activity.repository.WorkspaceActivityRepository;
import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.service.WorkspaceAuthorizationService;
import com.syncengine.settings.service.UserPreferencesService;
import com.syncengine.util.DateTimeUtil;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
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
 * Coordinates durable MongoDB audit recording, non-blocking document-edit aggregation,
 * collaboration presence deduplication, bounded retry isolation, authorized queries,
 * and real-time distribution for workspace activities.
 */
@Service
public class WorkspaceActivityService {

	private static final Logger log = LoggerFactory.getLogger(WorkspaceActivityService.class);
	private static final int MAX_PAGE_SIZE = 50;
	private static final int DEFAULT_PAGE_SIZE = 20;
	private static final int ASYNC_QUEUE_CAPACITY = 2048;
	private static final int MAX_RETRY_QUEUE_SIZE = 512;
	private static final int MAX_RETRY_ATTEMPTS = 3;
	private static final int MAX_CACHE_ENTRIES = 512;
	private static final Set<String> SENSITIVE_META_KEYS = Set.of(
			"email", "password", "passwordHash", "jwt", "token", "accessToken", "refreshToken", "secret", "content");

	private final WorkspaceActivityRepository activityRepository;
	private final WorkspaceRepository workspaceRepository;
	private final WorkspaceFileRepository workspaceFileRepository;
	private final UserRepository userRepository;
	private final WorkspaceAuthorizationService authorizationService;
	private final MongoTemplate mongoTemplate;
	private final DateTimeUtil dateTimeUtil;
	private ObjectProvider<ActivityRealtimePublisher> realtimePublisherProvider;
	private ObjectProvider<UserPreferencesService> preferencesServiceProvider;

	private final long editDebounceMs;
	private final long editMaxDelayMs;
	private final long editAggregationWindowMs;
	private final long leaveGraceMs;

	private final ExecutorService asyncWriterExecutor;
	private final AtomicBoolean shuttingDown = new AtomicBoolean(false);

	// Document-edit debounce & active session window structures
	private final ConcurrentHashMap<EditKey, PendingEditAggregate> pendingDocumentEdits = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<EditKey, ActiveEditWindow> activeEditWindows = new ConcurrentHashMap<>();

	// Presence leave grace tracking so short page reloads/reconnects never spam leave/join events
	private final ConcurrentHashMap<PresenceKey, PendingPresenceLeave> pendingPresenceLeaves = new ConcurrentHashMap<>();
	private final ConcurrentHashMap<PresenceKey, Instant> recentCollaboratorJoins = new ConcurrentHashMap<>();

	// Bounded retry buffer for failure isolation
	private final ConcurrentLinkedQueue<RetryActivityTask> retryQueue = new ConcurrentLinkedQueue<>();
	private final AtomicInteger retryQueueSize = new AtomicInteger(0);

	// Lightweight LRU lookup caches to prevent N+1 Workspace/User/File DB hits during burst activity
	private final Map<String, String> workspaceNameCache = lruMap();
	private final Map<String, String> usernameCache = lruMap();
	private final Map<String, FileMeta> fileMetaCache = lruMap();

	// Operational observability metrics
	private final AtomicLong recordedCount = new AtomicLong(0);
	private final AtomicLong aggregatedEditUpdates = new AtomicLong(0);
	private final AtomicLong failedWriteCount = new AtomicLong(0);
	private final AtomicLong retryCount = new AtomicLong(0);
	private final AtomicLong droppedQueueCount = new AtomicLong(0);
	private final AtomicLong lastWriteLatencyMs = new AtomicLong(0);

	@Autowired
	public WorkspaceActivityService(
			WorkspaceActivityRepository activityRepository,
			WorkspaceRepository workspaceRepository,
			WorkspaceFileRepository workspaceFileRepository,
			UserRepository userRepository,
			WorkspaceAuthorizationService authorizationService,
			MongoTemplate mongoTemplate,
			DateTimeUtil dateTimeUtil,
			@Value("${app.activity.edit-debounce-ms:2500}") long editDebounceMs,
			@Value("${app.activity.edit-max-delay-ms:5000}") long editMaxDelayMs,
			@Value("${app.activity.edit-aggregation-window-ms:45000}") long editAggregationWindowMs,
			@Value("${app.activity.leave-grace-ms:4000}") long leaveGraceMs) {
		this.activityRepository = activityRepository;
		this.workspaceRepository = workspaceRepository;
		this.workspaceFileRepository = workspaceFileRepository;
		this.userRepository = userRepository;
		this.authorizationService = authorizationService;
		this.mongoTemplate = mongoTemplate;
		this.dateTimeUtil = dateTimeUtil;
		this.editDebounceMs = Math.max(100L, editDebounceMs);
		this.editMaxDelayMs = Math.max(250L, editMaxDelayMs);
		this.editAggregationWindowMs = Math.max(1000L, editAggregationWindowMs);
		this.leaveGraceMs = Math.max(100L, leaveGraceMs);

		AtomicInteger threadSeq = new AtomicInteger(1);
		this.asyncWriterExecutor = new ThreadPoolExecutor(
				1,
				2,
				30L,
				TimeUnit.SECONDS,
				new ArrayBlockingQueue<>(ASYNC_QUEUE_CAPACITY),
				runnable -> {
					Thread t = new Thread(runnable, "activity-async-writer-" + threadSeq.getAndIncrement());
					t.setDaemon(true);
					return t;
				},
				(rejected, executor) -> {
					droppedQueueCount.incrementAndGet();
					log.warn("Bounded activity async queue full (capacity={}); dropping non-critical enqueue cleanly",
							ASYNC_QUEUE_CAPACITY);
				});
	}

	@Autowired(required = false)
	public void setRealtimePublisherProvider(ObjectProvider<ActivityRealtimePublisher> provider) {
		this.realtimePublisherProvider = provider;
	}

	// =========================================================================
	// Event Capture Hooks (Never allowed to break core workspace/CRDT flows)
	// =========================================================================

	@Autowired(required = false)
	public void setPreferencesServiceProvider(ObjectProvider<UserPreferencesService> preferencesServiceProvider) {
		this.preferencesServiceProvider = preferencesServiceProvider;
	}

	public void recordWorkspaceCreated(Workspace workspace, String actorUserId, String actorUsername) {
		if (workspace == null) return;
		cacheWorkspaceName(workspace.getId(), workspace.getName());
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		cacheUsername(actorUserId, actorName);
		persistImmediateActivity(
				workspace.getId(),
				workspace.getName(),
				actorUserId,
				actorName,
				WorkspaceActivityType.WORKSPACE_CREATED,
				"created",
				actorName + " created workspace " + safeLabel(workspace.getName(), "workspace"),
				"WORKSPACE",
				workspace.getId(),
				workspace.getName(),
				null,
				null,
				null,
				Map.of(),
				memberIdsOf(workspace));
	}

	public void recordWorkspaceUpdated(
			Workspace workspace,
			String previousName,
			String actorUserId,
			String actorUsername) {
		if (workspace == null) return;
		cacheWorkspaceName(workspace.getId(), workspace.getName());
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		boolean renamed = previousName != null && workspace.getName() != null
				&& !previousName.equals(workspace.getName());
		WorkspaceActivityType type = renamed
				? WorkspaceActivityType.WORKSPACE_RENAMED
				: WorkspaceActivityType.WORKSPACE_UPDATED;
		String action = renamed ? "renamed" : "updated";
		String desc = renamed
				? actorName + " renamed workspace " + previousName + " to " + workspace.getName()
				: actorName + " updated settings in " + safeLabel(workspace.getName(), "workspace");
		persistImmediateActivity(
				workspace.getId(),
				workspace.getName(),
				actorUserId,
				actorName,
				type,
				action,
				desc,
				"WORKSPACE",
				workspace.getId(),
				workspace.getName(),
				renamed ? previousName : null,
				null,
				null,
				Map.of(),
				memberIdsOf(workspace));
	}

	public void recordWorkspaceDeleted(
			String workspaceId,
			String workspaceName,
			String actorUserId,
			String actorUsername,
			Collection<String> previousMemberIds) {
		if (workspaceId == null) return;
		workspaceNameCache.remove(workspaceId);
		purgeWorkspaceState(workspaceId);
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		String safeWsName = safeLabel(workspaceName, "workspace");
		persistImmediateActivity(
				workspaceId,
				safeWsName,
				actorUserId,
				actorName,
				WorkspaceActivityType.WORKSPACE_DELETED,
				"deleted",
				actorName + " deleted workspace " + safeWsName,
				"WORKSPACE",
				workspaceId,
				safeWsName,
				null,
				null,
				null,
				Map.of(),
				previousMemberIds != null ? previousMemberIds : List.of());
	}

	public void recordFileCreated(WorkspaceFile file, String actorUserId, String actorUsername) {
		if (file == null) return;
		cacheFileMeta(file);
		String workspaceName = resolveWorkspaceName(file.getWorkspaceId());
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		Map<String, Object> meta = new LinkedHashMap<>();
		if (file.getLanguage() != null) meta.put("language", file.getLanguage());
		if (file.getPath() != null) meta.put("path", file.getPath());
		persistImmediateActivity(
				file.getWorkspaceId(),
				workspaceName,
				actorUserId,
				actorName,
				WorkspaceActivityType.FILE_CREATED,
				"created",
				actorName + " created " + safeLabel(file.getName(), "file") + " in " + workspaceName,
				"FILE",
				file.getId(),
				file.getName(),
				null,
				null,
				null,
				meta,
				null);
	}

	public void recordFolderCreated(WorkspaceFile folder, String actorUserId, String actorUsername) {
		if (folder == null) return;
		cacheFileMeta(folder);
		String workspaceName = resolveWorkspaceName(folder.getWorkspaceId());
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		Map<String, Object> meta = folder.getPath() != null ? Map.of("path", folder.getPath()) : Map.of();
		persistImmediateActivity(
				folder.getWorkspaceId(),
				workspaceName,
				actorUserId,
				actorName,
				WorkspaceActivityType.FOLDER_CREATED,
				"created folder",
				actorName + " created folder " + safeLabel(folder.getName(), "folder") + " in " + workspaceName,
				"FOLDER",
				folder.getId(),
				folder.getName(),
				null,
				null,
				null,
				meta,
				null);
	}

	public void recordFileSaved(WorkspaceFile file, String actorUserId, String actorUsername) {
		if (file == null) return;
		cacheFileMeta(file);
		EditKey key = new EditKey(file.getWorkspaceId(), file.getId(), actorUserId);
		// Flush any buffered CRDT edits for this user/file first; if an active CRDT edit session
		// already captured these edits recently, avoid recording a duplicate DOCUMENT_SAVED event.
		boolean hadPendingCrdtEdit = flushSingleEditKey(key);
		if (hadPendingCrdtEdit || hasRecentEditWindow(key, dateTimeUtil.nowUtc())) {
			return;
		}
		String workspaceName = resolveWorkspaceName(file.getWorkspaceId());
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("fileRevision", file.getRevision());
		if (file.getLanguage() != null) meta.put("language", file.getLanguage());
		persistImmediateActivity(
				file.getWorkspaceId(),
				workspaceName,
				actorUserId,
				actorName,
				WorkspaceActivityType.DOCUMENT_SAVED,
				"saved",
				actorName + " saved " + safeLabel(file.getName(), "file") + " in " + workspaceName,
				"FILE",
				file.getId(),
				file.getName(),
				null,
				null,
				null,
				meta,
				null);
	}

	public void recordItemRenamed(
			WorkspaceFile savedItem,
			String previousName,
			String actorUserId,
			String actorUsername) {
		if (savedItem == null) return;
		cacheFileMeta(savedItem);
		boolean isFolder = savedItem.getType() != null && "FOLDER".equals(savedItem.getType().name());
		WorkspaceActivityType type = isFolder
				? WorkspaceActivityType.FOLDER_RENAMED
				: WorkspaceActivityType.FILE_RENAMED;
		String workspaceName = resolveWorkspaceName(savedItem.getWorkspaceId());
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		String safeOld = safeLabel(previousName, isFolder ? "folder" : "file");
		String safeNew = safeLabel(savedItem.getName(), isFolder ? "folder" : "file");
		persistImmediateActivity(
				savedItem.getWorkspaceId(),
				workspaceName,
				actorUserId,
				actorName,
				type,
				"renamed",
				actorName + " renamed " + safeOld + " to " + safeNew + " in " + workspaceName,
				isFolder ? "FOLDER" : "FILE",
				savedItem.getId(),
				safeNew,
				safeOld,
				null,
				null,
				savedItem.getPath() != null ? Map.of("path", savedItem.getPath()) : Map.of(),
				null);
	}

	public void recordItemMoved(
			WorkspaceFile savedItem,
			String previousPath,
			String actorUserId,
			String actorUsername) {
		if (savedItem == null) return;
		cacheFileMeta(savedItem);
		boolean isFolder = savedItem.getType() != null && "FOLDER".equals(savedItem.getType().name());
		WorkspaceActivityType type = isFolder
				? WorkspaceActivityType.FOLDER_MOVED
				: WorkspaceActivityType.FILE_MOVED;
		String workspaceName = resolveWorkspaceName(savedItem.getWorkspaceId());
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		String safeName = safeLabel(savedItem.getName(), isFolder ? "folder" : "file");
		persistImmediateActivity(
				savedItem.getWorkspaceId(),
				workspaceName,
				actorUserId,
				actorName,
				type,
				"moved",
				actorName + " moved " + safeName + " to " + safeLabel(savedItem.getPath(), "/") + " in " + workspaceName,
				isFolder ? "FOLDER" : "FILE",
				savedItem.getId(),
				safeName,
				previousPath,
				null,
				null,
				savedItem.getPath() != null ? Map.of("path", savedItem.getPath()) : Map.of(),
				null);
	}

	public void recordItemDeleted(
			String workspaceId,
			WorkspaceFile rootItem,
			int totalDeletedCount,
			String actorUserId,
			String actorUsername) {
		if (rootItem == null) return;
		fileMetaCache.remove(rootItem.getId());
		boolean isFolder = rootItem.getType() != null && "FOLDER".equals(rootItem.getType().name());
		WorkspaceActivityType type = isFolder
				? WorkspaceActivityType.FOLDER_DELETED
				: WorkspaceActivityType.FILE_DELETED;
		String workspaceName = resolveWorkspaceName(workspaceId);
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		String label = isFolder ? "folder " + safeLabel(rootItem.getName(), "folder")
				: safeLabel(rootItem.getName(), "file");
		Map<String, Object> meta = totalDeletedCount > 1
				? Map.of("deletedItemCount", totalDeletedCount)
				: Map.of();
		persistImmediateActivity(
				workspaceId,
				workspaceName,
				actorUserId,
				actorName,
				type,
				"deleted",
				actorName + " deleted " + label + " from " + workspaceName,
				isFolder ? "FOLDER" : "FILE",
				rootItem.getId(),
				rootItem.getName(),
				null,
				null,
				null,
				meta,
				null);
	}

	public void recordRevisionCreated(
			String workspaceId,
			String fileId,
			String fileName,
			long revisionNumber,
			String revisionId,
			String actorUserId,
			String actorUsername,
			boolean manual) {
		if (workspaceId == null || fileId == null) return;
		if (actorUserId != null && !actorUserId.isBlank()) {
			flushSingleEditKey(new EditKey(workspaceId, fileId, actorUserId));
		}
		String workspaceName = resolveWorkspaceName(workspaceId);
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		String safeFile = safeLabel(fileName, resolveFileMeta(workspaceId, fileId).name());
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("revisionNumber", revisionNumber);
		meta.put("revisionType", manual ? "MANUAL" : "AUTO");
		if (revisionId != null) {
			meta.put("revisionId", revisionId);
		}
		persistImmediateActivity(
				workspaceId,
				workspaceName,
				actorUserId,
				actorName,
				WorkspaceActivityType.REVISION_CREATED,
				"created revision",
				actorName + " saved revision #" + revisionNumber + " of " + safeFile + " in " + workspaceName,
				"REVISION",
				fileId,
				safeFile,
				null,
				null,
				null,
				meta,
				null);
	}

	public void recordRevisionRestored(
			String workspaceId,
			String fileId,
			String fileName,
			long targetRevisionNumber,
			long newRevisionNumber,
			String newRevisionId,
			String actorUserId,
			String actorUsername) {
		if (workspaceId == null || fileId == null) return;
		String workspaceName = resolveWorkspaceName(workspaceId);
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		String safeFile = safeLabel(fileName, resolveFileMeta(workspaceId, fileId).name());
		Map<String, Object> meta = new LinkedHashMap<>();
		meta.put("restoredFromRevisionNumber", targetRevisionNumber);
		meta.put("revisionNumber", newRevisionNumber);
		if (newRevisionId != null) {
			meta.put("revisionId", newRevisionId);
		}
		persistImmediateActivity(
				workspaceId,
				workspaceName,
				actorUserId,
				actorName,
				WorkspaceActivityType.REVISION_RESTORED,
				"restored revision",
				actorName + " restored revision #" + targetRevisionNumber + " of " + safeFile + " in " + workspaceName,
				"REVISION",
				fileId,
				safeFile,
				null,
				null,
				null,
				meta,
				null);
	}

	public void recordInvitationSent(
			Workspace workspace,
			String invitationId,
			String inviterUserId,
			String inviterUsername,
			String inviteeUserId,
			String inviteeUsername,
			WorkspaceRole role) {
		if (workspace == null) return;
		String actorName = resolveActorDisplayName(inviterUserId, inviterUsername);
		String targetName = resolveActorDisplayName(inviteeUserId, inviteeUsername);
		Map<String, Object> meta = new LinkedHashMap<>();
		if (role != null) meta.put("role", role.name());
		persistImmediateActivity(
				workspace.getId(),
				workspace.getName(),
				inviterUserId,
				actorName,
				WorkspaceActivityType.INVITATION_SENT,
				"invited",
				actorName + " invited " + targetName + " to " + safeLabel(workspace.getName(), "workspace")
						+ (role != null ? " as " + role.name() : ""),
				"INVITATION",
				invitationId,
				targetName,
				null,
				inviteeUserId,
				targetName,
				meta,
				memberIdsOf(workspace));
	}

	public void recordInvitationAccepted(
			Workspace workspace,
			String invitationId,
			String inviteeUserId,
			String inviteeUsername,
			WorkspaceRole role) {
		if (workspace == null) return;
		String actorName = resolveActorDisplayName(inviteeUserId, inviteeUsername);
		Map<String, Object> meta = role != null ? Map.of("role", role.name()) : Map.of();
		persistImmediateActivity(
				workspace.getId(),
				workspace.getName(),
				inviteeUserId,
				actorName,
				WorkspaceActivityType.INVITATION_ACCEPTED,
				"accepted invitation",
				actorName + " accepted an invitation to " + safeLabel(workspace.getName(), "workspace"),
				"INVITATION",
				invitationId,
				workspace.getName(),
				null,
				null,
				null,
				meta,
				memberIdsOf(workspace));
	}

	public void recordInvitationRejected(
			String workspaceId,
			String workspaceName,
			String invitationId,
			String inviteeUserId,
			String inviteeUsername,
			WorkspaceRole role) {
		String actorName = resolveActorDisplayName(inviteeUserId, inviteeUsername);
		String wsName = safeLabel(workspaceName, resolveWorkspaceName(workspaceId));
		Map<String, Object> meta = role != null ? Map.of("role", role.name()) : Map.of();
		persistImmediateActivity(
				workspaceId,
				wsName,
				inviteeUserId,
				actorName,
				WorkspaceActivityType.INVITATION_REJECTED,
				"declined invitation",
				actorName + " declined an invitation to " + wsName,
				"INVITATION",
				invitationId,
				wsName,
				null,
				null,
				null,
				meta,
				null);
	}

	public void recordInvitationRevoked(
			Workspace workspace,
			String invitationId,
			String actorUserId,
			String actorUsername,
			String inviteeUserId,
			String inviteeUsername) {
		if (workspace == null) return;
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		String targetName = resolveActorDisplayName(inviteeUserId, inviteeUsername);
		persistImmediateActivity(
				workspace.getId(),
				workspace.getName(),
				actorUserId,
				actorName,
				WorkspaceActivityType.INVITATION_REVOKED,
				"revoked invitation",
				actorName + " revoked the invitation for " + targetName + " in " + workspace.getName(),
				"INVITATION",
				invitationId,
				targetName,
				null,
				inviteeUserId,
				targetName,
				Map.of(),
				memberIdsOf(workspace));
	}

	public void recordMemberAdded(
			Workspace workspace,
			String actorUserId,
			String actorUsername,
			WorkspaceMember addedMember) {
		if (workspace == null || addedMember == null) return;
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		String targetName = safeLabel(addedMember.getUsername(), "collaborator");
		String roleName = addedMember.getRole() != null ? addedMember.getRole().name() : "MEMBER";
		persistImmediateActivity(
				workspace.getId(),
				workspace.getName(),
				actorUserId,
				actorName,
				WorkspaceActivityType.MEMBER_ADDED,
				"shared workspace",
				actorName + " shared " + safeLabel(workspace.getName(), "workspace") + " with "
						+ targetName + " (" + roleName + ")",
				"MEMBER",
				addedMember.getUserId(),
				targetName,
				null,
				addedMember.getUserId(),
				targetName,
				Map.of("role", roleName),
				memberIdsOf(workspace));
	}

	public void recordMemberRoleChanged(
			Workspace workspace,
			String actorUserId,
			String actorUsername,
			WorkspaceMember targetMember,
			WorkspaceRole previousRole,
			WorkspaceRole nextRole) {
		if (workspace == null || targetMember == null) return;
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		String targetName = safeLabel(targetMember.getUsername(), "collaborator");
		Map<String, Object> meta = new LinkedHashMap<>();
		if (previousRole != null) meta.put("previousRole", previousRole.name());
		if (nextRole != null) meta.put("role", nextRole.name());
		persistImmediateActivity(
				workspace.getId(),
				workspace.getName(),
				actorUserId,
				actorName,
				WorkspaceActivityType.MEMBER_ROLE_CHANGED,
				"changed role",
				actorName + " changed " + targetName + "'s role to "
						+ (nextRole != null ? nextRole.name() : "MEMBER")
						+ " in " + safeLabel(workspace.getName(), "workspace"),
				"MEMBER",
				targetMember.getUserId(),
				targetName,
				previousRole != null ? previousRole.name() : null,
				targetMember.getUserId(),
				targetName,
				meta,
				memberIdsOf(workspace));
	}

	public void recordMemberRemoved(
			Workspace workspace,
			String actorUserId,
			String actorUsername,
			WorkspaceMember removedMember) {
		if (workspace == null || removedMember == null) return;
		String actorName = resolveActorDisplayName(actorUserId, actorUsername);
		String targetName = safeLabel(removedMember.getUsername(), "collaborator");
		purgeWorkspaceUserState(workspace.getId(), removedMember.getUserId());
		persistImmediateActivity(
				workspace.getId(),
				workspace.getName(),
				actorUserId,
				actorName,
				WorkspaceActivityType.MEMBER_REMOVED,
				"removed member",
				actorName + " removed " + targetName + " from " + safeLabel(workspace.getName(), "workspace"),
				"MEMBER",
				removedMember.getUserId(),
				targetName,
				null,
				removedMember.getUserId(),
				targetName,
				Map.of(),
				memberIdsOf(workspace));
	}

	public void recordMemberLeft(
			Workspace workspace,
			WorkspaceMember leftMember) {
		if (workspace == null || leftMember == null) return;
		String actorName = safeLabel(leftMember.getUsername(), "collaborator");
		purgeWorkspaceUserState(workspace.getId(), leftMember.getUserId());
		persistImmediateActivity(
				workspace.getId(),
				workspace.getName(),
				leftMember.getUserId(),
				actorName,
				WorkspaceActivityType.MEMBER_LEFT,
				"left workspace",
				actorName + " left " + safeLabel(workspace.getName(), "workspace"),
				"MEMBER",
				leftMember.getUserId(),
				actorName,
				null,
				null,
				null,
				Map.of(),
				memberIdsOf(workspace));
	}

	// =========================================================================
	// Non-Blocking Document Edit Aggregation & Presence Deduplication
	// =========================================================================

	/**
	 * Records persisted CRDT operations for asynchronous debounced + session-windowed
	 * aggregation. Safe to call after durable persistence off WebSocket inbound threads.
	 */
	public void recordPersistedDocumentEdits(
			String workspaceId,
			String fileId,
			String actorUserId,
			int newlyPersistedOpsCount) {
		if (workspaceId == null || workspaceId.isBlank()
				|| fileId == null || fileId.isBlank()
				|| actorUserId == null || actorUserId.isBlank()
				|| newlyPersistedOpsCount <= 0) {
			return;
		}
		Instant now = dateTimeUtil.nowUtc();
		EditKey key = new EditKey(workspaceId, fileId, actorUserId);
		pendingDocumentEdits.compute(key, (ignored, existing) -> existing == null
				? new PendingEditAggregate(newlyPersistedOpsCount, 1, now, now)
				: existing.accumulate(newlyPersistedOpsCount, now));
	}

	public void recordCollaboratorJoined(
			String workspaceId,
			String userId,
			String username,
			String activeDocumentId) {
		if (workspaceId == null || userId == null || userId.isBlank()) {
			return;
		}
		UserPreferencesService prefs = preferencesServiceProvider != null
				? preferencesServiceProvider.getIfAvailable()
				: null;
		if (prefs != null && !prefs.isActivityVisibleInFeed(userId)) {
			return;
		}
		PresenceKey key = new PresenceKey(workspaceId, userId);
		// If user had just left within grace window (browser reload / reconnect blip), cancel the leave
		// and suppress emitting a duplicate join!
		PendingPresenceLeave cancelledLeave = pendingPresenceLeaves.remove(key);
		if (cancelledLeave != null) {
			return;
		}
		Instant now = dateTimeUtil.nowUtc();
		Instant lastJoin = recentCollaboratorJoins.get(key);
		if (lastJoin != null && now.toEpochMilli() - lastJoin.toEpochMilli() < leaveGraceMs) {
			return;
		}
		recentCollaboratorJoins.put(key, now);

		enqueueAsyncTask(() -> {
			String wsName = resolveWorkspaceName(workspaceId);
			String actorName = resolveActorDisplayName(userId, username);
			String docName = (activeDocumentId != null && !activeDocumentId.isBlank())
					? resolveFileMeta(workspaceId, activeDocumentId).name()
					: null;
			String desc = docName != null
					? actorName + " joined " + wsName + " (" + docName + ")"
					: actorName + " joined " + wsName;
			Map<String, Object> meta = docName != null
					? Map.of("activeFileId", activeDocumentId, "activeFileName", docName)
					: Map.of();
			persistImmediateActivity(
					workspaceId,
					wsName,
					userId,
					actorName,
					WorkspaceActivityType.COLLABORATOR_JOINED,
					"joined",
					desc,
					docName != null ? "FILE" : "ROOM",
					docName != null ? activeDocumentId : workspaceId,
					docName != null ? docName : wsName,
					null,
					null,
					null,
					meta,
					null);
		});
	}

	public void recordCollaboratorLeft(
			String workspaceId,
			String userId,
			String username,
			String previousDocumentId) {
		if (workspaceId == null || userId == null || userId.isBlank()) {
			return;
		}
		UserPreferencesService prefs = preferencesServiceProvider != null
				? preferencesServiceProvider.getIfAvailable()
				: null;
		if (prefs != null && !prefs.isActivityVisibleInFeed(userId)) {
			return;
		}
		// Flush any buffered document edits from this departing collaborator cleanly
		if (previousDocumentId != null && !previousDocumentId.isBlank()) {
			EditKey editKey = new EditKey(workspaceId, previousDocumentId, userId);
			if (pendingDocumentEdits.containsKey(editKey)) {
				enqueueAsyncTask(() -> flushSingleEditKey(editKey));
			}
		}
		Instant now = dateTimeUtil.nowUtc();
		PresenceKey key = new PresenceKey(workspaceId, userId);
		pendingPresenceLeaves.put(key, new PendingPresenceLeave(username, previousDocumentId, now));
	}

	@Scheduled(fixedDelayString = "${app.activity.flush-interval-ms:1500}")
	public void scheduledMaintenance() {
		if (shuttingDown.get()) {
			return;
		}
		Instant now = dateTimeUtil.nowUtc();

		// 1. Flush debounced CRDT edit batches that crossed idle debounce or max delay
		if (!pendingDocumentEdits.isEmpty()) {
			for (var entry : pendingDocumentEdits.entrySet()) {
				PendingEditAggregate agg = entry.getValue();
				long idleMs = now.toEpochMilli() - agg.lastEditedAt().toEpochMilli();
				long totalMs = now.toEpochMilli() - agg.firstEditedAt().toEpochMilli();
				if (idleMs >= editDebounceMs || totalMs >= editMaxDelayMs) {
					EditKey key = entry.getKey();
					enqueueAsyncTask(() -> flushSingleEditKey(key));
				}
			}
		}

		// 2. Finalize COLLABORATOR_LEFT once the reconnect grace period elapses
		if (!pendingPresenceLeaves.isEmpty()) {
			for (var entry : pendingPresenceLeaves.entrySet()) {
				if (now.toEpochMilli() - entry.getValue().leftAt().toEpochMilli() >= leaveGraceMs) {
					PresenceKey key = entry.getKey();
					PendingPresenceLeave removed = pendingPresenceLeaves.remove(key);
					if (removed != null) {
						enqueueAsyncTask(() -> emitCollaboratorLeft(key, removed));
					}
				}
			}
		}

		// 3. Process transient failed MongoDB write retries (bounded)
		processRetries();
	}

	/**
	 * Flushes all buffered document-edit aggregates and pending collaboration leave events
	 * immediately (used cleanly on shutdown and deterministic tests).
	 */
	public void flushPendingEventsNow() {
		for (EditKey key : new ArrayList<>(pendingDocumentEdits.keySet())) {
			flushSingleEditKey(key);
		}
		for (var entry : new ArrayList<>(pendingPresenceLeaves.entrySet())) {
			PendingPresenceLeave removed = pendingPresenceLeaves.remove(entry.getKey());
			if (removed != null) {
				emitCollaboratorLeft(entry.getKey(), removed);
			}
		}
		processRetries();
		if (!shuttingDown.get()) {
			try {
				java.util.concurrent.CompletableFuture.runAsync(() -> { }, asyncWriterExecutor)
						.get(3, TimeUnit.SECONDS);
			} catch (Exception ignored) {
				// Best-effort barrier if async queue is already saturated or closing
			}
		}
	}

	@PreDestroy
	void onShutdown() {
		shuttingDown.set(true);
		try {
			flushPendingEventsNow();
			asyncWriterExecutor.shutdown();
			asyncWriterExecutor.awaitTermination(2, TimeUnit.SECONDS);
		} catch (Exception ignored) {
			asyncWriterExecutor.shutdownNow();
		}
	}

	// =========================================================================
	// Authorized Activity Queries & Summary Statistics
	// =========================================================================

	public ActivityPageResponse listActivities(
			String currentUserId,
			String workspaceIdFilter,
			String actorIdFilter,
			String categoryOrEventType,
			String dateRange,
			String fromIso,
			String toIso,
			String search,
			String sort,
			int page,
			int size) {
		List<String> scopedWorkspaceIds = resolveAuthorizedScopeIds(currentUserId, workspaceIdFilter);
		int safePage = Math.max(0, page);
		int safeSize = Math.min(MAX_PAGE_SIZE, Math.max(1, size <= 0 ? DEFAULT_PAGE_SIZE : size));

		if (scopedWorkspaceIds.isEmpty()) {
			return new ActivityPageResponse(List.of(), safePage, safeSize, 0L, 0, false);
		}

		DateBounds bounds = parseDateBounds(dateRange, fromIso, toIso);
		FilterSpec filterSpec = parseTypeOrCategory(categoryOrEventType);
		String safeActorId = normalizeOptionalId(actorIdFilter, "Invalid actorId filter");

		List<Criteria> criteriaList = new ArrayList<>();
		criteriaList.add(Criteria.where("workspaceId").in(scopedWorkspaceIds));
		if (safeActorId != null) {
			criteriaList.add(Criteria.where("actorUserId").is(safeActorId));
		}
		if (filterSpec.eventType() != null) {
			criteriaList.add(Criteria.where("eventType").is(filterSpec.eventType()));
		} else if (filterSpec.category() != null) {
			criteriaList.add(Criteria.where("category").is(filterSpec.category()));
		}
		if (bounds.from() != null || bounds.to() != null) {
			Criteria timeCriteria = Criteria.where("createdAt");
			if (bounds.from() != null) {
				timeCriteria = timeCriteria.gte(bounds.from());
			}
			if (bounds.to() != null) {
				timeCriteria = timeCriteria.lte(bounds.to());
			}
			criteriaList.add(timeCriteria);
		}
		if (search != null && !search.isBlank()) {
			String needle = search.trim();
			if (needle.length() > 120) {
				throw new IllegalArgumentException("Search query cannot exceed 120 characters");
			}
			Pattern safePattern = Pattern.compile(Pattern.quote(needle), Pattern.CASE_INSENSITIVE);
			criteriaList.add(new Criteria().orOperator(
					Criteria.where("workspaceName").regex(safePattern),
					Criteria.where("actorDisplayName").regex(safePattern),
					Criteria.where("resourceName").regex(safePattern),
					Criteria.where("previousResourceName").regex(safePattern),
					Criteria.where("description").regex(safePattern)));
		}

		Criteria combined = new Criteria().andOperator(criteriaList.toArray(Criteria[]::new));
		long total = mongoTemplate.count(new Query(combined), WorkspaceActivityEntity.class);

		Sort.Direction direction = "oldest".equalsIgnoreCase(sort) || "asc".equalsIgnoreCase(sort)
				? Sort.Direction.ASC
				: Sort.Direction.DESC;
		PageRequest pageable = PageRequest.of(
				safePage,
				safeSize,
				Sort.by(direction, "createdAt").and(Sort.by(direction, "_id")));
		List<WorkspaceActivityEntity> items = mongoTemplate.find(
				new Query(combined).with(pageable), WorkspaceActivityEntity.class);

		int totalPages = total == 0 ? 0 : (int) Math.ceil((double) total / safeSize);
		boolean hasNext = safePage + 1 < totalPages;
		return new ActivityPageResponse(
				items.stream().map(ActivityResponse::from).toList(),
				safePage,
				safeSize,
				total,
				totalPages,
				hasNext);
	}

	public ActivitySummaryResponse getActivitySummary(String currentUserId, String workspaceIdFilter) {
		List<Workspace> accessibleWorkspaces = workspaceRepository.findByMembersUserIdOrderByUpdatedAtDesc(currentUserId);
		List<String> scopedIds = resolveAuthorizedScopeIds(currentUserId, workspaceIdFilter);

		List<WorkspaceFilterOption> workspaceOptions = accessibleWorkspaces.stream()
				.map(ws -> new WorkspaceFilterOption(ws.getId(), ws.getName()))
				.toList();

		Map<String, ActorFilterOption> actorOptionsMap = new LinkedHashMap<>();
		for (Workspace ws : accessibleWorkspaces) {
			if (workspaceIdFilter != null && !workspaceIdFilter.isBlank() && !workspaceIdFilter.equals(ws.getId())) {
				continue;
			}
			if (ws.getMembers() != null) {
				for (WorkspaceMember m : ws.getMembers()) {
					actorOptionsMap.putIfAbsent(
							m.getUserId(),
							new ActorFilterOption(
									m.getUserId(),
									safeLabel(m.getUsername(), "collaborator"),
									initials(m.getUsername())));
				}
			}
		}

		if (scopedIds.isEmpty()) {
			return new ActivitySummaryResponse(
					0L, 0L, 0L, 0L, Map.of(), workspaceOptions, List.copyOf(actorOptionsMap.values()));
		}

		Instant startOfTodayUtc = dateTimeUtil.nowUtc().atZone(ZoneOffset.UTC)
				.truncatedTo(ChronoUnit.DAYS)
				.toInstant();

		long total = activityRepository.countByWorkspaceIdIn(scopedIds);
		long today = activityRepository.countByWorkspaceIdInAndCreatedAtAfter(scopedIds, startOfTodayUtc);
		long activeWorkspaces = mongoTemplate.findDistinct(
				new Query(Criteria.where("workspaceId").in(scopedIds)),
				"workspaceId",
				WorkspaceActivityEntity.class,
				String.class).size();
		long collaboratorActivities = mongoTemplate.count(
				new Query(Criteria.where("workspaceId").in(scopedIds).and("actorUserId").ne(currentUserId)),
				WorkspaceActivityEntity.class);

		Map<String, Long> categoryCounts = new LinkedHashMap<>();
		for (WorkspaceActivityCategory cat : WorkspaceActivityCategory.values()) {
			long count = mongoTemplate.count(
					new Query(Criteria.where("workspaceId").in(scopedIds).and("category").is(cat)),
					WorkspaceActivityEntity.class);
			categoryCounts.put(cat.name(), count);
		}

		return new ActivitySummaryResponse(
				total,
				today,
				activeWorkspaces,
				collaboratorActivities,
				categoryCounts,
				workspaceOptions,
				List.copyOf(actorOptionsMap.values()));
	}

	public ActivityResponse getActivityDetail(String activityId, String currentUserId) {
		authorizationService.validateObjectId(activityId, "Invalid activity ID format");
		WorkspaceActivityEntity entity = activityRepository.findById(activityId)
				.orElseThrow(() -> new ResourceNotFoundException("Activity entry was not found"));
		// Strictly re-check current workspace membership before disclosing any workspace activity detail
		authorizationService.requireWorkspaceMember(entity.getWorkspaceId(), currentUserId);
		return ActivityResponse.from(entity);
	}

	public ActivityMetricsSnapshot getMetricsSnapshot() {
		return new ActivityMetricsSnapshot(
				recordedCount.get(),
				aggregatedEditUpdates.get(),
				failedWriteCount.get(),
				retryCount.get(),
				droppedQueueCount.get(),
				pendingDocumentEdits.size(),
				pendingPresenceLeaves.size(),
				retryQueueSize.get(),
				lastWriteLatencyMs.get());
	}

	// =========================================================================
	// Internal Persistence, Edit Aggregation & Failure Isolation Helpers
	// =========================================================================

	private boolean flushSingleEditKey(EditKey key) {
		PendingEditAggregate batch = pendingDocumentEdits.remove(key);
		if (batch == null || batch.operationCount() <= 0) {
			return false;
		}
		long startedNanos = System.nanoTime();
		try {
			Instant now = dateTimeUtil.nowUtc();
			String wsName = resolveWorkspaceName(key.workspaceId());
			FileMeta fileMeta = resolveFileMeta(key.workspaceId(), key.fileId());
			String actorName = resolveActorDisplayName(key.actorUserId(), null);
			String safeFileName = safeLabel(fileMeta.name(), "document");
			String description = actorName + " edited " + safeFileName + " in " + wsName;

			ActiveEditWindow activeWindow = activeEditWindows.get(key);
			if (activeWindow != null && now.isAfter(activeWindow.expiresAt())) {
				activeEditWindows.remove(key, activeWindow);
				activeWindow = null;
			}
			if (activeWindow == null) {
				Instant cutoff = now.minusMillis(editAggregationWindowMs);
				Optional<WorkspaceActivityEntity> existingInWindow = activityRepository
						.findTopByWorkspaceIdAndResourceIdAndActorUserIdAndEventTypeAndCreatedAtAfterOrderByCreatedAtDesc(
								key.workspaceId(),
								key.fileId(),
								key.actorUserId(),
								WorkspaceActivityType.DOCUMENT_EDITED,
								cutoff);
				if (existingInWindow.isPresent()) {
					WorkspaceActivityEntity ex = existingInWindow.get();
					activeWindow = new ActiveEditWindow(
							ex.getId(),
							ex.getCreatedAt().plusMillis(editAggregationWindowMs));
					activeEditWindows.put(key, activeWindow);
				}
			}

			if (activeWindow != null) {
				Update update = new Update()
						.inc("metadata.operationCount", batch.operationCount())
						.inc("metadata.batchCount", batch.batchCount())
						.set("updatedAt", batch.lastEditedAt())
						.set("workspaceName", wsName)
						.set("resourceName", safeFileName)
						.set("description", description);
				WorkspaceActivityEntity updated = mongoTemplate.findAndModify(
						new Query(Criteria.where("_id").is(activeWindow.activityId())),
						update,
						FindAndModifyOptions.options().returnNew(true),
						WorkspaceActivityEntity.class);
				if (updated != null) {
					aggregatedEditUpdates.incrementAndGet();
					lastWriteLatencyMs.set(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos));
					publishRealtime(ActivityResponse.from(updated), true, null);
					return true;
				}
				activeEditWindows.remove(key, activeWindow);
			}

			Map<String, Object> metadata = new LinkedHashMap<>();
			metadata.put("operationCount", batch.operationCount());
			metadata.put("batchCount", batch.batchCount());
			if (fileMeta.language() != null && !fileMeta.language().isBlank()) {
				metadata.put("language", fileMeta.language());
			}
			WorkspaceActivityEntity created = new WorkspaceActivityEntity(
					key.workspaceId(),
					wsName,
					key.actorUserId(),
					actorName,
					initials(actorName),
					WorkspaceActivityType.DOCUMENT_EDITED,
					"edited",
					description,
					"FILE",
					key.fileId(),
					safeFileName,
					null,
					null,
					null,
					metadata,
					batch.firstEditedAt(),
					batch.lastEditedAt());
			WorkspaceActivityEntity saved = activityRepository.save(created);
			activeEditWindows.put(
					key,
					new ActiveEditWindow(saved.getId(), batch.firstEditedAt().plusMillis(editAggregationWindowMs)));
			recordedCount.incrementAndGet();
			lastWriteLatencyMs.set(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos));
			publishRealtime(ActivityResponse.from(saved), false, null);
			return true;
		} catch (Exception ex) {
			failedWriteCount.incrementAndGet();
			log.warn("Activity edit flush failed for workspace={} file={} (isolated, will retry/restore batch): {}",
					key.workspaceId(), key.fileId(), ex.getMessage());
			// Restore op count into pending edits if small enough so transient DB blips do not drop edit summary
			pendingDocumentEdits.compute(key, (ignored, newer) -> newer == null
					? batch
					: new PendingEditAggregate(
							batch.operationCount() + newer.operationCount(),
							batch.batchCount() + newer.batchCount(),
							batch.firstEditedAt(),
							newer.lastEditedAt()));
			return false;
		}
	}

	private void emitCollaboratorLeft(PresenceKey key, PendingPresenceLeave leave) {
		recentCollaboratorJoins.remove(key);
		String wsName = resolveWorkspaceName(key.workspaceId());
		String actorName = resolveActorDisplayName(key.userId(), leave.username());
		String docName = (leave.previousDocumentId() != null && !leave.previousDocumentId().isBlank())
				? resolveFileMeta(key.workspaceId(), leave.previousDocumentId()).name()
				: null;
		Map<String, Object> meta = docName != null
				? Map.of("lastFileId", leave.previousDocumentId(), "lastFileName", docName)
				: Map.of();
		persistImmediateActivity(
				key.workspaceId(),
				wsName,
				key.userId(),
				actorName,
				WorkspaceActivityType.COLLABORATOR_LEFT,
				"left",
				actorName + " left " + wsName,
				"ROOM",
				key.workspaceId(),
				wsName,
				null,
				null,
				null,
				meta,
				null);
	}

	private void persistImmediateActivity(
			String workspaceId,
			String workspaceName,
			String actorUserId,
			String actorDisplayName,
			WorkspaceActivityType eventType,
			String action,
			String description,
			String resourceType,
			String resourceId,
			String resourceName,
			String previousResourceName,
			String targetUserId,
			String targetDisplayName,
			Map<String, Object> metadata,
			Collection<String> explicitRecipients) {
		if (workspaceId == null || actorUserId == null || eventType == null) {
			return;
		}
		Instant now = dateTimeUtil.nowUtc();
		WorkspaceActivityEntity entity = new WorkspaceActivityEntity(
				workspaceId,
				safeLabel(workspaceName, "workspace"),
				actorUserId,
				safeLabel(actorDisplayName, "collaborator"),
				initials(actorDisplayName),
				eventType,
				action,
				description,
				resourceType,
				resourceId,
				resourceName,
				previousResourceName,
				targetUserId,
				targetDisplayName,
				sanitizeMetadata(metadata),
				now,
				now);

		long startedNanos = System.nanoTime();
		try {
			WorkspaceActivityEntity saved = activityRepository.save(entity);
			recordedCount.incrementAndGet();
			lastWriteLatencyMs.set(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos));
			publishRealtime(ActivityResponse.from(saved), false, explicitRecipients);
		} catch (Exception ex) {
			failedWriteCount.incrementAndGet();
			log.warn("Activity write failed for type={} workspace={} (isolating failure and queueing retry): {}",
					eventType, workspaceId, ex.getMessage());
			enqueueRetry(entity, explicitRecipients != null ? List.copyOf(explicitRecipients) : null, 1);
		}
	}

	private void enqueueRetry(
			WorkspaceActivityEntity entity,
			List<String> recipients,
			int attempt) {
		if (attempt > MAX_RETRY_ATTEMPTS || retryQueueSize.get() >= MAX_RETRY_QUEUE_SIZE) {
			return;
		}
		if (retryQueue.offer(new RetryActivityTask(entity, recipients, attempt))) {
			retryQueueSize.incrementAndGet();
		}
	}

	private void processRetries() {
		int maxBatch = 32;
		for (int i = 0; i < maxBatch; i++) {
			RetryActivityTask task = retryQueue.poll();
			if (task == null) {
				break;
			}
			retryQueueSize.decrementAndGet();
			retryCount.incrementAndGet();
			try {
				WorkspaceActivityEntity saved = activityRepository.save(task.entity());
				recordedCount.incrementAndGet();
				publishRealtime(ActivityResponse.from(saved), false, task.recipients());
			} catch (Exception ex) {
				failedWriteCount.incrementAndGet();
				if (task.attempt() < MAX_RETRY_ATTEMPTS) {
					enqueueRetry(task.entity(), task.recipients(), task.attempt() + 1);
				}
			}
		}
	}

	private void publishRealtime(
			ActivityResponse response,
			boolean isUpdate,
			Collection<String> explicitRecipients) {
		ActivityRealtimePublisher pub = realtimePublisherProvider != null
				? realtimePublisherProvider.getIfAvailable()
				: null;
		if (pub != null) {
			try {
				pub.publishActivity(response, isUpdate, explicitRecipients);
			} catch (Exception ex) {
				log.warn("Real-time activity publish failed cleanly for id={}: {}",
						response.id(), ex.getMessage());
			}
		}
	}

	private void enqueueAsyncTask(Runnable task) {
		if (shuttingDown.get()) {
			return;
		}
		try {
			asyncWriterExecutor.execute(() -> {
				try {
					task.run();
				} catch (Exception ex) {
					log.warn("Asynchronous activity task failed cleanly: {}", ex.getMessage());
				}
			});
		} catch (Exception ex) {
			droppedQueueCount.incrementAndGet();
		}
	}

	private List<String> resolveAuthorizedScopeIds(String currentUserId, String workspaceIdFilter) {
		if (workspaceIdFilter != null && !workspaceIdFilter.isBlank()) {
			String trimmed = workspaceIdFilter.trim();
			Workspace ws = authorizationService.requireWorkspaceMember(trimmed, currentUserId);
			return List.of(ws.getId());
		}
		return workspaceRepository.findByMembersUserIdOrderByUpdatedAtDesc(currentUserId).stream()
				.map(Workspace::getId)
				.toList();
	}

	private boolean hasRecentEditWindow(EditKey key, Instant now) {
		ActiveEditWindow win = activeEditWindows.get(key);
		if (win != null && !now.isAfter(win.expiresAt())) {
			return true;
		}
		Instant cutoff = now.minusMillis(editAggregationWindowMs);
		return activityRepository
				.findTopByWorkspaceIdAndResourceIdAndActorUserIdAndEventTypeAndCreatedAtAfterOrderByCreatedAtDesc(
						key.workspaceId(),
						key.fileId(),
						key.actorUserId(),
						WorkspaceActivityType.DOCUMENT_EDITED,
						cutoff)
				.isPresent();
	}

	private void purgeWorkspaceState(String workspaceId) {
		pendingDocumentEdits.keySet().removeIf(k -> workspaceId.equals(k.workspaceId()));
		activeEditWindows.keySet().removeIf(k -> workspaceId.equals(k.workspaceId()));
		pendingPresenceLeaves.keySet().removeIf(k -> workspaceId.equals(k.workspaceId()));
		recentCollaboratorJoins.keySet().removeIf(k -> workspaceId.equals(k.workspaceId()));
	}

	private void purgeWorkspaceUserState(String workspaceId, String userId) {
		pendingDocumentEdits.keySet().removeIf(k -> workspaceId.equals(k.workspaceId()) && userId.equals(k.actorUserId()));
		activeEditWindows.keySet().removeIf(k -> workspaceId.equals(k.workspaceId()) && userId.equals(k.actorUserId()));
		PresenceKey pKey = new PresenceKey(workspaceId, userId);
		pendingPresenceLeaves.remove(pKey);
		recentCollaboratorJoins.remove(pKey);
	}

	private String resolveWorkspaceName(String workspaceId) {
		if (workspaceId == null) return "workspace";
		String cached = workspaceNameCache.get(workspaceId);
		if (cached != null) return cached;
		String name = workspaceRepository.findById(workspaceId)
				.map(Workspace::getName)
				.orElse("workspace");
		workspaceNameCache.put(workspaceId, name);
		return name;
	}

	private String resolveActorDisplayName(String userId, String providedUsername) {
		if (providedUsername != null && !providedUsername.isBlank()) {
			if (userId != null) {
				usernameCache.put(userId, providedUsername);
			}
			return providedUsername;
		}
		if (userId == null || userId.isBlank()) {
			return "collaborator";
		}
		String cached = usernameCache.get(userId);
		if (cached != null) return cached;
		String resolved = userRepository.findById(userId)
				.map(User::getUsername)
				.orElse("collaborator");
		usernameCache.put(userId, resolved);
		return resolved;
	}

	private FileMeta resolveFileMeta(String workspaceId, String fileId) {
		if (fileId == null || fileId.isBlank()) {
			return new FileMeta("document", null);
		}
		FileMeta cached = fileMetaCache.get(fileId);
		if (cached != null) return cached;
		FileMeta loaded = workspaceFileRepository.findByIdAndWorkspaceId(fileId, workspaceId)
				.map(f -> new FileMeta(safeLabel(f.getName(), "document"), f.getLanguage()))
				.orElse(new FileMeta("document", null));
		fileMetaCache.put(fileId, loaded);
		return loaded;
	}

	private void cacheWorkspaceName(String workspaceId, String name) {
		if (workspaceId != null && name != null && !name.isBlank()) {
			workspaceNameCache.put(workspaceId, name);
		}
	}

	private void cacheUsername(String userId, String username) {
		if (userId != null && username != null && !username.isBlank()) {
			usernameCache.put(userId, username);
		}
	}

	private void cacheFileMeta(WorkspaceFile file) {
		if (file != null && file.getId() != null && file.getName() != null) {
			fileMetaCache.put(file.getId(), new FileMeta(file.getName(), file.getLanguage()));
		}
	}

	private static List<String> memberIdsOf(Workspace workspace) {
		if (workspace == null || workspace.getMembers() == null) {
			return List.of();
		}
		return workspace.getMembers().stream().map(WorkspaceMember::getUserId).toList();
	}

	private String normalizeOptionalId(String raw, String errMessage) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		String trimmed = raw.trim();
		authorizationService.validateObjectId(trimmed, errMessage);
		return trimmed;
	}

	private DateBounds parseDateBounds(String dateRange, String fromIso, String toIso) {
		Instant from = parseOptionalInstant(fromIso, "from");
		Instant to = parseOptionalInstant(toIso, "to");
		if (from == null && dateRange != null && !dateRange.isBlank()) {
			Instant now = dateTimeUtil.nowUtc();
			switch (dateRange.trim().toLowerCase(Locale.ROOT)) {
				case "today" -> from = now.atZone(ZoneOffset.UTC).truncatedTo(ChronoUnit.DAYS).toInstant();
				case "7d", "week", "last_7_days" -> from = now.minusSeconds(7L * 86400L);
				case "30d", "month", "last_30_days" -> from = now.minusSeconds(30L * 86400L);
				case "all" -> { /* no lower bound */ }
				default -> throw new IllegalArgumentException("Unsupported dateRange filter: " + dateRange);
			}
		}
		if (from != null && to != null && from.isAfter(to)) {
			throw new IllegalArgumentException("Date filter 'from' cannot be after 'to'");
		}
		return new DateBounds(from, to);
	}

	private static Instant parseOptionalInstant(String raw, String field) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		try {
			return Instant.parse(raw.trim());
		} catch (Exception ex) {
			throw new IllegalArgumentException("Invalid ISO-8601 timestamp for '" + field + "'");
		}
	}

	private static FilterSpec parseTypeOrCategory(String raw) {
		if (raw == null || raw.isBlank() || "ALL".equalsIgnoreCase(raw.trim())) {
			return new FilterSpec(null, null);
		}
		String upper = raw.trim().toUpperCase(Locale.ROOT);
		// Accept convenience plural/alias category strings seamlessly
		switch (upper) {
			case "DOCUMENTS" -> upper = "DOCUMENT";
			case "FILES", "FOLDERS", "FILE_AND_FOLDER" -> upper = "FILE";
			case "REVISIONS" -> upper = "REVISION";
			case "MEMBERSHIP", "SHARING_AND_MEMBERSHIP" -> upper = "SHARING";
			case "WORKSPACES" -> upper = "WORKSPACE";
			default -> { }
		}
		try {
			return new FilterSpec(WorkspaceActivityType.valueOf(upper), null);
		} catch (IllegalArgumentException ignored) {
			try {
				return new FilterSpec(null, WorkspaceActivityCategory.valueOf(upper));
			} catch (IllegalArgumentException ex) {
				throw new IllegalArgumentException("Unsupported activity eventType/category filter: " + raw);
			}
		}
	}

	private static Map<String, Object> sanitizeMetadata(Map<String, Object> raw) {
		if (raw == null || raw.isEmpty()) {
			return Map.of();
		}
		Map<String, Object> safe = new LinkedHashMap<>();
		for (Map.Entry<String, Object> entry : raw.entrySet()) {
			String key = entry.getKey();
			if (key == null || SENSITIVE_META_KEYS.contains(key) || entry.getValue() == null) {
				continue;
			}
			safe.put(key, entry.getValue());
		}
		return safe;
	}

	private static String safeLabel(String value, String fallback) {
		return value != null && !value.isBlank() ? value : fallback;
	}

	private static String initials(String username) {
		if (username == null || username.isBlank()) {
			return "U";
		}
		String trimmed = username.trim();
		return trimmed.substring(0, Math.min(2, trimmed.length())).toUpperCase(Locale.ROOT);
	}

	private static <K, V> Map<K, V> lruMap() {
		return Collections.synchronizedMap(new LinkedHashMap<>(128, 0.75f, true) {
			@Override
			protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
				return size() > MAX_CACHE_ENTRIES;
			}
		});
	}

	private record EditKey(String workspaceId, String fileId, String actorUserId) {
	}

	private record PresenceKey(String workspaceId, String userId) {
	}

	private record PendingEditAggregate(
			int operationCount,
			int batchCount,
			Instant firstEditedAt,
			Instant lastEditedAt) {
		PendingEditAggregate accumulate(int addedOps, Instant timestamp) {
			return new PendingEditAggregate(
					this.operationCount + addedOps,
					this.batchCount + 1,
					this.firstEditedAt,
					timestamp);
		}
	}

	private record ActiveEditWindow(String activityId, Instant expiresAt) {
	}

	private record PendingPresenceLeave(String username, String previousDocumentId, Instant leftAt) {
	}

	private record RetryActivityTask(
			WorkspaceActivityEntity entity,
			List<String> recipients,
			int attempt) {
	}

	private record FileMeta(String name, String language) {
	}

	private record DateBounds(Instant from, Instant to) {
	}

	private record FilterSpec(WorkspaceActivityType eventType, WorkspaceActivityCategory category) {
	}

	public record ActivityMetricsSnapshot(
			long recordedCount,
			long aggregatedEditUpdates,
			long failedWriteCount,
			long retryCount,
			long droppedQueueCount,
			int pendingEditBuckets,
			int pendingLeaveCount,
			int retryQueueSize,
			long lastWriteLatencyMs) {
	}
}
