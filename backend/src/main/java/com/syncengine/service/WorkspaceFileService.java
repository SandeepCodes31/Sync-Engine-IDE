package com.syncengine.service;

import com.syncengine.activity.service.WorkspaceActivityService;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService;
import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.dto.request.CreateFileRequest;
import com.syncengine.dto.request.CreateFolderRequest;
import com.syncengine.dto.request.ImportFilesRequest;
import com.syncengine.dto.request.ImportFilesRequest.ConflictStrategy;
import com.syncengine.dto.request.ImportFilesRequest.ImportFileEntry;
import com.syncengine.dto.request.MaterializeFileContentRequest;
import com.syncengine.dto.request.MoveItemRequest;
import com.syncengine.dto.request.RenameFileRequest;
import com.syncengine.dto.request.SaveFileContentRequest;
import com.syncengine.dto.response.ImportFilesResponse;
import com.syncengine.dto.response.ImportFilesResponse.ImportItemError;
import com.syncengine.dto.response.WorkspaceFileResponse;
import com.syncengine.dto.response.WorkspaceFileTreeNodeResponse;
import com.syncengine.exception.DuplicateResourceException;
import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.exception.RevisionConflictException;
import com.syncengine.mapper.WorkspaceFileMapper;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.revision.service.DocumentRevisionService;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.util.FileMetadataUtil;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

@Service
public class WorkspaceFileService {

	private static final long FILE_AUTH_CACHE_TTL_MS = 3_000L;
	private static final int MAX_CACHED_FILES = 8192;

	private final WorkspaceFileRepository workspaceFileRepository;
	private final WorkspaceAuthorizationService authorizationService;
	private final ConcurrentHashMap<String, CachedAuthorizedFile> authorizedFileCache = new ConcurrentHashMap<>();
	private final WorkspaceFileMapper workspaceFileMapper;
	private final FileMetadataUtil fileMetadataUtil;
	private final DateTimeUtil dateTimeUtil;
	private final ObjectProvider<WorkspaceFileEventPublisher> eventPublisherProvider;
	private final CrdtPersistenceService crdtPersistenceService;
	private final ObjectProvider<DocumentCollaborationManager> documentCollaborationManagerProvider;
	private ObjectProvider<RgaPersistenceService> rgaPersistenceServiceProvider;
	private ObjectProvider<DocumentRevisionService> documentRevisionServiceProvider;
	private ObjectProvider<WorkspaceActivityService> activityServiceProvider;

	public WorkspaceFileService(
			WorkspaceFileRepository workspaceFileRepository,
			WorkspaceAuthorizationService authorizationService,
			WorkspaceFileMapper workspaceFileMapper,
			FileMetadataUtil fileMetadataUtil,
			DateTimeUtil dateTimeUtil,
			ObjectProvider<WorkspaceFileEventPublisher> eventPublisherProvider,
			CrdtPersistenceService crdtPersistenceService,
			ObjectProvider<DocumentCollaborationManager> documentCollaborationManagerProvider) {
		this.workspaceFileRepository = workspaceFileRepository;
		this.authorizationService = authorizationService;
		this.workspaceFileMapper = workspaceFileMapper;
		this.fileMetadataUtil = fileMetadataUtil;
		this.dateTimeUtil = dateTimeUtil;
		this.eventPublisherProvider = eventPublisherProvider;
		this.crdtPersistenceService = crdtPersistenceService;
		this.documentCollaborationManagerProvider = documentCollaborationManagerProvider;
	}

	@Autowired(required = false)
	public void setRgaPersistenceServiceProvider(
			ObjectProvider<RgaPersistenceService> rgaPersistenceServiceProvider) {
		this.rgaPersistenceServiceProvider = rgaPersistenceServiceProvider;
	}

	@Autowired(required = false)
	public void setDocumentRevisionServiceProvider(
			ObjectProvider<DocumentRevisionService> documentRevisionServiceProvider) {
		this.documentRevisionServiceProvider = documentRevisionServiceProvider;
	}

	@Autowired(required = false)
	public void setActivityServiceProvider(ObjectProvider<WorkspaceActivityService> activityServiceProvider) {
		this.activityServiceProvider = activityServiceProvider;
	}

	public List<WorkspaceFileTreeNodeResponse> getWorkspaceFileTree(String workspaceId, String actorUserId) {
		authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		List<WorkspaceFile> items = workspaceFileRepository.findByWorkspaceIdOrderByTypeAscNameAsc(workspaceId);
		return workspaceFileMapper.toTree(items);
	}

