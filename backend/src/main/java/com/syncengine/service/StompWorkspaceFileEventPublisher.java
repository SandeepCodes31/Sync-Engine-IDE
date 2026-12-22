package com.syncengine.service;

import com.syncengine.dto.response.WorkspaceFileEventResponse;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.util.DateTimeUtil;
import java.util.Collection;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

@Component
public class StompWorkspaceFileEventPublisher implements WorkspaceFileEventPublisher {

	private final ObjectProvider<SimpMessagingTemplate> messagingTemplateProvider;
	private final CodeSyncService codeSyncService;
	private final DateTimeUtil dateTimeUtil;

	public StompWorkspaceFileEventPublisher(
			ObjectProvider<SimpMessagingTemplate> messagingTemplateProvider,
			@Lazy CodeSyncService codeSyncService,
			DateTimeUtil dateTimeUtil) {
		this.messagingTemplateProvider = messagingTemplateProvider;
		this.codeSyncService = codeSyncService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@Override
	public void publishFileCreated(WorkspaceFile file, String actorId, String actorUsername) {
		sendEvent(new WorkspaceFileEventResponse(
				"FILE_CREATED",
				file.getWorkspaceId(),
				file.getId(),
				file.getParentId(),
				file.getName(),
				file.getPath(),
				file.getType(),
				file.getLanguage(),
				file.getRevision(),
				List.of(file.getId()),
				actorId,
				actorUsername,
				dateTimeUtil.nowUtc()));
	}

	@Override
	public void publishFolderCreated(WorkspaceFile folder, String actorId, String actorUsername) {
		sendEvent(new WorkspaceFileEventResponse(
				"FOLDER_CREATED",
				folder.getWorkspaceId(),
				folder.getId(),
				folder.getParentId(),
				folder.getName(),
				folder.getPath(),
				folder.getType(),
				null,
				folder.getRevision(),
				List.of(folder.getId()),
				actorId,
				actorUsername,
				dateTimeUtil.nowUtc()));
	}

	@Override
	public void publishFileSaved(WorkspaceFile file, String actorId, String actorUsername) {
		codeSyncService.syncFromPersistedSave(
				file.getWorkspaceId(), file.getId(), file.getRevision(), file.getContent());
		sendEvent(new WorkspaceFileEventResponse(
				"FILE_SAVED",
				file.getWorkspaceId(),
				file.getId(),
				file.getParentId(),
				file.getName(),
				file.getPath(),
				file.getType(),
				file.getLanguage(),
				file.getRevision(),
				List.of(file.getId()),
				actorId,
				actorUsername,
				dateTimeUtil.nowUtc()));
	}

	@Override
	public void publishItemRenamed(WorkspaceFile item, String actorId, String actorUsername) {
		sendEvent(new WorkspaceFileEventResponse(
				"ITEM_RENAMED",
				item.getWorkspaceId(),
				item.getId(),
				item.getParentId(),
				item.getName(),
				item.getPath(),
				item.getType(),
				item.getLanguage(),
				item.getRevision(),
				List.of(item.getId()),
				actorId,
				actorUsername,
				dateTimeUtil.nowUtc()));
	}

	@Override
	public void publishItemMoved(WorkspaceFile item, String actorId, String actorUsername) {
		sendEvent(new WorkspaceFileEventResponse(
				"ITEM_MOVED",
				item.getWorkspaceId(),
				item.getId(),
				item.getParentId(),
				item.getName(),
				item.getPath(),
				item.getType(),
				item.getLanguage(),
				item.getRevision(),
				List.of(item.getId()),
				actorId,
				actorUsername,
				dateTimeUtil.nowUtc()));
	}

	@Override
	public void publishTreeImported(
			String workspaceId,
			String rootImportedItemId,
			String actorId,
			String actorUsername) {
		sendEvent(new WorkspaceFileEventResponse(
				"TREE_IMPORTED",
				workspaceId,
				rootImportedItemId,
				null,
				null,
				null,
				null,
				null,
				0L,
				List.of(),
				actorId,
				actorUsername,
				dateTimeUtil.nowUtc()));
	}

	@Override
	public void publishItemsDeleted(
			String workspaceId,
			WorkspaceFile rootDeletedItem,
			Collection<String> deletedIds,
			String actorId,
			String actorUsername) {
		codeSyncService.evictFiles(workspaceId, deletedIds);
		sendEvent(new WorkspaceFileEventResponse(
				"ITEM_DELETED",
				workspaceId,
				rootDeletedItem.getId(),
				rootDeletedItem.getParentId(),
				rootDeletedItem.getName(),
				rootDeletedItem.getPath(),
				rootDeletedItem.getType(),
				rootDeletedItem.getLanguage(),
				rootDeletedItem.getRevision(),
				deletedIds,
				actorId,
				actorUsername,
				dateTimeUtil.nowUtc()));
	}

	private void sendEvent(WorkspaceFileEventResponse event) {
		messagingTemplateProvider.ifAvailable(template -> template.convertAndSend(
				"/topic/workspaces/" + event.workspaceId() + "/events",
				event));
	}
}
