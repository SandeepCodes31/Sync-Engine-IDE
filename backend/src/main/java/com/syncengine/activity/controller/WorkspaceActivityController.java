package com.syncengine.activity.controller;

import com.syncengine.activity.dto.ActivityPageResponse;
import com.syncengine.activity.dto.ActivityResponse;
import com.syncengine.activity.dto.ActivitySummaryResponse;
import com.syncengine.activity.service.WorkspaceActivityService;
import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.security.SecurityUtils;
import com.syncengine.util.DateTimeUtil;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authenticated REST endpoints serving chronological, workspace-authorized
 * activity streams, summary statistics, and individual event details.
 */
@RestController
@RequestMapping(ApiConstants.API_V1_BASE)
public class WorkspaceActivityController {

	private final WorkspaceActivityService activityService;
	private final DateTimeUtil dateTimeUtil;

	public WorkspaceActivityController(
			WorkspaceActivityService activityService,
			DateTimeUtil dateTimeUtil) {
		this.activityService = activityService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@GetMapping("/activity")
	public ResponseEntity<ApiResponse<ActivityPageResponse>> getActivityFeed(
			@RequestParam(required = false) String workspaceId,
			@RequestParam(required = false) String actorId,
			@RequestParam(required = false) String eventType,
			@RequestParam(required = false) String category,
			@RequestParam(required = false) String dateRange,
			@RequestParam(required = false) String from,
			@RequestParam(required = false) String to,
			@RequestParam(required = false) String search,
			@RequestParam(defaultValue = "newest") String sort,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "20") int size) {
		String effectiveFilter = (eventType != null && !eventType.isBlank()) ? eventType : category;
		ActivityPageResponse feed = activityService.listActivities(
				SecurityUtils.getCurrentUserId(),
				workspaceId,
				actorId,
				effectiveFilter,
				dateRange,
				from,
				to,
				search,
				sort,
				page,
				size);
		return ResponseEntity.ok(ApiResponse.success(
				"Recent activity retrieved successfully", feed, dateTimeUtil.nowUtc()));
	}

	@GetMapping("/activity/summary")
	public ResponseEntity<ApiResponse<ActivitySummaryResponse>> getActivitySummary(
			@RequestParam(required = false) String workspaceId) {
		ActivitySummaryResponse summary = activityService.getActivitySummary(
				SecurityUtils.getCurrentUserId(), workspaceId);
		return ResponseEntity.ok(ApiResponse.success(
				"Activity summary retrieved successfully", summary, dateTimeUtil.nowUtc()));
	}

	@GetMapping("/activity/{activityId}")
	public ResponseEntity<ApiResponse<ActivityResponse>> getActivityDetail(
			@PathVariable String activityId) {
		ActivityResponse detail = activityService.getActivityDetail(
				activityId, SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Activity detail retrieved successfully", detail, dateTimeUtil.nowUtc()));
	}

	@GetMapping("/workspaces/{workspaceId}/activity")
	public ResponseEntity<ApiResponse<ActivityPageResponse>> getWorkspaceActivity(
			@PathVariable String workspaceId,
			@RequestParam(required = false) String actorId,
			@RequestParam(required = false) String eventType,
			@RequestParam(required = false) String category,
			@RequestParam(required = false) String dateRange,
			@RequestParam(required = false) String from,
			@RequestParam(required = false) String to,
			@RequestParam(required = false) String search,
			@RequestParam(defaultValue = "newest") String sort,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "20") int size) {
		String effectiveFilter = (eventType != null && !eventType.isBlank()) ? eventType : category;
		ActivityPageResponse feed = activityService.listActivities(
				SecurityUtils.getCurrentUserId(),
				workspaceId,
				actorId,
				effectiveFilter,
				dateRange,
				from,
				to,
				search,
				sort,
				page,
				size);
		return ResponseEntity.ok(ApiResponse.success(
				"Workspace activity retrieved successfully", feed, dateTimeUtil.nowUtc()));
	}
}