	public WorkspaceFileResponse createFile(
			String workspaceId,
			String actorUserId,
			String actorUsername,
			CreateFileRequest request) {
		authorizationService.requireEditorAccess(workspaceId, actorUserId);

		String sanitizedName = fileMetadataUtil.validateAndSanitizeName(request.name());
		String parentId = normalizeParentId(request.parentId());
		WorkspaceFile parentFolder = resolveParentFolder(workspaceId, parentId);
		ensureUniqueSiblingName(workspaceId, parentId, sanitizedName, null);

		String language = fileMetadataUtil.resolveLanguage(sanitizedName, request.language());
		String content = request.content() != null ? request.content() : "";
		String path = fileMetadataUtil.buildPath(
				parentFolder != null ? parentFolder.getPath() : null,
				sanitizedName);
		Instant now = dateTimeUtil.nowUtc();

		WorkspaceFile entity = new WorkspaceFile(
				workspaceId,
				sanitizedName,
				path,
				parentId,
				WorkspaceFileType.FILE,
				language,
				content,
				0L,
				actorUserId,
				actorUserId,
				now,
				now);

		WorkspaceFile saved = saveWithConflictHandling(entity, sanitizedName);
		if (rgaPersistenceServiceProvider != null) {
			rgaPersistenceServiceProvider.ifAvailable(rga -> rga.initializeFileBaseline(saved, actorUserId));
		}
		if (documentRevisionServiceProvider != null) {
			documentRevisionServiceProvider.ifAvailable(
					rev -> rev.recordInitialRevision(saved, actorUserId, actorUsername));
		}
		eventPublisherProvider.ifAvailable(pub -> pub.publishFileCreated(saved, actorUserId, actorUsername));
		withActivity(act -> act.recordFileCreated(saved, actorUserId, actorUsername));
		return workspaceFileMapper.toResponse(saved);
	}

	public WorkspaceFileResponse createFolder(
			String workspaceId,
			String actorUserId,
			String actorUsername,
			CreateFolderRequest request) {
		authorizationService.requireEditorAccess(workspaceId, actorUserId);

		String sanitizedName = fileMetadataUtil.validateAndSanitizeName(request.name());
		String parentId = normalizeParentId(request.parentId());
		WorkspaceFile parentFolder = resolveParentFolder(workspaceId, parentId);
		ensureUniqueSiblingName(workspaceId, parentId, sanitizedName, null);

		String path = fileMetadataUtil.buildPath(
				parentFolder != null ? parentFolder.getPath() : null,
				sanitizedName);
		Instant now = dateTimeUtil.nowUtc();

		WorkspaceFile entity = new WorkspaceFile(
				workspaceId,
				sanitizedName,
				path,
				parentId,
				WorkspaceFileType.FOLDER,
				null,
				null,
				0L,
				actorUserId,
				actorUserId,
				now,
				now);

		WorkspaceFile saved = saveWithConflictHandling(entity, sanitizedName);
		eventPublisherProvider.ifAvailable(pub -> pub.publishFolderCreated(saved, actorUserId, actorUsername));
		withActivity(act -> act.recordFolderCreated(saved, actorUserId, actorUsername));
		return workspaceFileMapper.toResponse(saved);
	}

	public WorkspaceFileResponse getFile(String workspaceId, String fileId, String actorUserId) {
		authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		WorkspaceFile file = findWorkspaceItemOrThrow(workspaceId, fileId);
		if (file.getType() != WorkspaceFileType.FILE) {
			throw new IllegalArgumentException("Requested item is a folder, not a file");
		}
		DocumentCollaborationManager collabManager = documentCollaborationManagerProvider.getIfAvailable();
		java.util.Optional<String> liveVisibleText = collabManager != null
				? collabManager.getAuthoritativeVisibleText(workspaceId, fileId)
				: java.util.Optional.empty();
		if (liveVisibleText.isPresent()) {
			file.setContent(liveVisibleText.get());
		} else if (rgaPersistenceServiceProvider != null) {
			RgaPersistenceService rga = rgaPersistenceServiceProvider.getIfAvailable();
			if (rga != null) {
				rga.resolvePersistedVisibleText(file).ifPresent(file::setContent);
			}
		}
		return workspaceFileMapper.toResponse(file);
	}

