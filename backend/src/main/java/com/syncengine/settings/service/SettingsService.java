package com.syncengine.settings.service;

import com.syncengine.dto.response.AuthResponse;
import com.syncengine.dto.response.UserResponse;
import com.syncengine.exception.InvalidCredentialsException;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.presence.router.PresenceEventRouter;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import com.syncengine.service.TokenService;
import com.syncengine.service.UserService;
import com.syncengine.settings.dto.SettingsDtos.ActiveSessionResponse;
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
import com.syncengine.settings.model.UserPreferencesEntity;
import com.syncengine.util.DateTimeUtil;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Coordinates user account profile mutations, preference persistence, secure password updates,
 * active session inspection/revocation, and real-time multi-tab synchronization.
 */
@Service
public class SettingsService {

	private final UserService userService;
	private final UserRepository userRepository;
	private final UserPreferencesService preferencesService;
	private final TokenService tokenService;
	private final JwtService jwtService;
	private final PasswordEncoder passwordEncoder;
	private final SettingsRealtimePublisher realtimePublisher;
	private final DateTimeUtil dateTimeUtil;
	private ObjectProvider<PresenceEventRouter> presenceEventRouterProvider;
	private ObjectProvider<WorkspaceRepository> workspaceRepositoryProvider;

	public SettingsService(
			UserService userService,
			UserRepository userRepository,
			UserPreferencesService preferencesService,
			TokenService tokenService,
			JwtService jwtService,
			PasswordEncoder passwordEncoder,
			SettingsRealtimePublisher realtimePublisher,
			DateTimeUtil dateTimeUtil) {
		this.userService = userService;
		this.userRepository = userRepository;
		this.preferencesService = preferencesService;
		this.tokenService = tokenService;
		this.jwtService = jwtService;
		this.passwordEncoder = passwordEncoder;
		this.realtimePublisher = realtimePublisher;
		this.dateTimeUtil = dateTimeUtil;
	}

	@Autowired(required = false)
	public void setPresenceEventRouterProvider(ObjectProvider<PresenceEventRouter> provider) {
		this.presenceEventRouterProvider = provider;
	}

	@Autowired(required = false)
	public void setWorkspaceRepositoryProvider(ObjectProvider<WorkspaceRepository> provider) {
		this.workspaceRepositoryProvider = provider;
	}

	public SettingsBundleResponse getSettings(String userId) {
		User user = userService.getActiveUserById(userId);
		UserPreferencesEntity prefs = preferencesService.getOrCreatePreferences(userId);
		return SettingsBundleResponse.from(user, prefs);
	}

	public SettingsBundleResponse updateProfile(String userId, UpdateProfileRequest request) {
		User user = userService.getActiveUserById(userId);
		user.setDisplayName(request.displayName());
		user.setBio(request.bio());
		if (request.avatarId() != null) {
			user.setAvatarId(request.avatarId());
		}
		user.setUpdatedAt(dateTimeUtil.nowUtc());
		User savedUser = userRepository.save(user);
		UserPreferencesEntity prefs = preferencesService.getOrCreatePreferences(userId);
		realtimePublisher.publishSettingsUpdated(userId, "profile");
		return SettingsBundleResponse.from(savedUser, prefs);
	}

	public EditorPreferencesDto updateEditorPreferences(String userId, EditorPreferencesDto request) {
		userService.getActiveUserById(userId);
		UserPreferencesEntity saved = preferencesService.updateEditorPreferences(userId, request);
		realtimePublisher.publishSettingsUpdated(userId, "editor");
		return EditorPreferencesDto.from(saved.getEditor());
	}

	public WorkspaceDefaultPreferencesDto updateWorkspaceDefaults(
			String userId,
			WorkspaceDefaultPreferencesDto request) {
		userService.getActiveUserById(userId);
		UserPreferencesEntity saved = preferencesService.updateWorkspaceDefaults(userId, request);
		realtimePublisher.publishSettingsUpdated(userId, "workspace");
		return WorkspaceDefaultPreferencesDto.from(saved.getWorkspace());
	}

	public NotificationPreferencesDto updateNotificationPreferences(
			String userId,
			NotificationPreferencesDto request) {
		userService.getActiveUserById(userId);
		UserPreferencesEntity saved = preferencesService.updateNotificationPreferences(userId, request);
		realtimePublisher.publishSettingsUpdated(userId, "notifications");
		return NotificationPreferencesDto.from(saved.getNotifications());
	}

	public AppearancePreferencesDto updateAppearancePreferences(
			String userId,
			AppearancePreferencesDto request) {
		userService.getActiveUserById(userId);
		UserPreferencesEntity saved = preferencesService.updateAppearancePreferences(userId, request);
		realtimePublisher.publishSettingsUpdated(userId, "appearance");
		return AppearancePreferencesDto.from(saved.getAppearance());
	}

	public PrivacyPreferencesDto updatePrivacyPreferences(
			String userId,
			PrivacyPreferencesDto request) {
		userService.getActiveUserById(userId);
		UserPreferencesEntity saved = preferencesService.updatePrivacyPreferences(userId, request);
		realtimePublisher.publishSettingsUpdated(userId, "privacy");
		reconcilePresencePrivacyForUser(userId);
		return PrivacyPreferencesDto.from(saved.getPrivacy());
	}

