package com.syncengine.activity.model;

/**
 * Granular real application events recorded in the Sync Engine activity timeline.
 */
public enum WorkspaceActivityType {
	WORKSPACE_CREATED(WorkspaceActivityCategory.WORKSPACE),
	WORKSPACE_UPDATED(WorkspaceActivityCategory.WORKSPACE),
	WORKSPACE_RENAMED(WorkspaceActivityCategory.WORKSPACE),
	WORKSPACE_DELETED(WorkspaceActivityCategory.WORKSPACE),

	FILE_CREATED(WorkspaceActivityCategory.FILE),
	FILE_UPDATED(WorkspaceActivityCategory.FILE),
	FILE_RENAMED(WorkspaceActivityCategory.FILE),
	FILE_DELETED(WorkspaceActivityCategory.FILE),
	FILE_MOVED(WorkspaceActivityCategory.FILE),

	FOLDER_CREATED(WorkspaceActivityCategory.FILE),
	FOLDER_RENAMED(WorkspaceActivityCategory.FILE),
	FOLDER_DELETED(WorkspaceActivityCategory.FILE),
	FOLDER_MOVED(WorkspaceActivityCategory.FILE),

	DOCUMENT_EDITED(WorkspaceActivityCategory.DOCUMENT),
	DOCUMENT_SAVED(WorkspaceActivityCategory.DOCUMENT),

	REVISION_CREATED(WorkspaceActivityCategory.REVISION),
	REVISION_RESTORED(WorkspaceActivityCategory.REVISION),

	MEMBER_ADDED(WorkspaceActivityCategory.SHARING),
	MEMBER_REMOVED(WorkspaceActivityCategory.SHARING),
	MEMBER_ROLE_CHANGED(WorkspaceActivityCategory.SHARING),
	MEMBER_LEFT(WorkspaceActivityCategory.SHARING),

	INVITATION_SENT(WorkspaceActivityCategory.SHARING),
	INVITATION_ACCEPTED(WorkspaceActivityCategory.SHARING),
	INVITATION_REJECTED(WorkspaceActivityCategory.SHARING),
	INVITATION_REVOKED(WorkspaceActivityCategory.SHARING),

	COLLABORATOR_JOINED(WorkspaceActivityCategory.COLLABORATION),
	COLLABORATOR_LEFT(WorkspaceActivityCategory.COLLABORATION);

	private final WorkspaceActivityCategory category;

	WorkspaceActivityType(WorkspaceActivityCategory category) {
		this.category = category;
	}

	public WorkspaceActivityCategory getCategory() {
		return category;
	}
}