	public WorkspaceFileResponse saveFileContent(
			String workspaceId,
			String fileId,
			String actorUserId,
			String actorUsername,
			SaveFileContentRequest request) {
		authorizationService.requireEditorAccess(workspaceId, actorUserId);
		WorkspaceFile file = findWorkspaceItemOrThrow(workspaceId, fileId);
		if (file.getType() != WorkspaceFileType.FILE) {
			throw new IllegalArgumentException("Cannot save content to a folder");
		}

		if (request.expectedRevision() != null && !request.expectedRevision().equals(file.getRevision())) {
			throw new RevisionConflictException(
					"File has been updated to revision " + file.getRevision() + " by another session. Reload before saving.");
		}

		file.setContent(request.content());
		file.setRevision(file.getRevision() + 1);
		file.setLastModifiedBy(actorUserId);
		file.setUpdatedAt(dateTimeUtil.nowUtc());

		WorkspaceFile saved = workspaceFileRepository.save(file);
		evictFileCache(workspaceId, saved.getId());
		if (rgaPersistenceServiceProvider != null) {
			rgaPersistenceServiceProvider.ifAvailable(
					rga -> rga.synchronizeFromRestSave(saved, actorUserId, false));
		}
		if (documentRevisionServiceProvider != null) {
			documentRevisionServiceProvider.ifAvailable(
					rev -> rev.onPersistedRestSave(saved, actorUserId, actorUsername));
		}
		documentCollaborationManagerProvider.ifAvailable(
				manager -> manager.notifyFileRevisionSaved(workspaceId, saved.getId(), saved.getRevision()));
		eventPublisherProvider.ifAvailable(pub -> pub.publishFileSaved(saved, actorUserId, actorUsername));
		withActivity(act -> act.recordFileSaved(saved, actorUserId, actorUsername));
		return workspaceFileMapper.toResponse(saved);
	}

	public WorkspaceFileResponse materializeFileContent(
			String workspaceId,
			String fileId,
			String actorUserId,
			String actorUsername,
			MaterializeFileContentRequest request) {
		authorizationService.requireEditorAccess(workspaceId, actorUserId);
		WorkspaceFile file = findWorkspaceItemOrThrow(workspaceId, fileId);
		if (file.getType() != WorkspaceFileType.FILE) {
			throw new IllegalArgumentException("Cannot materialize content to a folder");
		}

		// Do not overwrite newer materialized plain-text state with an older CRDT sequence
		if (!crdtPersistenceService.recordMaterializedSequence(
				workspaceId, file.getId(), request.crdtSequence())) {
			return workspaceFileMapper.toResponse(file);
		}

		file.setContent(request.content());
		file.setRevision(file.getRevision() + 1);
		file.setLastModifiedBy(actorUserId);
		file.setUpdatedAt(dateTimeUtil.nowUtc());

		WorkspaceFile saved = workspaceFileRepository.save(file);
		evictFileCache(workspaceId, saved.getId());
		if (rgaPersistenceServiceProvider != null) {
			rgaPersistenceServiceProvider.ifAvailable(
					rga -> rga.synchronizeFromRestSave(saved, actorUserId, false));
		}
		if (documentRevisionServiceProvider != null) {
			documentRevisionServiceProvider.ifAvailable(
					rev -> rev.onPersistedRestSave(saved, actorUserId, actorUsername));
		}
		documentCollaborationManagerProvider.ifAvailable(
				manager -> manager.notifyFileRevisionSaved(workspaceId, saved.getId(), saved.getRevision()));
		eventPublisherProvider.ifAvailable(pub -> pub.publishFileSaved(saved, actorUserId, actorUsername));
		withActivity(act -> act.recordFileSaved(saved, actorUserId, actorUsername));
		return workspaceFileMapper.toResponse(saved);
	}

	public WorkspaceFileResponse renameItem(
			String workspaceId,
			String itemId,
			String actorUserId,
			String actorUsername,
			RenameFileRequest request) {
		authorizationService.requireEditorAccess(workspaceId, actorUserId);
		WorkspaceFile item = findWorkspaceItemOrThrow(workspaceId, itemId);

		String sanitizedName = fileMetadataUtil.validateAndSanitizeName(request.name());
		ensureUniqueSiblingName(workspaceId, item.getParentId(), sanitizedName, item.getId());

		WorkspaceFile parentFolder = item.getParentId() != null
				? resolveParentFolder(workspaceId, item.getParentId())
				: null;

		String previousName = item.getName();
		String oldPath = item.getPath();
		String newPath = fileMetadataUtil.buildPath(
				parentFolder != null ? parentFolder.getPath() : null,
				sanitizedName);
		Instant now = dateTimeUtil.nowUtc();

		item.setName(sanitizedName);
		item.setPath(newPath);
		if (item.getType() == WorkspaceFileType.FILE) {
			item.setLanguage(fileMetadataUtil.detectLanguageFromFilename(sanitizedName));
		}
		item.setLastModifiedBy(actorUserId);
		item.setUpdatedAt(now);

		WorkspaceFile saved = saveWithConflictHandling(item, sanitizedName);
		evictFileCache(workspaceId, saved.getId());

		if (saved.getType() == WorkspaceFileType.FOLDER && !oldPath.equals(newPath)) {
			updateDescendantPaths(workspaceId, oldPath, newPath, now);
		} else if (saved.getType() == WorkspaceFileType.FILE && rgaPersistenceServiceProvider != null) {
			rgaPersistenceServiceProvider.ifAvailable(rga -> rga.renameDocumentMetadata(saved));
		}

		eventPublisherProvider.ifAvailable(pub -> pub.publishItemRenamed(saved, actorUserId, actorUsername));
		withActivity(act -> act.recordItemRenamed(saved, previousName, actorUserId, actorUsername));
		return workspaceFileMapper.toResponse(saved);
	}

