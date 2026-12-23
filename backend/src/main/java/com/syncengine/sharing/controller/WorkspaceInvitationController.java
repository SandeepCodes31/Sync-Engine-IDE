package com.syncengine.sharing.controller;

import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.email.BrevoDiagnosticResult;
import com.syncengine.security.SecurityUtils;
import com.syncengine.sharing.dto.AcceptInvitationTokenRequest;
import com.syncengine.sharing.dto.AcceptInvitationTokenResponse;
import com.syncengine.sharing.dto.CreateInvitationLinkRequest;
import com.syncengine.sharing.dto.CreateInvitationRequest;
import com.syncengine.sharing.dto.ResolvedInvitationResponse;
import com.syncengine.sharing.dto.WorkspaceInvitationLinkResponse;
import com.syncengine.sharing.dto.WorkspaceInvitationResponse;
import com.syncengine.sharing.service.WorkspaceInvitationService;
import com.syncengine.util.DateTimeUtil;
import jakarta.servlet.http.HttpServletRequest;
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
import org.springframework.web.bind.annotation.RequestParam;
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
						created.emailSent()
								? "Workspace invitation emailed successfully"
								: "Workspace invitation created",
						created,
						dateTimeUtil.nowUtc()));
	}

	@PostMapping("/workspaces/{workspaceId}/invitations/{invitationId}/resend")
	public ResponseEntity<ApiResponse<WorkspaceInvitationResponse>> resendInvitation(
			@PathVariable String workspaceId,
			@PathVariable String invitationId) {
		WorkspaceInvitationResponse resent = invitationService.resendInvitation(
				workspaceId, invitationId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				resent.emailSent()
						? "Workspace invitation email resent successfully"
						: "Resend attempted; email delivery reported an error",
				resent,
				dateTimeUtil.nowUtc()));
	}

	@GetMapping("/workspaces/{workspaceId}/invitations")
	public ResponseEntity<ApiResponse<List<WorkspaceInvitationResponse>>> listWorkspaceInvitations(
			@PathVariable String workspaceId) {
		List<WorkspaceInvitationResponse> invitations = invitationService.listWorkspaceInvitations(
				workspaceId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Workspace invitations retrieved successfully", invitations, dateTimeUtil.nowUtc()));
	}

	@GetMapping("/workspaces/{workspaceId}/invitations/diagnostics/email")
	public ResponseEntity<ApiResponse<BrevoDiagnosticResult>> checkEmailServiceDiagnostics(
			@PathVariable String workspaceId) {
		BrevoDiagnosticResult diagnostic = invitationService.verifyEmailServiceDiagnostics(
				workspaceId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				diagnostic.authenticated()
						? "Brevo email connectivity verified"
						: "Brevo email diagnostic completed",
				diagnostic,
				dateTimeUtil.nowUtc()));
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

	@PostMapping("/workspaces/{workspaceId}/invitation-links")
	public ResponseEntity<ApiResponse<WorkspaceInvitationLinkResponse>> createInvitationLink(
			@PathVariable String workspaceId,
			@Valid @RequestBody(required = false) CreateInvitationLinkRequest request) {
		WorkspaceInvitationLinkResponse created = invitationService.createInvitationLink(
				workspaceId,
				SecurityUtils.getCurrentUserId(),
				request != null ? request : new CreateInvitationLinkRequest("MEMBER", 168));
		return ResponseEntity.status(HttpStatus.CREATED)
				.body(ApiResponse.success(
						"Shareable invitation link generated", created, dateTimeUtil.nowUtc()));
	}

	@GetMapping("/workspaces/{workspaceId}/invitation-links")
	public ResponseEntity<ApiResponse<List<WorkspaceInvitationResponse>>> listInvitationLinks(
			@PathVariable String workspaceId) {
		List<WorkspaceInvitationResponse> links = invitationService.listInvitationLinks(
				workspaceId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Shareable invitation links retrieved successfully", links, dateTimeUtil.nowUtc()));
	}

	@PostMapping("/workspaces/{workspaceId}/invitation-links/{invitationId}/regenerate")
	public ResponseEntity<ApiResponse<WorkspaceInvitationLinkResponse>> regenerateInvitationLink(
			@PathVariable String workspaceId,
			@PathVariable String invitationId,
			@Valid @RequestBody(required = false) CreateInvitationLinkRequest request) {
		WorkspaceInvitationLinkResponse regenerated = invitationService.regenerateInvitationLink(
				workspaceId, invitationId, SecurityUtils.getCurrentUserId(), request);
		return ResponseEntity.ok(ApiResponse.success(
				"Shareable invitation link regenerated", regenerated, dateTimeUtil.nowUtc()));
	}

	@DeleteMapping("/workspaces/{workspaceId}/invitation-links/{invitationId}")
	public ResponseEntity<ApiResponse<WorkspaceInvitationResponse>> revokeInvitationLink(
			@PathVariable String workspaceId,
			@PathVariable String invitationId) {
		WorkspaceInvitationResponse revoked = invitationService.revokeInvitationLink(
				workspaceId, invitationId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Shareable invitation link revoked", revoked, dateTimeUtil.nowUtc()));
	}

	@GetMapping("/invitations/resolve")
	public ResponseEntity<ApiResponse<ResolvedInvitationResponse>> resolveInvitationToken(
			@RequestParam String token,
			HttpServletRequest httpRequest) {
		ResolvedInvitationResponse resolved = invitationService.resolveInvitationToken(token, httpRequest);
		return ResponseEntity.ok(ApiResponse.success(
				"Invitation token resolved", resolved, dateTimeUtil.nowUtc()));
	}

	@PostMapping("/invitations/accept-token")
	public ResponseEntity<ApiResponse<AcceptInvitationTokenResponse>> acceptInvitationToken(
			@Valid @RequestBody AcceptInvitationTokenRequest request,
			HttpServletRequest httpRequest) {
		AcceptInvitationTokenResponse accepted = invitationService.acceptInvitationToken(
				request.token(), SecurityUtils.getCurrentUserId(), httpRequest);
		return ResponseEntity.ok(ApiResponse.success(
				accepted.alreadyMember()
						? "You are already a member of this workspace"
						: "Workspace invitation accepted",
				accepted,
				dateTimeUtil.nowUtc()));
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