	public PasswordChangeResult changePassword(
			String userId,
			ChangePasswordRequest request,
			String currentRawRefreshToken,
			String deviceSummary,
			String maskedIp) {
		User user = userService.getActiveUserById(userId);
		if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
			throw new InvalidCredentialsException("Current password is incorrect");
		}
		if (!request.newPassword().equals(request.confirmNewPassword())) {
			throw new IllegalArgumentException("New password and confirmation do not match");
		}
		if (passwordEncoder.matches(request.newPassword(), user.getPasswordHash())) {
			throw new IllegalArgumentException("New password must be different from your current password");
		}
		String lowerNew = request.newPassword().trim().toLowerCase(Locale.ROOT);
		if (lowerNew.equals(user.getUsername().toLowerCase(Locale.ROOT))
				|| lowerNew.equals(user.getEmail().toLowerCase(Locale.ROOT))) {
			throw new IllegalArgumentException("New password must not match your username or email");
		}

		Instant now = dateTimeUtil.nowUtc();
		int previousActiveCount = tokenService.listActiveSessions(userId, currentRawRefreshToken).size();
		tokenService.revokeAllActiveUserTokens(userId);

		user.setPasswordHash(passwordEncoder.encode(request.newPassword()));
		user.setTokenVersion(user.getTokenVersion() + 1);
		user.setUpdatedAt(now);
		User savedUser = userRepository.save(user);

		// Keep the caller's current browser authenticated with fresh credentials
		String nextRefreshToken = tokenService.createRefreshToken(userId, deviceSummary, maskedIp);
		String nextAccessToken = jwtService.generateAccessToken(savedUser);
		AuthResponse session = AuthResponse.bearer(
				nextAccessToken,
				jwtService.getAccessTokenExpirationSeconds(),
				UserResponse.from(savedUser));

		realtimePublisher.publishSessionRevoked(userId, "PASSWORD_CHANGED");
		int revokedOtherCount = Math.max(0, previousActiveCount - 1);
		return new PasswordChangeResult(
				new ChangePasswordResponse(
						"Password updated successfully. Other active sessions have been signed out.",
						session,
						revokedOtherCount),
				nextRefreshToken);
	}

	public ActiveSessionsListResponse listActiveSessions(String userId, String currentRawRefreshToken) {
		userService.getActiveUserById(userId);
		List<ActiveSessionResponse> sessions = tokenService.listActiveSessions(userId, currentRawRefreshToken)
				.stream()
				.map(ActiveSessionResponse::from)
				.toList();
		return new ActiveSessionsListResponse(sessions, sessions.size());
	}

	public RevokeSessionResultResponse revokeSession(
			String userId,
			String sessionId,
			String currentRawRefreshToken) {
		userService.getActiveUserById(userId);
		int revoked = tokenService.revokeSession(userId, sessionId, currentRawRefreshToken);
		realtimePublisher.publishSessionRevoked(userId, "SINGLE_SESSION_REVOKED");
		return new RevokeSessionResultResponse(sessionId, revoked);
	}

	public RevokeOthersResult revokeOtherSessions(
			String userId,
			String currentRawRefreshToken,
			String deviceSummary,
			String maskedIp) {
		User user = userService.getActiveUserById(userId);
		int revokedCount = tokenService.revokeOtherSessions(userId, currentRawRefreshToken);

		// Increment tokenVersion so access tokens held by revoked sessions are immediately rejected
		user.setTokenVersion(user.getTokenVersion() + 1);
		user.setUpdatedAt(dateTimeUtil.nowUtc());
		User savedUser = userRepository.save(user);

		String freshAccessToken = jwtService.generateAccessToken(savedUser);
		String freshRefreshToken = null;
		if (currentRawRefreshToken != null && !currentRawRefreshToken.isBlank()) {
			try {
				freshRefreshToken = tokenService.rotateRefreshToken(
						currentRawRefreshToken, deviceSummary, maskedIp).newRawToken();
			} catch (RuntimeException ignored) {
				freshRefreshToken = tokenService.createRefreshToken(userId, deviceSummary, maskedIp);
			}
		} else {
			freshRefreshToken = tokenService.createRefreshToken(userId, deviceSummary, maskedIp);
		}

		AuthResponse session = AuthResponse.bearer(
				freshAccessToken,
				jwtService.getAccessTokenExpirationSeconds(),
				UserResponse.from(savedUser));
		realtimePublisher.publishSessionRevoked(userId, "REVOKE_OTHER_SESSIONS");
		return new RevokeOthersResult(
				new RevokeOtherSessionsResponse(revokedCount, session),
				freshRefreshToken);
	}

	private void reconcilePresencePrivacyForUser(String userId) {
		PresenceEventRouter router = presenceEventRouterProvider != null
				? presenceEventRouterProvider.getIfAvailable()
				: null;
		WorkspaceRepository wsRepo = workspaceRepositoryProvider != null
				? workspaceRepositoryProvider.getIfAvailable()
				: null;
		if (router == null || wsRepo == null) {
			return;
		}
		for (Workspace ws : wsRepo.findByMembersUserIdOrderByUpdatedAtDesc(userId)) {
			router.broadcastWorkspacePresenceSnapshot(ws.getId());
		}
	}

	public record PasswordChangeResult(ChangePasswordResponse response, String rawRefreshToken) {
	}

	public record RevokeOthersResult(RevokeOtherSessionsResponse response, String rawRefreshToken) {
	}
}