	public WorkspaceFileResponse moveItem(
			String workspaceId,
			String itemId,
			String actorUserId,
			String actorUsername,
			MoveItemRequest request) {
		authorizationService.requireEditorAccess(workspaceId, actorUserId);
		WorkspaceFile item = findWorkspaceItemOrThrow(workspaceId, itemId);

		String targetParentId = normalizeParentId(request != null ? request.targetParentId() : null);
		if (java.util.Objects.equals(item.getParentId(), targetParentId)) {
			return workspaceFileMapper.toResponse(item);
		}
		if (item.getType() == WorkspaceFileType.FOLDER && targetParentId != null) {
			List<String> subtreeIds = collectFolderAndDescendantIds(workspaceId, item.getId());
			if (subtreeIds.contains(targetParentId)) {
				throw new IllegalArgumentException("Cannot move a folder inside itself or one of its subfolders");
			}
		}

		WorkspaceFile targetParent = resolveParentFolder(workspaceId, targetParentId);
		ensureUniqueSiblingName(workspaceId, targetParentId, item.getName(), item.getId());

		String oldPath = item.getPath();
		String newPath = fileMetadataUtil.buildPath(
				targetParent != null ? targetParent.getPath() : null,
				item.getName());
		Instant now = dateTimeUtil.nowUtc();

		item.setParentId(targetParentId);
		item.setPath(newPath);
		item.setLastModifiedBy(actorUserId);
		item.setUpdatedAt(now);

		WorkspaceFile saved = saveWithConflictHandling(item, item.getName());
		evictFileCache(workspaceId, saved.getId());

		if (saved.getType() == WorkspaceFileType.FOLDER && oldPath != null && !oldPath.equals(newPath)) {
			updateDescendantPaths(workspaceId, oldPath, newPath, now);
		} else if (saved.getType() == WorkspaceFileType.FILE && rgaPersistenceServiceProvider != null) {
			rgaPersistenceServiceProvider.ifAvailable(rga -> rga.renameDocumentMetadata(saved));
		}

		eventPublisherProvider.ifAvailable(pub -> pub.publishItemMoved(saved, actorUserId, actorUsername));
		withActivity(act -> act.recordItemMoved(saved, oldPath, actorUserId, actorUsername));
		return workspaceFileMapper.toResponse(saved);
	}

	public WorkspaceFileResponse duplicateItem(
			String workspaceId,
			String itemId,
			String actorUserId,
			String actorUsername) {
		authorizationService.requireEditorAccess(workspaceId, actorUserId);
		WorkspaceFile source = findWorkspaceItemOrThrow(workspaceId, itemId);
		WorkspaceFile parentFolder = source.getParentId() != null
				? resolveParentFolder(workspaceId, source.getParentId())
				: null;
		String uniqueCopyName = generateUniqueCopyName(workspaceId, source.getParentId(), source.getName(),
				source.getType() == WorkspaceFileType.FOLDER);
		Instant now = dateTimeUtil.nowUtc();

		WorkspaceFile rootCopy = copySubtree(
				workspaceId,
				source,
				source.getParentId(),
				parentFolder != null ? parentFolder.getPath() : null,
				uniqueCopyName,
				actorUserId,
				actorUsername,
				now);

		if (rootCopy.getType() == WorkspaceFileType.FILE) {
			eventPublisherProvider.ifAvailable(pub -> pub.publishFileCreated(rootCopy, actorUserId, actorUsername));
			withActivity(act -> act.recordFileCreated(rootCopy, actorUserId, actorUsername));
		} else {
			eventPublisherProvider.ifAvailable(pub -> pub.publishFolderCreated(rootCopy, actorUserId, actorUsername));
			withActivity(act -> act.recordFolderCreated(rootCopy, actorUserId, actorUsername));
		}
		return workspaceFileMapper.toResponse(rootCopy);
	}

