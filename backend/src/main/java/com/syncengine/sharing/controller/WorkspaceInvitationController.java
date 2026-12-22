package com.syncengine.sharing.controller;

import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.security.SecurityUtils;
import com.syncengine.sharing.dto.CreateInvitationRequest;
import com.syncengine.sharing.dto.WorkspaceInvitationResponse;
import com.syncengine.sharing.service.WorkspaceInvitationService;
import com.syncengine.util.DateTimeUtil;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(ApiConstants.API_V1_BASE)
public class WorkspaceInvitationController {

	private final WorkspaceInvitationService invitationService;
	private final DateTimeUtil dateTimeUtil;

	public WorkspaceInvitationController(
			WorkspaceInvitationService invitationService,
			DateTimeUtil dateTimeUtil) {
		this.invitationService = invitationService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@PostMapping("/workspaces/{workspaceId}/invitations")
	public ResponseEntity<ApiResponse<WorkspaceInvitationResponse>> createInvitation(
			@PathVariable String workspaceId,
			@Valid @RequestBody CreateInvitationRequest request) {
		WorkspaceInvitationResponse created = invitationService.createInvitation(
				workspaceId, SecurityUtils.getCurrentUserId(), request);
		return ResponseEntity.status(HttpStatus.CREATED)
				.body(ApiResponse.success(
						"Workspace invitation sent successfully", created, dateTimeUtil.nowUtc()));
	}

	@GetMapping("/workspaces/{workspaceId}/invitations")
	public ResponseEntity<ApiResponse<List<WorkspaceInvitationResponse>>> listWorkspaceInvitations(
			@PathVariable String workspaceId) {
		List<WorkspaceInvitationResponse> invitations = invitationService.listWorkspaceInvitations(
				workspaceId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Workspace invitations retrieved successfully", invitations, dateTimeUtil.nowUtc()));
	}

	@DeleteMapping("/workspaces/{workspaceId}/invitations/{invitationId}")
	public ResponseEntity<ApiResponse<WorkspaceInvitationResponse>> revokeInvitation(
			@PathVariable String workspaceId,
			@PathVariable String invitationId) {
		WorkspaceInvitationResponse revoked = invitationService.revokeInvitation(
				workspaceId, invitationId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Workspace invitation revoked successfully", revoked, dateTimeUtil.nowUtc()));
	}

	@GetMapping("/invitations")
	public ResponseEntity<ApiResponse<List<WorkspaceInvitationResponse>>> listMyInvitations() {
		List<WorkspaceInvitationResponse> invitations = invitationService.listMyPendingInvitations(
				SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Pending workspace invitations retrieved successfully", invitations, dateTimeUtil.nowUtc()));
	}

	@PostMapping("/invitations/{invitationId}/accept")
	public ResponseEntity<ApiResponse<WorkspaceInvitationResponse>> acceptInvitation(
			@PathVariable String invitationId) {
		WorkspaceInvitationResponse accepted = invitationService.acceptInvitation(
				invitationId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Workspace invitation accepted", accepted, dateTimeUtil.nowUtc()));
	}

	@PostMapping("/invitations/{invitationId}/reject")
	public ResponseEntity<ApiResponse<WorkspaceInvitationResponse>> rejectInvitation(
			@PathVariable String invitationId) {
		WorkspaceInvitationResponse rejected = invitationService.rejectInvitation(
				invitationId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Workspace invitation declined", rejected, dateTimeUtil.nowUtc()));
	}
}
