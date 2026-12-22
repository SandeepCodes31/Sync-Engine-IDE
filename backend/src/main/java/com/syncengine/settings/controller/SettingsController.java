package com.syncengine.settings.controller;

import com.syncengine.config.CookieProperties;
import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.security.SecurityRateLimitService;
import com.syncengine.security.SecurityUtils;
import com.syncengine.service.TokenService;
import com.syncengine.settings.dto.SettingsDtos.ActiveSessionsListResponse;
import com.syncengine.settings.dto.SettingsDtos.AppearancePreferencesDto;
import com.syncengine.settings.dto.SettingsDtos.ChangePasswordRequest;
import com.syncengine.settings.dto.SettingsDtos.ChangePasswordResponse;
import com.syncengine.settings.dto.SettingsDtos.EditorPreferencesDto;
import com.syncengine.settings.dto.SettingsDtos.NotificationPreferencesDto;
import com.syncengine.settings.dto.SettingsDtos.PrivacyPreferencesDto;
import com.syncengine.settings.dto.SettingsDtos.RevokeOtherSessionsResponse;
import com.syncengine.settings.dto.SettingsDtos.RevokeSessionResultResponse;
import com.syncengine.settings.dto.SettingsDtos.SettingsBundleResponse;
import com.syncengine.settings.dto.SettingsDtos.UpdateProfileRequest;
import com.syncengine.settings.dto.SettingsDtos.WorkspaceDefaultPreferencesDto;
import com.syncengine.settings.service.SettingsService;
import com.syncengine.settings.service.SettingsService.PasswordChangeResult;
import com.syncengine.settings.service.SettingsService.RevokeOthersResult;
import com.syncengine.util.DateTimeUtil;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.Arrays;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(ApiConstants.API_V1_BASE + "/settings")
public class SettingsController {

	private final SettingsService settingsService;
	private final TokenService tokenService;
	private final CookieProperties cookieProperties;
	private final SecurityRateLimitService securityRateLimitService;
	private final DateTimeUtil dateTimeUtil;