	public ImportFilesResponse importFiles(
			String workspaceId,
			String actorUserId,
			String actorUsername,
			ImportFilesRequest request) {
		authorizationService.requireEditorAccess(workspaceId, actorUserId);
		String baseParentId = normalizeParentId(request.targetParentId());
		WorkspaceFile baseParentFolder = resolveParentFolder(workspaceId, baseParentId);
		ConflictStrategy strategy = request.conflictStrategy() != null
				? request.conflictStrategy()
				: ConflictStrategy.RENAME;

		List<WorkspaceFile> existingItems = workspaceFileRepository.findByWorkspaceIdOrderByTypeAscNameAsc(workspaceId);
		Map<String, WorkspaceFile> foldersByPath = new HashMap<>();
		for (WorkspaceFile item : existingItems) {
			if (item.getType() == WorkspaceFileType.FOLDER && item.getPath() != null) {
				foldersByPath.put(item.getPath(), item);
			}
		}

		List<WorkspaceFileResponse> importedFiles = new ArrayList<>();
		List<WorkspaceFileResponse> createdFolders = new ArrayList<>();
		List<String> skippedPaths = new ArrayList<>();
		List<ImportItemError> errors = new ArrayList<>();
		Instant now = dateTimeUtil.nowUtc();

		for (ImportFileEntry entry : request.entries()) {
			String rawRelPath = entry.relativePath();
			try {
				List<String> segments = sanitizeRelativePathSegments(rawRelPath);
				if (segments.isEmpty()) {
					errors.add(new ImportItemError(rawRelPath, "Invalid empty relative path"));
					continue;
				}
				String currentParentId = baseParentId;
				String currentParentPath = baseParentFolder != null ? baseParentFolder.getPath() : null;

				for (int i = 0; i < segments.size() - 1; i++) {
					String folderName = fileMetadataUtil.validateAndSanitizeName(segments.get(i));
					String candidateFolderPath = fileMetadataUtil.buildPath(currentParentPath, folderName);
					WorkspaceFile folder = foldersByPath.get(candidateFolderPath);
					if (folder == null) {
						WorkspaceFile existingAtPath = findSiblingByName(workspaceId, currentParentId, folderName);
						if (existingAtPath != null) {
							if (existingAtPath.getType() != WorkspaceFileType.FOLDER) {
								throw new IllegalArgumentException(
										"A file with the name '" + folderName + "' blocks folder creation");
							}
							folder = existingAtPath;
						} else {
							WorkspaceFile folderEntity = new WorkspaceFile(
									workspaceId,
									folderName,
									candidateFolderPath,
									currentParentId,
									WorkspaceFileType.FOLDER,
									null,
									null,
									0L,
									actorUserId,
									actorUserId,
									now,
									now);
							folder = saveWithConflictHandling(folderEntity, folderName);
							createdFolders.add(workspaceFileMapper.toResponse(folder));
							final WorkspaceFile createdFolderFinal = folder;
							withActivity(act -> act.recordFolderCreated(createdFolderFinal, actorUserId, actorUsername));
						}
						foldersByPath.put(candidateFolderPath, folder);
					}
					currentParentId = folder.getId();
					currentParentPath = folder.getPath();
				}

				String requestedFileName = fileMetadataUtil.validateAndSanitizeName(segments.get(segments.size() - 1));
				String content = entry.content() != null ? entry.content() : "";
				WorkspaceFile existingSibling = findSiblingByName(workspaceId, currentParentId, requestedFileName);

				if (existingSibling != null) {
					if (existingSibling.getType() == WorkspaceFileType.FOLDER) {
						errors.add(new ImportItemError(rawRelPath,
								"A folder named '" + requestedFileName + "' already exists at target location"));
						continue;
					}
					if (strategy == ConflictStrategy.SKIP) {
						skippedPaths.add(rawRelPath);
						continue;
					}
					if (strategy == ConflictStrategy.OVERWRITE) {
						existingSibling.setContent(content);
						existingSibling.setRevision(existingSibling.getRevision() + 1);
						existingSibling.setLastModifiedBy(actorUserId);
						existingSibling.setUpdatedAt(now);
						WorkspaceFile saved = workspaceFileRepository.save(existingSibling);
						if (rgaPersistenceServiceProvider != null) {
							rgaPersistenceServiceProvider.ifAvailable(
									rga -> rga.synchronizeFromRestSave(saved, actorUserId, false));
						}
						if (documentRevisionServiceProvider != null) {
							documentRevisionServiceProvider.ifAvailable(
									rev -> rev.onPersistedRestSave(saved, actorUserId, actorUsername));
						}
						documentCollaborationManagerProvider.ifAvailable(
								manager -> manager.notifyFileRevisionSaved(workspaceId, saved.getId(), saved.getRevision()));
						importedFiles.add(workspaceFileMapper.toResponse(saved));
						continue;
					}
					// Default: ConflictStrategy.RENAME -> disambiguate filename
					requestedFileName = generateUniqueImportedFilename(workspaceId, currentParentId, requestedFileName);
				}

				String language = fileMetadataUtil.detectLanguageFromFilename(requestedFileName);
				String path = fileMetadataUtil.buildPath(currentParentPath, requestedFileName);
				WorkspaceFile fileEntity = new WorkspaceFile(
						workspaceId,
						requestedFileName,
						path,
						currentParentId,
						WorkspaceFileType.FILE,
						language,
						content,
						0L,
						actorUserId,
						actorUserId,
						now,
						now);
				WorkspaceFile saved = saveWithConflictHandling(fileEntity, requestedFileName);
				if (rgaPersistenceServiceProvider != null) {
					rgaPersistenceServiceProvider.ifAvailable(rga -> rga.initializeFileBaseline(saved, actorUserId));
				}
				if (documentRevisionServiceProvider != null) {
					documentRevisionServiceProvider.ifAvailable(
							rev -> rev.recordInitialRevision(saved, actorUserId, actorUsername));
				}
				withActivity(act -> act.recordFileCreated(saved, actorUserId, actorUsername));
				importedFiles.add(workspaceFileMapper.toResponse(saved));
			} catch (Exception ex) {
				errors.add(new ImportItemError(rawRelPath,
						ex.getMessage() != null ? ex.getMessage() : "Failed to import entry"));
			}
		}

		if (!importedFiles.isEmpty() || !createdFolders.isEmpty()) {
			String rootImportedId = !importedFiles.isEmpty()
					? importedFiles.get(0).id()
					: createdFolders.get(0).id();
			eventPublisherProvider.ifAvailable(
					pub -> pub.publishTreeImported(workspaceId, rootImportedId, actorUserId, actorUsername));
		}

		return new ImportFilesResponse(importedFiles, createdFolders, skippedPaths, errors);
	}

