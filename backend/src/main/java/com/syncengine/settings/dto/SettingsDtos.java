package com.syncengine.settings.dto;

import com.syncengine.dto.response.AuthResponse;
import com.syncengine.model.User;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.service.TokenService.ActiveSessionInfo;
import com.syncengine.settings.model.UserPreferencesEntity;
import com.syncengine.settings.model.UserPreferencesEntity.AppearancePreferences;
import com.syncengine.settings.model.UserPreferencesEntity.EditorPreferences;
import com.syncengine.settings.model.UserPreferencesEntity.NotificationPreferences;
import com.syncengine.settings.model.UserPreferencesEntity.PrivacyPreferences;
import com.syncengine.settings.model.UserPreferencesEntity.WorkspaceDefaultPreferences;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

public final class SettingsDtos {

	private SettingsDtos() {
	}

	public record AccountProfileResponse(
			String id,
			String username,
			String displayName,
			String email,
			String bio,
			String avatarId,
			String profilePhotoUrl,
			String status,
			Instant createdAt,
			Instant updatedAt) {

		public static AccountProfileResponse from(User user) {
			String effectiveDisplayName = (user.getDisplayName() != null && !user.getDisplayName().isBlank())
					? user.getDisplayName()
					: user.getUsername();
			String effectivePhotoUrl = (user.getProfilePhotoUrl() != null && !user.getProfilePhotoUrl().isBlank())
					? user.getProfilePhotoUrl()
					: null;
			return new AccountProfileResponse(
					user.getId(),
					user.getUsername(),
					effectiveDisplayName,
					user.getEmail(),
					user.getBio() != null ? user.getBio() : "",
					(user.getAvatarId() != null && !user.getAvatarId().isBlank())
							? user.getAvatarId()
							: "initials",
					effectivePhotoUrl,
					user.isEnabled() ? "Active" : "Disabled",
					user.getCreatedAt(),
					user.getUpdatedAt());
		}
	}

	public record UpdateProfileRequest(
			@NotBlank(message = "Display name is required")
			@Size(min = 2, max = 50, message = "Display name must be between 2 and 50 characters")
			String displayName,

			@Size(max = 200, message = "Bio must not exceed 200 characters")
			String bio,

			@Pattern(
					regexp = "^(initials|sky|emerald|amber|violet|rose|indigo|teal)$",
					message = "Selected avatar preset is not supported")
			String avatarId) {

		public UpdateProfileRequest {
			displayName = displayName == null ? null : displayName.trim();
			bio = bio == null ? "" : bio.trim();
			avatarId = (avatarId == null || avatarId.isBlank()) ? null : avatarId.trim().toLowerCase();
		}
	}

	public record EditorPreferencesDto(
			@Min(value = 11, message = "Font size must be at least 11px")
			@Max(value = 24, message = "Font size must not exceed 24px")
			int fontSize,

			@Min(value = 2, message = "Tab size must be 2 or 4 spaces")
			@Max(value = 4, message = "Tab size must be 2 or 4 spaces")
			int tabSize,

			@NotBlank(message = "Word wrap mode is required")
			@Pattern(regexp = "^(off|on|bounded)$", message = "Word wrap must be off, on, or bounded")
			String wordWrap,

			boolean minimapEnabled,

			@NotBlank(message = "Line numbers mode is required")
			@Pattern(regexp = "^(on|off|relative)$", message = "Line numbers must be on, off, or relative")
			String lineNumbers,

			boolean autoSaveEnabled,

			@Min(value = 500, message = "Auto-save delay must be at least 500 ms")
			@Max(value = 10000, message = "Auto-save delay must not exceed 10000 ms")
			int autoSaveDelayMs,

			boolean formatOnSave,
			boolean bracketPairColorization,

			@NotBlank(message = "Cursor style is required")
			@Pattern(regexp = "^(line|block|underline)$", message = "Cursor style must be line, block, or underline")
			String cursorStyle) {

		public static EditorPreferencesDto from(EditorPreferences p) {
			return new EditorPreferencesDto(
					p.getFontSize(),
					p.getTabSize(),
					p.getWordWrap(),
					p.isMinimapEnabled(),
					p.getLineNumbers(),
					p.isAutoSaveEnabled(),
					p.getAutoSaveDelayMs(),
					p.isFormatOnSave(),
					p.isBracketPairColorization(),
					p.getCursorStyle());
		}
	}

	public record WorkspaceDefaultPreferencesDto(
			@NotNull(message = "Default invite role is required")
			WorkspaceRole defaultRoleForInvites,

			@NotBlank(message = "Default starter language is required")
			@Pattern(
					regexp = "^(typescript|javascript|java|python|cpp|plaintext)$",
					message = "Unsupported starter language")
			String defaultLanguage,

			boolean defaultStarterFileEnabled,
			boolean confirmBeforeDelete,
			boolean autoOpenLastWorkspace) {

		public static WorkspaceDefaultPreferencesDto from(WorkspaceDefaultPreferences p) {
			return new WorkspaceDefaultPreferencesDto(
					p.getDefaultRoleForInvites(),
					p.getDefaultLanguage(),
					p.isDefaultStarterFileEnabled(),
					p.isConfirmBeforeDelete(),
					p.isAutoOpenLastWorkspace());
		}
	}

