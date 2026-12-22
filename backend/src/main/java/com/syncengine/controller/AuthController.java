package com.syncengine.controller;

import com.syncengine.config.CookieProperties;
import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.request.LoginRequest;
import com.syncengine.dto.request.RegisterRequest;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.dto.response.AuthResponse;
import com.syncengine.dto.response.UserResponse;
import com.syncengine.exception.InvalidTokenException;
import com.syncengine.security.SecurityRateLimitService;
import com.syncengine.security.SecurityUtils;
import com.syncengine.service.AuthService;
import com.syncengine.service.AuthService.AuthResult;
import com.syncengine.service.TokenService;
import com.syncengine.util.DateTimeUtil;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.Arrays;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(ApiConstants.AUTH_BASE_PATH)
public class AuthController {

	private final AuthService authService;
	private final TokenService tokenService;
	private final CookieProperties cookieProperties;
	private final SecurityRateLimitService securityRateLimitService;
	private final DateTimeUtil dateTimeUtil;

	public AuthController(
			AuthService authService,
			TokenService tokenService,
			CookieProperties cookieProperties,
			SecurityRateLimitService securityRateLimitService,
			DateTimeUtil dateTimeUtil) {
		this.authService = authService;
		this.tokenService = tokenService;
		this.cookieProperties = cookieProperties;
		this.securityRateLimitService = securityRateLimitService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@PostMapping("/register")
	public ResponseEntity<ApiResponse<UserResponse>> register(
			@Valid @RequestBody RegisterRequest request,
			HttpServletRequest httpRequest) {
		securityRateLimitService.checkRegisterAllowed(httpRequest);
		UserResponse user = authService.register(request);
		return ResponseEntity.status(HttpStatus.CREATED)
				.body(ApiResponse.success(
						ApiConstants.REGISTER_SUCCESS_MESSAGE,
						user,
						dateTimeUtil.nowUtc()));
	}

	@PostMapping("/login")
	public ResponseEntity<ApiResponse<AuthResponse>> login(
			@Valid @RequestBody LoginRequest request,
			HttpServletRequest httpRequest,
			HttpServletResponse response) {
		securityRateLimitService.checkLoginAllowed(httpRequest, request.email());
		AuthResult result = authService.login(
				request,
				TokenService.extractDeviceSummary(httpRequest),
				TokenService.extractMaskedIp(httpRequest));
		response.addHeader(
				HttpHeaders.SET_COOKIE,
				tokenService.buildRefreshCookie(result.rawRefreshToken()).toString());

		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.LOGIN_SUCCESS_MESSAGE,
				result.response(),
				dateTimeUtil.nowUtc()));
	}

	@PostMapping("/refresh")
	public ResponseEntity<ApiResponse<AuthResponse>> refresh(
			HttpServletRequest request,
			HttpServletResponse response) {
		securityRateLimitService.checkRefreshAllowed(request);
		String refreshToken = extractRefreshCookie(request);
		try {
			AuthResult result = authService.refresh(
					refreshToken,
					TokenService.extractDeviceSummary(request),
					TokenService.extractMaskedIp(request));
			response.addHeader(
					HttpHeaders.SET_COOKIE,
					tokenService.buildRefreshCookie(result.rawRefreshToken()).toString());

			return ResponseEntity.ok(ApiResponse.success(
					ApiConstants.REFRESH_SUCCESS_MESSAGE,
					result.response(),
					dateTimeUtil.nowUtc()));
		} catch (InvalidTokenException ex) {
			response.addHeader(
					HttpHeaders.SET_COOKIE,
					tokenService.buildClearRefreshCookie().toString());
			throw ex;
		}
	}

	@PostMapping("/logout")
	public ResponseEntity<ApiResponse<Void>> logout(
			HttpServletRequest request,
			HttpServletResponse response) {
		String refreshToken = extractRefreshCookie(request);
		authService.logout(refreshToken);
		response.addHeader(
				HttpHeaders.SET_COOKIE,
				tokenService.buildClearRefreshCookie().toString());

		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.LOGOUT_SUCCESS_MESSAGE,
				null,
				dateTimeUtil.nowUtc()));
	}

	@GetMapping("/me")
	public ResponseEntity<ApiResponse<UserResponse>> getCurrentUser() {
		UserResponse user = authService.getCurrentUser(SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				ApiConstants.CURRENT_USER_SUCCESS_MESSAGE,
				user,
				dateTimeUtil.nowUtc()));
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