	private WorkspaceFile copySubtree(
			String workspaceId,
			WorkspaceFile source,
			String targetParentId,
			String targetParentPath,
			String targetName,
			String actorUserId,
			String actorUsername,
			Instant now) {
		String path = fileMetadataUtil.buildPath(targetParentPath, targetName);
		if (source.getType() == WorkspaceFileType.FILE) {
			String resolvedContent = source.getContent() != null ? source.getContent() : "";
			DocumentCollaborationManager collabManager = documentCollaborationManagerProvider.getIfAvailable();
			if (collabManager != null) {
				resolvedContent = collabManager.getAuthoritativeVisibleText(workspaceId, source.getId())
						.orElse(resolvedContent);
			}
			WorkspaceFile copyEntity = new WorkspaceFile(
					workspaceId,
					targetName,
					path,
					targetParentId,
					WorkspaceFileType.FILE,
					source.getLanguage(),
					resolvedContent,
					0L,
					actorUserId,
					actorUserId,
					now,
					now);
			WorkspaceFile saved = saveWithConflictHandling(copyEntity, targetName);
			if (rgaPersistenceServiceProvider != null) {
				rgaPersistenceServiceProvider.ifAvailable(rga -> rga.initializeFileBaseline(saved, actorUserId));
			}
			if (documentRevisionServiceProvider != null) {
				documentRevisionServiceProvider.ifAvailable(
						rev -> rev.recordInitialRevision(saved, actorUserId, actorUsername));
			}
			return saved;
		}

		WorkspaceFile folderEntity = new WorkspaceFile(
				workspaceId,
				targetName,
				path,
				targetParentId,
				WorkspaceFileType.FOLDER,
				null,
				null,
				0L,
				actorUserId,
				actorUserId,
				now,
				now);
		WorkspaceFile savedFolder = saveWithConflictHandling(folderEntity, targetName);
		List<WorkspaceFile> children = workspaceFileRepository.findByWorkspaceIdAndParentId(workspaceId, source.getId());
		for (WorkspaceFile child : children) {
			copySubtree(
					workspaceId,
					child,
					savedFolder.getId(),
					savedFolder.getPath(),
					child.getName(),
					actorUserId,
					actorUsername,
					now);
		}
		return savedFolder;
	}

	private WorkspaceFile findSiblingByName(String workspaceId, String parentId, String name) {
		List<WorkspaceFile> siblings = workspaceFileRepository.findByWorkspaceIdAndParentId(workspaceId, parentId);
		for (WorkspaceFile sibling : siblings) {
			if (sibling.getName() != null && sibling.getName().equalsIgnoreCase(name)) {
				return sibling;
			}
		}
		return null;
	}

	private String generateUniqueCopyName(String workspaceId, String parentId, String originalName, boolean isFolder) {
		String base = originalName;
		String ext = "";
		if (!isFolder) {
			int dot = originalName.lastIndexOf('.');
			if (dot > 0 && dot < originalName.length() - 1) {
				base = originalName.substring(0, dot);
				ext = originalName.substring(dot);
			}
		}
		String firstCandidate = base + " (copy)" + ext;
		if (!workspaceFileRepository.existsByWorkspaceIdAndParentIdAndNameIgnoreCase(workspaceId, parentId, firstCandidate)) {
			return firstCandidate;
		}
		for (int idx = 2; idx < 1000; idx++) {
			String candidate = base + " (copy " + idx + ")" + ext;
			if (!workspaceFileRepository.existsByWorkspaceIdAndParentIdAndNameIgnoreCase(workspaceId, parentId, candidate)) {
				return candidate;
			}
		}
		return base + " (" + System.currentTimeMillis() + ")" + ext;
	}