	public record NotificationPreferencesDto(
			boolean inAppNotificationsEnabled,
			boolean workspaceInvitations,
			boolean roleAndMembershipChanges,
			boolean chatMentionsAndMessages,
			boolean activityFeedEvents,
			boolean browserDesktopNotifications,
			boolean soundEffectsEnabled) {

		public static NotificationPreferencesDto from(NotificationPreferences p) {
			return new NotificationPreferencesDto(
					p.isInAppNotificationsEnabled(),
					p.isWorkspaceInvitations(),
					p.isRoleAndMembershipChanges(),
					p.isChatMentionsAndMessages(),
					p.isActivityFeedEvents(),
					p.isBrowserDesktopNotifications(),
					p.isSoundEffectsEnabled());
		}
	}

	public record AppearancePreferencesDto(
			@NotBlank(message = "Theme is required")
			@Pattern(regexp = "^(dark|light|system)$", message = "Theme must be dark, light, or system")
			String theme,

			@NotBlank(message = "Editor theme is required")
			@Pattern(
					regexp = "^(sync-auto|vs-dark|vs|hc-black)$",
					message = "Editor theme must be sync-auto, vs-dark, vs, or hc-black")
			String editorTheme,

			@NotBlank(message = "UI density is required")
			@Pattern(regexp = "^(comfortable|compact)$", message = "UI density must be comfortable or compact")
			String uiDensity,

			boolean reducedMotion) {

		public static AppearancePreferencesDto from(AppearancePreferences p) {
			return new AppearancePreferencesDto(
					p.getTheme(),
					p.getEditorTheme(),
					p.getUiDensity(),
					p.isReducedMotion());
		}
	}

	public record PrivacyPreferencesDto(
			boolean showOnlinePresence,
			boolean showCurrentDocumentInPresence,
			boolean showEmailInMemberDirectory,
			boolean allowWorkspaceInvitations,
			boolean showActivityInRecentFeed) {

		public static PrivacyPreferencesDto from(PrivacyPreferences p) {
			return new PrivacyPreferencesDto(
					p.isShowOnlinePresence(),
					p.isShowCurrentDocumentInPresence(),
					p.isShowEmailInMemberDirectory(),
					p.isAllowWorkspaceInvitations(),
					p.isShowActivityInRecentFeed());
		}
	}

	public record SettingsBundleResponse(
			AccountProfileResponse profile,
			EditorPreferencesDto editor,
			WorkspaceDefaultPreferencesDto workspace,
			NotificationPreferencesDto notifications,
			AppearancePreferencesDto appearance,
			PrivacyPreferencesDto privacy,
			Instant updatedAt) {

		public static SettingsBundleResponse from(User user, UserPreferencesEntity prefs) {
			return new SettingsBundleResponse(
					AccountProfileResponse.from(user),
					EditorPreferencesDto.from(prefs.getEditor()),
					WorkspaceDefaultPreferencesDto.from(prefs.getWorkspace()),
					NotificationPreferencesDto.from(prefs.getNotifications()),
					AppearancePreferencesDto.from(prefs.getAppearance()),
					PrivacyPreferencesDto.from(prefs.getPrivacy()),
					prefs.getUpdatedAt() != null ? prefs.getUpdatedAt() : user.getUpdatedAt());
		}
	}

	public record ChangePasswordRequest(
			@NotBlank(message = "Current password is required")
			String currentPassword,

			@NotBlank(message = "New password is required")
			@Size(min = 8, max = 72, message = "New password must be between 8 and 72 characters")
			@Pattern(
					regexp = "^(?=.*[A-Za-z])(?=.*\\d).+$",
					message = "New password must include at least one letter and one number")
			String newPassword,

			@NotBlank(message = "Password confirmation is required")
			String confirmNewPassword) {
	}

	public record ChangePasswordResponse(
			String message,
			AuthResponse session,
			int revokedOtherSessions) {
	}

	public record ActiveSessionResponse(
			String sessionId,
			String deviceSummary,
			String ipAddressMasked,
			Instant createdAt,
			Instant lastUsedAt,
			Instant expiresAt,
			boolean current) {

		public static ActiveSessionResponse from(ActiveSessionInfo info) {
			return new ActiveSessionResponse(
					info.sessionId(),
					info.deviceSummary(),
					info.ipAddressMasked(),
					info.createdAt(),
					info.lastUsedAt(),
					info.expiresAt(),
					info.current());
		}
	}

	public record ActiveSessionsListResponse(
			List<ActiveSessionResponse> sessions,
			int totalActive) {
	}

	public record RevokeSessionResultResponse(
			String revokedSessionId,
			int revokedTokenCount) {
	}

	public record RevokeOtherSessionsResponse(
			int revokedSessionCount,
			AuthResponse session) {
	}
}
