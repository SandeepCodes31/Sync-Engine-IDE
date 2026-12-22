package com.syncengine.controller;

import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.request.AddWorkspaceMemberRequest;
import com.syncengine.dto.request.CreateWorkspaceRequest;
import com.syncengine.dto.request.UpdateMemberRoleRequest;
import com.syncengine.dto.request.UpdateWorkspaceRequest;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.dto.response.SharedWorkspacesOverviewResponse;
import com.syncengine.dto.response.WorkspaceMemberResponse;
import com.syncengine.dto.response.WorkspaceResponse;
import com.syncengine.dto.response.WorkspaceSummaryResponse;
import com.syncengine.security.SecurityRateLimitService;
import com.syncengine.security.SecurityUtils;
import com.syncengine.service.WorkspaceService;
import com.syncengine.util.DateTimeUtil;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(ApiConstants.WORKSPACES_BASE_PATH)
public class WorkspaceController {

	private final WorkspaceService workspaceService;
	private final SecurityRateLimitService securityRateLimitService;
	private final DateTimeUtil dateTimeUtil;

	public WorkspaceController(
			WorkspaceService workspaceService,
			SecurityRateLimitService securityRateLimitService,
			DateTimeUtil dateTimeUtil) {
		this.workspaceService = workspaceService;
		this.securityRateLimitService = securityRateLimitService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@PostMapping
	public ResponseEntity<ApiResponse<WorkspaceResponse>> createWorkspace(
			@Valid @RequestBody CreateWorkspaceRequest request) {
		String userId = SecurityUtils.getCurrentUserId();
		securityRateLimitService.checkWorkspaceCreateAllowed(userId);
		WorkspaceResponse workspace = workspaceService.createWorkspace(userId, request);
		return ResponseEntity.status(HttpStatus.CREATED)
				.body(ApiResponse.success(
						ApiConstants.WORKSPACE_CREATED_MESSAGE,
						workspace,
						dateTimeUtil.nowUtc()));
	}

	@GetMapping
	public ResponseEntity<ApiResponse<List<WorkspaceSummaryResponse>>> listUserWorkspaces() {
		List<WorkspaceSummaryResponse> workspaces = workspaceService.listUserWorkspaces(
				SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.WORKSPACES_RETRIEVED_MESSAGE,
				workspaces,
				dateTimeUtil.nowUtc()));
	}

	@GetMapping("/shared")
	public ResponseEntity<ApiResponse<SharedWorkspacesOverviewResponse>> listSharedWorkspaces(
			@RequestParam(required = false) String search,
			@RequestParam(required = false) String role,
			@RequestParam(defaultValue = "recently_shared") String sort) {
		SharedWorkspacesOverviewResponse shared = workspaceService.listSharedWorkspaces(
				SecurityUtils.getCurrentUserId(), search, role, sort);
		return ResponseEntity.ok(ApiResponse.success(
				"Shared workspaces retrieved successfully",
				shared,
				dateTimeUtil.nowUtc()));
	}

	@GetMapping("/{workspaceId}")
	public ResponseEntity<ApiResponse<WorkspaceResponse>> getWorkspaceDetails(
			@PathVariable String workspaceId) {
		WorkspaceResponse workspace = workspaceService.getWorkspaceDetails(
				workspaceId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.WORKSPACE_RETRIEVED_MESSAGE,
				workspace,
				dateTimeUtil.nowUtc()));
	}

	@PutMapping("/{workspaceId}")
	public ResponseEntity<ApiResponse<WorkspaceResponse>> updateWorkspace(
			@PathVariable String workspaceId,
			@Valid @RequestBody UpdateWorkspaceRequest request) {
		WorkspaceResponse workspace = workspaceService.updateWorkspace(
				workspaceId, SecurityUtils.getCurrentUserId(), request);
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.WORKSPACE_UPDATED_MESSAGE,
				workspace,
				dateTimeUtil.nowUtc()));
	}

	@DeleteMapping("/{workspaceId}")
	public ResponseEntity<ApiResponse<Void>> deleteWorkspace(@PathVariable String workspaceId) {
		workspaceService.deleteWorkspace(workspaceId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.WORKSPACE_DELETED_MESSAGE,
				null,
				dateTimeUtil.nowUtc()));
	}

	@PostMapping("/{workspaceId}/members")
	public ResponseEntity<ApiResponse<WorkspaceMemberResponse>> addMember(
			@PathVariable String workspaceId,
			@Valid @RequestBody AddWorkspaceMemberRequest request) {
		WorkspaceMemberResponse member = workspaceService.addMember(
				workspaceId, SecurityUtils.getCurrentUserId(), request);
		return ResponseEntity.status(HttpStatus.CREATED)
				.body(ApiResponse.success(
						ApiConstants.MEMBER_ADDED_MESSAGE,
						member,
						dateTimeUtil.nowUtc()));
	}

	@GetMapping("/{workspaceId}/members")
	public ResponseEntity<ApiResponse<List<WorkspaceMemberResponse>>> listMembers(
			@PathVariable String workspaceId) {
		List<WorkspaceMemberResponse> members = workspaceService.listMembers(
				workspaceId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.MEMBERS_RETRIEVED_MESSAGE,
				members,
				dateTimeUtil.nowUtc()));
	}

	@PutMapping("/{workspaceId}/members/{userId}/role")
	public ResponseEntity<ApiResponse<WorkspaceMemberResponse>> updateMemberRole(
			@PathVariable String workspaceId,
			@PathVariable String userId,
			@Valid @RequestBody UpdateMemberRoleRequest request) {
		WorkspaceMemberResponse updatedMember = workspaceService.updateMemberRole(
				workspaceId, SecurityUtils.getCurrentUserId(), userId, request);
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.MEMBER_ROLE_UPDATED_MESSAGE,
				updatedMember,
				dateTimeUtil.nowUtc()));
	}

	@DeleteMapping("/{workspaceId}/members/me")
	public ResponseEntity<ApiResponse<Void>> leaveWorkspace(@PathVariable String workspaceId) {
		workspaceService.leaveWorkspace(workspaceId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.WORKSPACE_LEFT_MESSAGE,
				null,
				dateTimeUtil.nowUtc()));
	}

	@DeleteMapping("/{workspaceId}/members/{userId}")
	public ResponseEntity<ApiResponse<Void>> removeMember(
			@PathVariable String workspaceId,
			@PathVariable String userId) {
		workspaceService.removeMember(workspaceId, SecurityUtils.getCurrentUserId(), userId);
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.MEMBER_REMOVED_MESSAGE,
				null,
				dateTimeUtil.nowUtc()));
	}
}
