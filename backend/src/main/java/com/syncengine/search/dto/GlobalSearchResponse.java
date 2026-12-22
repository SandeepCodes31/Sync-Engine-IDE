package com.syncengine.search.dto;

import java.time.Instant;
import java.util.List;

/**
 * Permission-aware global search response grouped by Sync Engine resource category.
 */
public record GlobalSearchResponse(
		String query,
		List<WorkspaceSearchResult> workspaces,
		List<FileSearchResult> files,
		List<FolderSearchResult> folders,
		List<CollaboratorSearchResult> collaborators,
		int totalResults) {

	public record WorkspaceSearchResult(
			String id,
			String name,
			String description,
			String role,
			int memberCount,
			Instant updatedAt) {
	}

	public record FileSearchResult(
			String id,
			String workspaceId,
			String workspaceName,
			String name,
			String path,
			String language,
			Instant updatedAt) {
	}

	public record FolderSearchResult(
			String id,
			String workspaceId,
			String workspaceName,
			String name,
			String path,
			Instant updatedAt) {
	}

	public record CollaboratorSearchResult(
			String userId,
			String username,
			String workspaceId,
			String workspaceName,
			String role) {
	}
}
