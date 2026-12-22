package com.syncengine.service;

import com.syncengine.model.WorkspaceFile;
import java.util.Collection;

public interface WorkspaceFileEventPublisher {

	void publishFileCreated(WorkspaceFile file, String actorId, String actorUsername);

	void publishFolderCreated(WorkspaceFile folder, String actorId, String actorUsername);

	void publishFileSaved(WorkspaceFile file, String actorId, String actorUsername);

	void publishItemRenamed(WorkspaceFile item, String actorId, String actorUsername);

	default void publishItemMoved(WorkspaceFile item, String actorId, String actorUsername) {}

	default void publishTreeImported(
			String workspaceId,
			String rootImportedItemId,
			String actorId,
			String actorUsername) {}

	void publishItemsDeleted(
			String workspaceId,
			WorkspaceFile rootDeletedItem,
			Collection<String> deletedIds,
			String actorId,
			String actorUsername);
}