	private String generateUniqueImportedFilename(String workspaceId, String parentId, String originalName) {
		String base = originalName;
		String ext = "";
		int dot = originalName.lastIndexOf('.');
		if (dot > 0 && dot < originalName.length() - 1) {
			base = originalName.substring(0, dot);
			ext = originalName.substring(dot);
		}
		for (int idx = 1; idx < 1000; idx++) {
			String candidate = base + " (" + idx + ")" + ext;
			if (!workspaceFileRepository.existsByWorkspaceIdAndParentIdAndNameIgnoreCase(workspaceId, parentId, candidate)) {
				return candidate;
			}
		}
		return base + "-" + System.currentTimeMillis() + ext;
	}

	private List<String> sanitizeRelativePathSegments(String rawPath) {
		if (rawPath == null || rawPath.isBlank()) {
			return List.of();
		}
		String normalized = rawPath.replace('\\', '/').trim();
		if (normalized.contains("\u0000")) {
			throw new IllegalArgumentException("Path contains invalid null character");
		}
		String[] rawParts = normalized.split("/");
		List<String> clean = new ArrayList<>();
		for (String part : rawParts) {
			String trimmed = part.trim();
			if (trimmed.isEmpty() || ".".equals(trimmed)) {
				continue;
			}
			if ("..".equals(trimmed) || trimmed.contains("..")) {
				throw new IllegalArgumentException("Relative path cannot contain traversal sequences");
			}
			clean.add(trimmed);
		}
		return clean;
	}

	public void deleteItem(
			String workspaceId,
			String itemId,
			String actorUserId,
			String actorUsername) {
		authorizationService.requireEditorAccess(workspaceId, actorUserId);
		WorkspaceFile item = findWorkspaceItemOrThrow(workspaceId, itemId);

		List<String> idsToDelete;
		if (item.getType() == WorkspaceFileType.FOLDER) {
			idsToDelete = collectFolderAndDescendantIds(workspaceId, item.getId());
		} else {
			idsToDelete = List.of(item.getId());
		}

		workspaceFileRepository.deleteByWorkspaceIdAndIdIn(workspaceId, idsToDelete);
		for (String deletedId : idsToDelete) {
			evictFileCache(workspaceId, deletedId);
		}
		crdtPersistenceService.deleteByWorkspaceIdAndFileIds(workspaceId, idsToDelete);
		if (rgaPersistenceServiceProvider != null) {
			rgaPersistenceServiceProvider.ifAvailable(
					rga -> rga.deleteByWorkspaceIdAndFileIds(workspaceId, idsToDelete));
		}
		if (documentRevisionServiceProvider != null) {
			documentRevisionServiceProvider.ifAvailable(
					rev -> rev.deleteByWorkspaceIdAndFileIds(workspaceId, idsToDelete));
		}
		documentCollaborationManagerProvider.ifAvailable(manager -> {
			for (String deletedId : idsToDelete) {
				manager.evictDocumentSession(workspaceId, deletedId);
			}
		});
		eventPublisherProvider.ifAvailable(
				pub -> pub.publishItemsDeleted(workspaceId, item, idsToDelete, actorUserId, actorUsername));
		withActivity(act -> act.recordItemDeleted(workspaceId, item, idsToDelete.size(), actorUserId, actorUsername));
	}

	private void withActivity(java.util.function.Consumer<WorkspaceActivityService> consumer) {
		if (activityServiceProvider != null) {
			activityServiceProvider.ifAvailable(consumer);
		}
	}

	public WorkspaceFile requireAuthorizedFile(String workspaceId, String fileId, String actorUserId) {
		authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		WorkspaceFile item = findWorkspaceItemOrThrow(workspaceId, fileId);
		if (item.getType() != WorkspaceFileType.FILE) {
			throw new IllegalArgumentException("Target item is a folder, not a file");
		}
		return item;
	}

	/**
	 * Hot-path file authorization for live CRDT/awareness messaging, avoiding redundant
	 * MongoDB queries per frame while remaining bounded and explicitly invalidated on file changes.
	 */
	public WorkspaceFile requireAuthorizedFileCached(String workspaceId, String fileId, String actorUserId) {
		authorizationService.requireWorkspaceMember(workspaceId, actorUserId);
		String cacheKey = workspaceId + ":" + fileId;
		long nowMs = System.currentTimeMillis();
		CachedAuthorizedFile cached = authorizedFileCache.get(cacheKey);
		if (cached != null && (nowMs - cached.cachedAtMs()) < FILE_AUTH_CACHE_TTL_MS) {
			return cached.file();
		}
		WorkspaceFile item = findWorkspaceItemOrThrow(workspaceId, fileId);
		if (item.getType() != WorkspaceFileType.FILE) {
			throw new IllegalArgumentException("Target item is a folder, not a file");
		}
		if (authorizedFileCache.size() >= MAX_CACHED_FILES) {
			authorizedFileCache.clear();
		}
		authorizedFileCache.put(cacheKey, new CachedAuthorizedFile(item, nowMs));
		return item;
	}

