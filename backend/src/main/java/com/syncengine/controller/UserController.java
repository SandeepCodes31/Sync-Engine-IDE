package com.syncengine.controller;

import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.dto.response.UserSearchResultResponse;
import com.syncengine.security.SecurityUtils;
import com.syncengine.service.UserService;
import com.syncengine.util.DateTimeUtil;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(ApiConstants.API_V1_BASE + "/users")
public class UserController {

	private final UserService userService;
	private final DateTimeUtil dateTimeUtil;

	public UserController(UserService userService, DateTimeUtil dateTimeUtil) {
		this.userService = userService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@GetMapping("/search")
	public ResponseEntity<ApiResponse<List<UserSearchResultResponse>>> searchUsers(
			@RequestParam(defaultValue = "") String query,
			@RequestParam(required = false) String workspaceId,
			@RequestParam(defaultValue = "8") int limit) {
		List<UserSearchResultResponse> users = userService.searchUsers(
				SecurityUtils.getCurrentUserId(), query, workspaceId, limit);
		return ResponseEntity.ok(ApiResponse.success(
				"Users searched successfully", users, dateTimeUtil.nowUtc()));
	}
}
