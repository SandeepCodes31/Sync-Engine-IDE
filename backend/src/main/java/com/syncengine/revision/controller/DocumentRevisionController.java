package com.syncengine.revision.controller;

import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.revision.dto.CreateRevisionCheckpointRequest;
import com.syncengine.revision.dto.RestoreRevisionRequest;
import com.syncengine.revision.dto.RestoreRevisionResponse;
import com.syncengine.revision.dto.RevisionDetailResponse;
import com.syncengine.revision.dto.RevisionDiffResponse;
import com.syncengine.revision.dto.RevisionPageResponse;
import com.syncengine.revision.dto.RevisionSummaryResponse;
import com.syncengine.revision.service.DocumentRevisionService;
import com.syncengine.security.SecurityUtils;
import com.syncengine.security.UserPrincipal;
import com.syncengine.util.DateTimeUtil;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST API exposing durable document revision history, line-level revision comparison,
 * manual checkpoints, and CRDT-safe document restoration.
 */
@RestController
@RequestMapping(ApiConstants.WORKSPACES_BASE_PATH + "/{workspaceId}/files/{fileId}/revisions")
public class DocumentRevisionController {

	private final DocumentRevisionService revisionService;
	private final DateTimeUtil dateTimeUtil;

	public DocumentRevisionController(
			DocumentRevisionService revisionService,
			DateTimeUtil dateTimeUtil) {
		this.revisionService = revisionService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@GetMapping
	public ResponseEntity<ApiResponse<RevisionPageResponse>> getRevisionHistory(
			@PathVariable String workspaceId,
			@PathVariable String fileId,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "20") int size) {
		RevisionPageResponse result = revisionService.getRevisionHistory(
				workspaceId, fileId, SecurityUtils.getCurrentUserId(), page, size);
		return ResponseEntity.ok(ApiResponse.success(
				"Revision history retrieved successfully",
				result,
				dateTimeUtil.nowUtc()));
	}

	@GetMapping("/compare")
	public ResponseEntity<ApiResponse<RevisionDiffResponse>> compareRevisions(
			@PathVariable String workspaceId,
			@PathVariable String fileId,
			@RequestParam String baseRevisionId,
			@RequestParam String targetRevisionId) {
		RevisionDiffResponse diff = revisionService.compareRevisions(
				workspaceId,
				fileId,
				baseRevisionId,
				targetRevisionId,
				SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Revision comparison computed successfully",
				diff,
				dateTimeUtil.nowUtc()));
	}

	@GetMapping("/{revisionId}")
	public ResponseEntity<ApiResponse<RevisionDetailResponse>> getRevisionDetail(
			@PathVariable String workspaceId,
			@PathVariable String fileId,
			@PathVariable String revisionId) {
		RevisionDetailResponse detail = revisionService.getRevisionDetail(
				workspaceId, fileId, revisionId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Revision retrieved successfully",
				detail,
				dateTimeUtil.nowUtc()));
	}

	@PostMapping
	public ResponseEntity<ApiResponse<RevisionSummaryResponse>> createManualCheckpoint(
			@PathVariable String workspaceId,
			@PathVariable String fileId,
			@Valid @RequestBody(required = false) CreateRevisionCheckpointRequest request) {
		UserPrincipal principal = SecurityUtils.getCurrentPrincipal();
		RevisionSummaryResponse created = revisionService.createManualCheckpoint(
				workspaceId,
				fileId,
				principal.getId(),
				principal.getDisplayUsername(),
				request);
		return ResponseEntity.status(HttpStatus.CREATED)
				.body(ApiResponse.success(
						"Revision checkpoint created successfully",
						created,
						dateTimeUtil.nowUtc()));
	}

	@PostMapping("/{revisionId}/restore")
	public ResponseEntity<ApiResponse<RestoreRevisionResponse>> restoreRevision(
			@PathVariable String workspaceId,
			@PathVariable String fileId,
			@PathVariable String revisionId,
			@Valid @RequestBody(required = false) RestoreRevisionRequest request) {
		UserPrincipal principal = SecurityUtils.getCurrentPrincipal();
		RestoreRevisionResponse restored = revisionService.restoreRevision(
				workspaceId,
				fileId,
				revisionId,
				principal.getId(),
				principal.getDisplayUsername(),
				request);
		return ResponseEntity.ok(ApiResponse.success(
				"Document restored successfully",
				restored,
				dateTimeUtil.nowUtc()));
	}
}