	public void evictFileCache(String workspaceId, String fileId) {
		if (workspaceId != null && fileId != null) {
			authorizedFileCache.remove(workspaceId + ":" + fileId);
		}
	}

	private record CachedAuthorizedFile(WorkspaceFile file, long cachedAtMs) {
	}

	private WorkspaceFile findWorkspaceItemOrThrow(String workspaceId, String itemId) {
		authorizationService.validateObjectId(itemId, "Invalid file ID format");
		return workspaceFileRepository.findByIdAndWorkspaceId(itemId, workspaceId)
				.orElseThrow(() -> new ResourceNotFoundException("Workspace item was not found"));
	}

	private String normalizeParentId(String rawParentId) {
		if (rawParentId == null || rawParentId.isBlank()) {
			return null;
		}
		String trimmed = rawParentId.trim();
		authorizationService.validateObjectId(trimmed, "Invalid parent folder ID format");
		return trimmed;
	}

	private WorkspaceFile resolveParentFolder(String workspaceId, String parentId) {
		if (parentId == null) {
			return null;
		}
		WorkspaceFile parent = workspaceFileRepository.findByIdAndWorkspaceId(parentId, workspaceId)
				.orElseThrow(() -> new ResourceNotFoundException("Parent folder was not found in this workspace"));
		if (parent.getType() != WorkspaceFileType.FOLDER) {
			throw new IllegalArgumentException("Parent item must be a folder");
		}
		return parent;
	}

	private void ensureUniqueSiblingName(
			String workspaceId,
			String parentId,
			String name,
			String excludedItemId) {
		boolean exists = excludedItemId == null
				? workspaceFileRepository.existsByWorkspaceIdAndParentIdAndNameIgnoreCase(workspaceId, parentId, name)
				: workspaceFileRepository.existsByWorkspaceIdAndParentIdAndNameIgnoreCaseAndIdNot(
						workspaceId, parentId, name, excludedItemId);
		if (exists) {
			throw new DuplicateResourceException("An item named '" + name + "' already exists in this directory");
		}
	}

	private WorkspaceFile saveWithConflictHandling(WorkspaceFile entity, String itemName) {
		try {
			return workspaceFileRepository.save(entity);
		} catch (DuplicateKeyException ex) {
			throw new DuplicateResourceException("An item named '" + itemName + "' already exists in this directory");
		}
	}

	private void updateDescendantPaths(
			String workspaceId,
			String oldFolderPath,
			String newFolderPath,
			Instant updatedAt) {
		String oldPrefix = oldFolderPath + "/";
		List<WorkspaceFile> allItems = workspaceFileRepository.findByWorkspaceIdOrderByTypeAscNameAsc(workspaceId);
		List<WorkspaceFile> updatedDescendants = new ArrayList<>();

		for (WorkspaceFile candidate : allItems) {
			if (candidate.getPath() != null && candidate.getPath().startsWith(oldPrefix)) {
				String suffix = candidate.getPath().substring(oldFolderPath.length());
				candidate.setPath(newFolderPath + suffix);
				candidate.setUpdatedAt(updatedAt);
				updatedDescendants.add(candidate);
			}
		}

		if (!updatedDescendants.isEmpty()) {
			workspaceFileRepository.saveAll(updatedDescendants);
		}
	}

	private List<String> collectFolderAndDescendantIds(String workspaceId, String rootFolderId) {
		List<WorkspaceFile> allItems = workspaceFileRepository.findByWorkspaceIdOrderByTypeAscNameAsc(workspaceId);
		Map<String, List<String>> childIdsByParent = new HashMap<>();
		for (WorkspaceFile candidate : allItems) {
			if (candidate.getParentId() != null) {
				childIdsByParent.computeIfAbsent(candidate.getParentId(), ignored -> new ArrayList<>())
						.add(candidate.getId());
			}
		}

		List<String> collected = new ArrayList<>();
		Set<String> visited = new HashSet<>();
		Deque<String> queue = new ArrayDeque<>();
		queue.add(rootFolderId);

		while (!queue.isEmpty()) {
			String current = queue.poll();
			if (visited.add(current)) {
				collected.add(current);
				for (String childId : childIdsByParent.getOrDefault(current, List.of())) {
					queue.add(childId);
				}
			}
		}

		return collected;
	}
}
