package com.syncengine.service;

import com.syncengine.dto.request.LoginRequest;
import com.syncengine.dto.request.RegisterRequest;
import com.syncengine.dto.response.AuthResponse;
import com.syncengine.dto.response.UserResponse;
import com.syncengine.exception.InvalidCredentialsException;
import com.syncengine.model.User;
import com.syncengine.security.JwtService;
import com.syncengine.service.TokenService.RotatedRefreshToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AuthService {

	private static final String INVALID_CREDENTIALS_MESSAGE = "Invalid email or password";

	private final UserService userService;
	private final TokenService tokenService;
	private final JwtService jwtService;
	private final PasswordEncoder passwordEncoder;

	public AuthService(
			UserService userService,
			TokenService tokenService,
			JwtService jwtService,
			PasswordEncoder passwordEncoder) {
		this.userService = userService;
		this.tokenService = tokenService;
		this.jwtService = jwtService;
		this.passwordEncoder = passwordEncoder;
	}

	public UserResponse register(RegisterRequest request) {
		if (request.confirmPassword() != null && !request.confirmPassword().equals(request.password())) {
			throw new IllegalArgumentException("Password and confirmPassword must match");
		}
		User savedUser = userService.createUser(request);
		return UserResponse.from(savedUser);
	}

	public AuthResult login(LoginRequest request) {
		return login(request, null, null);
	}

	public AuthResult login(LoginRequest request, String deviceSummary, String ipAddressMasked) {
		User user = userService.getActiveUserByEmail(request.email());
		if (user == null || !passwordEncoder.matches(request.password(), user.getPasswordHash())) {
			throw new InvalidCredentialsException(INVALID_CREDENTIALS_MESSAGE);
		}

		String accessToken = jwtService.generateAccessToken(user);
		String refreshToken = tokenService.createRefreshToken(
				user.getId(), deviceSummary, ipAddressMasked);
		AuthResponse authResponse = AuthResponse.bearer(
				accessToken,
				jwtService.getAccessTokenExpirationSeconds(),
				UserResponse.from(user));

		return new AuthResult(authResponse, refreshToken);
	}

	public AuthResult refresh(String rawRefreshToken) {
		return refresh(rawRefreshToken, null, null);
	}

	public AuthResult refresh(String rawRefreshToken, String deviceSummary, String ipAddressMasked) {
		RotatedRefreshToken rotated = tokenService.rotateRefreshToken(
				rawRefreshToken, deviceSummary, ipAddressMasked);
		User user = userService.getActiveUserById(rotated.userId());

		String accessToken = jwtService.generateAccessToken(user);
		AuthResponse authResponse = AuthResponse.bearer(
				accessToken,
				jwtService.getAccessTokenExpirationSeconds(),
				UserResponse.from(user));

		return new AuthResult(authResponse, rotated.newRawToken());
	}

	public void logout(String rawRefreshToken) {
		tokenService.revokeRefreshTokenIfPresent(rawRefreshToken);
	}

	public UserResponse getCurrentUser(String userId) {
		return userService.getUserProfile(userId);
	}

	public record AuthResult(AuthResponse response, String rawRefreshToken) {
	}
}
