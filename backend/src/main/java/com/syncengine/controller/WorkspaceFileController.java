package com.syncengine.controller;

import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.request.CreateFileRequest;
import com.syncengine.dto.request.CreateFolderRequest;
import com.syncengine.dto.request.ImportFilesRequest;
import com.syncengine.dto.request.MaterializeFileContentRequest;
import com.syncengine.dto.request.MoveItemRequest;
import com.syncengine.dto.request.RenameFileRequest;
import com.syncengine.dto.request.SaveFileContentRequest;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.dto.response.ImportFilesResponse;
import com.syncengine.dto.response.WorkspaceFileResponse;
import com.syncengine.dto.response.WorkspaceFileTreeNodeResponse;
import com.syncengine.security.SecurityUtils;
import com.syncengine.security.UserPrincipal;
import com.syncengine.service.WorkspaceFileService;
import com.syncengine.util.DateTimeUtil;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(ApiConstants.WORKSPACES_BASE_PATH + "/{workspaceId}")
public class WorkspaceFileController {

	private final WorkspaceFileService workspaceFileService;
	private final DateTimeUtil dateTimeUtil;

	public WorkspaceFileController(WorkspaceFileService workspaceFileService, DateTimeUtil dateTimeUtil) {
		this.workspaceFileService = workspaceFileService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@GetMapping("/files")
	public ResponseEntity<ApiResponse<List<WorkspaceFileTreeNodeResponse>>> getFileTree(
			@PathVariable String workspaceId) {
		List<WorkspaceFileTreeNodeResponse> tree = workspaceFileService.getWorkspaceFileTree(
				workspaceId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.WORKSPACE_FILES_RETRIEVED_MESSAGE,
				tree,
				dateTimeUtil.nowUtc()));
	}

	@PostMapping("/files")
	public ResponseEntity<ApiResponse<WorkspaceFileResponse>> createFile(
			@PathVariable String workspaceId,
			@Valid @RequestBody CreateFileRequest request) {
		UserPrincipal principal = SecurityUtils.getCurrentPrincipal();
		WorkspaceFileResponse created = workspaceFileService.createFile(
				workspaceId,
				principal.getId(),
				principal.getDisplayUsername(),
				request);
		return ResponseEntity.status(HttpStatus.CREATED)
				.body(ApiResponse.success(
						ApiConstants.FILE_CREATED_MESSAGE,
						created,
						dateTimeUtil.nowUtc()));
	}

	@PostMapping("/folders")
	public ResponseEntity<ApiResponse<WorkspaceFileResponse>> createFolder(
			@PathVariable String workspaceId,
			@Valid @RequestBody CreateFolderRequest request) {
		UserPrincipal principal = SecurityUtils.getCurrentPrincipal();
		WorkspaceFileResponse created = workspaceFileService.createFolder(
				workspaceId,
				principal.getId(),
				principal.getDisplayUsername(),
				request);
		return ResponseEntity.status(HttpStatus.CREATED)
				.body(ApiResponse.success(
						ApiConstants.FOLDER_CREATED_MESSAGE,
						created,
						dateTimeUtil.nowUtc()));
	}