	public SettingsController(
			SettingsService settingsService,
			TokenService tokenService,
			CookieProperties cookieProperties,
			SecurityRateLimitService securityRateLimitService,
			DateTimeUtil dateTimeUtil) {
		this.settingsService = settingsService;
		this.tokenService = tokenService;
		this.cookieProperties = cookieProperties;
		this.securityRateLimitService = securityRateLimitService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@GetMapping
	public ResponseEntity<ApiResponse<SettingsBundleResponse>> getSettings() {
		SettingsBundleResponse bundle = settingsService.getSettings(SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Settings fetched successfully", bundle, dateTimeUtil.nowUtc()));
	}

	@PatchMapping("/profile")
	public ResponseEntity<ApiResponse<SettingsBundleResponse>> updateProfile(
			@Valid @RequestBody UpdateProfileRequest request) {
		SettingsBundleResponse updated = settingsService.updateProfile(
				SecurityUtils.getCurrentUserId(), request);
		return ResponseEntity.ok(ApiResponse.success(
				"Profile settings updated successfully", updated, dateTimeUtil.nowUtc()));
	}

	@PatchMapping("/editor")
	public ResponseEntity<ApiResponse<EditorPreferencesDto>> updateEditorPreferences(
			@Valid @RequestBody EditorPreferencesDto request) {
		EditorPreferencesDto updated = settingsService.updateEditorPreferences(
				SecurityUtils.getCurrentUserId(), request);
		return ResponseEntity.ok(ApiResponse.success(
				"Editor preferences updated successfully", updated, dateTimeUtil.nowUtc()));
	}

	@PatchMapping("/workspace")
	public ResponseEntity<ApiResponse<WorkspaceDefaultPreferencesDto>> updateWorkspaceDefaults(
			@Valid @RequestBody WorkspaceDefaultPreferencesDto request) {
		WorkspaceDefaultPreferencesDto updated = settingsService.updateWorkspaceDefaults(
				SecurityUtils.getCurrentUserId(), request);
		return ResponseEntity.ok(ApiResponse.success(
				"Workspace default preferences updated successfully", updated, dateTimeUtil.nowUtc()));
	}

	@PatchMapping("/notifications")
	public ResponseEntity<ApiResponse<NotificationPreferencesDto>> updateNotificationPreferences(
			@Valid @RequestBody NotificationPreferencesDto request) {
		NotificationPreferencesDto updated = settingsService.updateNotificationPreferences(
				SecurityUtils.getCurrentUserId(), request);
		return ResponseEntity.ok(ApiResponse.success(
				"Notification preferences updated successfully", updated, dateTimeUtil.nowUtc()));
	}

	@PatchMapping("/appearance")
	public ResponseEntity<ApiResponse<AppearancePreferencesDto>> updateAppearancePreferences(
			@Valid @RequestBody AppearancePreferencesDto request) {
		AppearancePreferencesDto updated = settingsService.updateAppearancePreferences(
				SecurityUtils.getCurrentUserId(), request);
		return ResponseEntity.ok(ApiResponse.success(
				"Appearance preferences updated successfully", updated, dateTimeUtil.nowUtc()));
	}

	@PatchMapping("/privacy")
	public ResponseEntity<ApiResponse<PrivacyPreferencesDto>> updatePrivacyPreferences(
			@Valid @RequestBody PrivacyPreferencesDto request) {
		PrivacyPreferencesDto updated = settingsService.updatePrivacyPreferences(
				SecurityUtils.getCurrentUserId(), request);
		return ResponseEntity.ok(ApiResponse.success(
				"Privacy settings updated successfully", updated, dateTimeUtil.nowUtc()));
	}

	@PostMapping("/change-password")
	public ResponseEntity<ApiResponse<ChangePasswordResponse>> changePassword(
			@Valid @RequestBody ChangePasswordRequest request,
			HttpServletRequest httpRequest,
			HttpServletResponse httpResponse) {
		String userId = SecurityUtils.getCurrentUserId();
		securityRateLimitService.checkPasswordChangeAllowed(httpRequest, userId);

		PasswordChangeResult result = settingsService.changePassword(
				userId,
				request,
				extractRefreshCookie(httpRequest),
				TokenService.extractDeviceSummary(httpRequest),
				TokenService.extractMaskedIp(httpRequest));
		httpResponse.addHeader(
				HttpHeaders.SET_COOKIE,
				tokenService.buildRefreshCookie(result.rawRefreshToken()).toString());

		return ResponseEntity.ok(ApiResponse.success(
				result.response().message(), result.response(), dateTimeUtil.nowUtc()));
	}

	@GetMapping("/sessions")
	public ResponseEntity<ApiResponse<ActiveSessionsListResponse>> listActiveSessions(
			HttpServletRequest httpRequest) {
		ActiveSessionsListResponse response = settingsService.listActiveSessions(
				SecurityUtils.getCurrentUserId(),
				extractRefreshCookie(httpRequest));
		return ResponseEntity.ok(ApiResponse.success(
				"Active sessions fetched successfully", response, dateTimeUtil.nowUtc()));
	}

	@DeleteMapping("/sessions/{sessionId}")
	public ResponseEntity<ApiResponse<RevokeSessionResultResponse>> revokeSession(
			@PathVariable String sessionId,
			HttpServletRequest httpRequest) {
		RevokeSessionResultResponse result = settingsService.revokeSession(
				SecurityUtils.getCurrentUserId(),
				sessionId,
				extractRefreshCookie(httpRequest));
		return ResponseEntity.ok(ApiResponse.success(
				"Session revoked successfully", result, dateTimeUtil.nowUtc()));
	}

	@PostMapping("/sessions/revoke-others")
	public ResponseEntity<ApiResponse<RevokeOtherSessionsResponse>> revokeOtherSessions(
			HttpServletRequest httpRequest,
			HttpServletResponse httpResponse) {
		RevokeOthersResult result = settingsService.revokeOtherSessions(
				SecurityUtils.getCurrentUserId(),
				extractRefreshCookie(httpRequest),
				TokenService.extractDeviceSummary(httpRequest),
				TokenService.extractMaskedIp(httpRequest));
		if (result.rawRefreshToken() != null && !result.rawRefreshToken().isBlank()) {
			httpResponse.addHeader(
					HttpHeaders.SET_COOKIE,
					tokenService.buildRefreshCookie(result.rawRefreshToken()).toString());
		}
		return ResponseEntity.ok(ApiResponse.success(
				"Other active sessions signed out successfully", result.response(), dateTimeUtil.nowUtc()));
	}

	private String extractRefreshCookie(HttpServletRequest request) {
		Cookie[] cookies = request.getCookies();
		if (cookies == null) {
			return null;
		}
		return Arrays.stream(cookies)
				.filter(cookie -> cookieProperties.refreshName().equals(cookie.getName()))
				.map(Cookie::getValue)
				.findFirst()
				.orElse(null);
	}
}
