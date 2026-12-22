package com.syncengine.search.controller;

import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.search.dto.GlobalSearchResponse;
import com.syncengine.search.service.GlobalSearchService;
import com.syncengine.security.SecurityUtils;
import com.syncengine.util.DateTimeUtil;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Authenticated global search endpoint returning workspace-scoped matches across workspaces,
 * files, folders, and workspace collaborators.
 */
@RestController
@RequestMapping(ApiConstants.API_V1_BASE)
public class GlobalSearchController {

	private final GlobalSearchService searchService;
	private final DateTimeUtil dateTimeUtil;

	public GlobalSearchController(GlobalSearchService searchService, DateTimeUtil dateTimeUtil) {
		this.searchService = searchService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@GetMapping("/search")
	public ResponseEntity<ApiResponse<GlobalSearchResponse>> search(
			@RequestParam(name = "q", defaultValue = "") String query,
			@RequestParam(name = "limit", defaultValue = "8") int limit) {
		GlobalSearchResponse response = searchService.search(
				SecurityUtils.getCurrentUserId(), query, limit);
		return ResponseEntity.ok(ApiResponse.success(
				"Search results retrieved successfully", response, dateTimeUtil.nowUtc()));
	}
}