	@GetMapping("/files/{fileId}")
	public ResponseEntity<ApiResponse<WorkspaceFileResponse>> getFile(
			@PathVariable String workspaceId,
			@PathVariable String fileId) {
		WorkspaceFileResponse file = workspaceFileService.getFile(
				workspaceId, fileId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.FILE_RETRIEVED_MESSAGE,
				file,
				dateTimeUtil.nowUtc()));
	}

	@PutMapping("/files/{fileId}/content")
	public ResponseEntity<ApiResponse<WorkspaceFileResponse>> saveFileContent(
			@PathVariable String workspaceId,
			@PathVariable String fileId,
			@Valid @RequestBody SaveFileContentRequest request) {
		UserPrincipal principal = SecurityUtils.getCurrentPrincipal();
		WorkspaceFileResponse saved = workspaceFileService.saveFileContent(
				workspaceId,
				fileId,
				principal.getId(),
				principal.getDisplayUsername(),
				request);
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.FILE_SAVED_MESSAGE,
				saved,
				dateTimeUtil.nowUtc()));
	}

	@PutMapping("/files/{fileId}/materialize")
	public ResponseEntity<ApiResponse<WorkspaceFileResponse>> materializeFileContent(
			@PathVariable String workspaceId,
			@PathVariable String fileId,
			@Valid @RequestBody MaterializeFileContentRequest request) {
		UserPrincipal principal = SecurityUtils.getCurrentPrincipal();
		WorkspaceFileResponse saved = workspaceFileService.materializeFileContent(
				workspaceId,
				fileId,
				principal.getId(),
				principal.getDisplayUsername(),
				request);
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.FILE_SAVED_MESSAGE,
				saved,
				dateTimeUtil.nowUtc()));
	}

	@PatchMapping("/files/{fileId}")
	public ResponseEntity<ApiResponse<WorkspaceFileResponse>> renameItem(
			@PathVariable String workspaceId,
			@PathVariable String fileId,
			@Valid @RequestBody RenameFileRequest request) {
		UserPrincipal principal = SecurityUtils.getCurrentPrincipal();
		WorkspaceFileResponse renamed = workspaceFileService.renameItem(
				workspaceId,
				fileId,
				principal.getId(),
				principal.getDisplayUsername(),
				request);
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.FILE_RENAMED_MESSAGE,
				renamed,
				dateTimeUtil.nowUtc()));
	}

	@PatchMapping("/files/{fileId}/move")
	public ResponseEntity<ApiResponse<WorkspaceFileResponse>> moveItem(
			@PathVariable String workspaceId,
			@PathVariable String fileId,
			@RequestBody(required = false) MoveItemRequest request) {
		UserPrincipal principal = SecurityUtils.getCurrentPrincipal();
		WorkspaceFileResponse moved = workspaceFileService.moveItem(
				workspaceId,
				fileId,
				principal.getId(),
				principal.getDisplayUsername(),
				request);
		return ResponseEntity.ok(ApiResponse.success(
				"Item moved successfully",
				moved,
				dateTimeUtil.nowUtc()));
	}

	@PostMapping("/files/{fileId}/duplicate")
	public ResponseEntity<ApiResponse<WorkspaceFileResponse>> duplicateItem(
			@PathVariable String workspaceId,
			@PathVariable String fileId) {
		UserPrincipal principal = SecurityUtils.getCurrentPrincipal();
		WorkspaceFileResponse duplicated = workspaceFileService.duplicateItem(
				workspaceId,
				fileId,
				principal.getId(),
				principal.getDisplayUsername());
		return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(
				"Item duplicated successfully",
				duplicated,
				dateTimeUtil.nowUtc()));
	}

	@PostMapping("/files/import")
	public ResponseEntity<ApiResponse<ImportFilesResponse>> importFiles(
			@PathVariable String workspaceId,
			@Valid @RequestBody ImportFilesRequest request) {
		UserPrincipal principal = SecurityUtils.getCurrentPrincipal();
		ImportFilesResponse result = workspaceFileService.importFiles(
				workspaceId,
				principal.getId(),
				principal.getDisplayUsername(),
				request);
		return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(
				"Files imported successfully",
				result,
				dateTimeUtil.nowUtc()));
	}

	@DeleteMapping("/files/{fileId}")
	public ResponseEntity<ApiResponse<Void>> deleteItem(
			@PathVariable String workspaceId,
			@PathVariable String fileId) {
		UserPrincipal principal = SecurityUtils.getCurrentPrincipal();
		workspaceFileService.deleteItem(
				workspaceId,
				fileId,
				principal.getId(),
				principal.getDisplayUsername());
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.FILE_DELETED_MESSAGE,
				null,
				dateTimeUtil.nowUtc()));
	}
}
