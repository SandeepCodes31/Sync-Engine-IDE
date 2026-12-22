package com.syncengine.dto.response;

import java.util.List;

public record ImportFilesResponse(
		List<WorkspaceFileResponse> importedFiles,
		List<WorkspaceFileResponse> createdFolders,
		List<String> skippedPaths,
		List<ImportItemError> errors) {

	public record ImportItemError(String relativePath, String reason) {
	}
}
