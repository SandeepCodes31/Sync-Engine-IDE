package com.syncengine.settings.service;

import com.syncengine.model.WorkspaceRole;
import com.syncengine.notification.model.NotificationType;
import com.syncengine.settings.dto.SettingsDtos.AppearancePreferencesDto;
import com.syncengine.settings.dto.SettingsDtos.EditorPreferencesDto;
import com.syncengine.settings.dto.SettingsDtos.NotificationPreferencesDto;
import com.syncengine.settings.dto.SettingsDtos.PrivacyPreferencesDto;
import com.syncengine.settings.dto.SettingsDtos.WorkspaceDefaultPreferencesDto;
import com.syncengine.settings.model.UserPreferencesEntity;
import com.syncengine.settings.model.UserPreferencesEntity.AppearancePreferences;
import com.syncengine.settings.model.UserPreferencesEntity.EditorPreferences;
import com.syncengine.settings.model.UserPreferencesEntity.NotificationPreferences;
import com.syncengine.settings.model.UserPreferencesEntity.PrivacyPreferences;
import com.syncengine.settings.model.UserPreferencesEntity.WorkspaceDefaultPreferences;
import com.syncengine.settings.repository.UserPreferencesRepository;
import com.syncengine.util.DateTimeUtil;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * Manages persisted user preferences in MongoDB and supplies fast preference lookups with
 * safe defaults for legacy accounts and backend enforcement hooks.
 */
@Service
public class UserPreferencesService {

	private static final long PREFS_CACHE_TTL_MS = 5_000L;
	private static final int MAX_PREFS_CACHE = 4096;

	private final UserPreferencesRepository preferencesRepository;
	private final DateTimeUtil dateTimeUtil;
	private final ConcurrentHashMap<String, CachedPreferences> prefsCache = new ConcurrentHashMap<>();

	public UserPreferencesService(
			UserPreferencesRepository preferencesRepository,
			DateTimeUtil dateTimeUtil) {
		this.preferencesRepository = preferencesRepository;
		this.dateTimeUtil = dateTimeUtil;
	}

	public UserPreferencesEntity getOrCreatePreferences(String userId) {
		return preferencesRepository.findByUserId(userId)
				.orElseGet(() -> createDefaultSafely(userId));
	}

	public UserPreferencesEntity getPreferencesOrDefaultsReadOnly(String userId) {
		if (userId == null || userId.isBlank()) {
			return UserPreferencesEntity.createDefault("", dateTimeUtil.nowUtc());
		}
		return preferencesRepository.findByUserId(userId)
				.orElseGet(() -> UserPreferencesEntity.createDefault(userId, dateTimeUtil.nowUtc()));
	}

	public Map<String, UserPreferencesEntity> getPreferencesMap(Collection<String> userIds) {
		if (userIds == null || userIds.isEmpty()) {
			return Map.of();
		}
		long nowMs = System.currentTimeMillis();
		Map<String, UserPreferencesEntity> result = new HashMap<>();
		Set<String> missingIds = new HashSet<>();
		for (String uid : userIds) {
			if (uid == null || uid.isBlank()) {
				continue;
			}
			CachedPreferences cached = prefsCache.get(uid);
			if (cached != null && (nowMs - cached.cachedAtMs()) < PREFS_CACHE_TTL_MS) {
				if (cached.entity() != null) {
					result.put(uid, cached.entity());
				}
			} else {
				missingIds.add(uid);
			}
		}
		if (!missingIds.isEmpty()) {
			if (prefsCache.size() >= MAX_PREFS_CACHE) {
				prefsCache.clear();
			}
			for (UserPreferencesEntity entity : preferencesRepository.findByUserIdIn(missingIds)) {
				if (entity.getUserId() != null) {
					result.put(entity.getUserId(), entity);
					prefsCache.put(entity.getUserId(), new CachedPreferences(entity, nowMs));
					missingIds.remove(entity.getUserId());
				}
			}
			for (String unresolvedUid : missingIds) {
				prefsCache.put(unresolvedUid, new CachedPreferences(null, nowMs));
			}
		}
		return result;
	}

	public UserPreferencesEntity updateEditorPreferences(String userId, EditorPreferencesDto dto) {
		if (dto.tabSize() != 2 && dto.tabSize() != 4) {
			throw new IllegalArgumentException("Tab size must be 2 or 4 spaces");
		}
		UserPreferencesEntity entity = getOrCreatePreferences(userId);
		EditorPreferences target = entity.getEditor();
		target.setFontSize(dto.fontSize());
		target.setTabSize(dto.tabSize());
		target.setWordWrap(dto.wordWrap());
		target.setMinimapEnabled(dto.minimapEnabled());
		target.setLineNumbers(dto.lineNumbers());
		target.setAutoSaveEnabled(dto.autoSaveEnabled());
		target.setAutoSaveDelayMs(dto.autoSaveDelayMs());
		target.setFormatOnSave(dto.formatOnSave());
		target.setBracketPairColorization(dto.bracketPairColorization());
		target.setCursorStyle(dto.cursorStyle());
		entity.setUpdatedAt(dateTimeUtil.nowUtc());
		UserPreferencesEntity saved = preferencesRepository.save(entity);
		prefsCache.put(userId, new CachedPreferences(saved, System.currentTimeMillis()));
		return saved;
	}

	public UserPreferencesEntity updateWorkspaceDefaults(String userId, WorkspaceDefaultPreferencesDto dto) {
		if (dto.defaultRoleForInvites() == WorkspaceRole.OWNER) {
			throw new IllegalArgumentException("Default invitation role cannot be OWNER");
		}
		UserPreferencesEntity entity = getOrCreatePreferences(userId);
		WorkspaceDefaultPreferences target = entity.getWorkspace();
		target.setDefaultRoleForInvites(dto.defaultRoleForInvites());
		target.setDefaultLanguage(dto.defaultLanguage());
		target.setDefaultStarterFileEnabled(dto.defaultStarterFileEnabled());
		target.setConfirmBeforeDelete(dto.confirmBeforeDelete());
		target.setAutoOpenLastWorkspace(dto.autoOpenLastWorkspace());
		entity.setUpdatedAt(dateTimeUtil.nowUtc());
		UserPreferencesEntity saved = preferencesRepository.save(entity);
		prefsCache.put(userId, new CachedPreferences(saved, System.currentTimeMillis()));
		return saved;
	}

	public UserPreferencesEntity updateNotificationPreferences(String userId, NotificationPreferencesDto dto) {
		UserPreferencesEntity entity = getOrCreatePreferences(userId);
		NotificationPreferences target = entity.getNotifications();
		target.setInAppNotificationsEnabled(dto.inAppNotificationsEnabled());
		target.setWorkspaceInvitations(dto.workspaceInvitations());
		target.setRoleAndMembershipChanges(dto.roleAndMembershipChanges());
		target.setChatMentionsAndMessages(dto.chatMentionsAndMessages());
		target.setActivityFeedEvents(dto.activityFeedEvents());
		target.setBrowserDesktopNotifications(dto.browserDesktopNotifications());
		target.setSoundEffectsEnabled(dto.soundEffectsEnabled());
		entity.setUpdatedAt(dateTimeUtil.nowUtc());
		UserPreferencesEntity saved = preferencesRepository.save(entity);
		prefsCache.put(userId, new CachedPreferences(saved, System.currentTimeMillis()));
		return saved;
	}

	public UserPreferencesEntity updateAppearancePreferences(String userId, AppearancePreferencesDto dto) {
		UserPreferencesEntity entity = getOrCreatePreferences(userId);
		AppearancePreferences target = entity.getAppearance();
		target.setTheme(dto.theme());
		target.setEditorTheme(dto.editorTheme());
		target.setUiDensity(dto.uiDensity());
		target.setReducedMotion(dto.reducedMotion());
		entity.setUpdatedAt(dateTimeUtil.nowUtc());
		UserPreferencesEntity saved = preferencesRepository.save(entity);
		prefsCache.put(userId, new CachedPreferences(saved, System.currentTimeMillis()));
		return saved;
	}

	public UserPreferencesEntity updatePrivacyPreferences(String userId, PrivacyPreferencesDto dto) {
		UserPreferencesEntity entity = getOrCreatePreferences(userId);
		PrivacyPreferences target = entity.getPrivacy();
		target.setShowOnlinePresence(dto.showOnlinePresence());
		target.setShowCurrentDocumentInPresence(dto.showCurrentDocumentInPresence());
		target.setShowEmailInMemberDirectory(dto.showEmailInMemberDirectory());
		target.setAllowWorkspaceInvitations(dto.allowWorkspaceInvitations());
		target.setShowActivityInRecentFeed(dto.showActivityInRecentFeed());
		entity.setUpdatedAt(dateTimeUtil.nowUtc());
		UserPreferencesEntity saved = preferencesRepository.save(entity);
		prefsCache.put(userId, new CachedPreferences(saved, System.currentTimeMillis()));
		return saved;
	}

	private record CachedPreferences(UserPreferencesEntity entity, long cachedAtMs) {
	}

	public boolean isInvitationAllowed(String targetUserId) {
		return getPreferencesOrDefaultsReadOnly(targetUserId)
				.getPrivacy()
				.isAllowWorkspaceInvitations();
	}

	public boolean isPresenceVisible(String userId) {
		return getPreferencesOrDefaultsReadOnly(userId)
				.getPrivacy()
				.isShowOnlinePresence();
	}

	public boolean isDocumentVisibleInPresence(String userId) {
		PrivacyPreferences privacy = getPreferencesOrDefaultsReadOnly(userId).getPrivacy();
		return privacy.isShowOnlinePresence() && privacy.isShowCurrentDocumentInPresence();
	}

	public boolean isMemberEmailVisible(String userId) {
		return getPreferencesOrDefaultsReadOnly(userId)
				.getPrivacy()
				.isShowEmailInMemberDirectory();
	}

	public boolean isActivityVisibleInFeed(String userId) {
		return getPreferencesOrDefaultsReadOnly(userId)
				.getPrivacy()
				.isShowActivityInRecentFeed();
	}

	public boolean shouldDeliverNotification(String recipientUserId, NotificationType type) {
		NotificationPreferences prefs = getPreferencesOrDefaultsReadOnly(recipientUserId).getNotifications();
		if (!prefs.isInAppNotificationsEnabled()) {
			return false;
		}
		if (type == null) {
			return true;
		}
		return switch (type) {
			case WORKSPACE_INVITATION_RECEIVED,
					WORKSPACE_INVITATION_ACCEPTED,
					WORKSPACE_INVITATION_REJECTED,
					WORKSPACE_INVITATION_REVOKED -> prefs.isWorkspaceInvitations();
			case WORKSPACE_SHARED,
					WORKSPACE_MEMBER_ADDED,
					WORKSPACE_MEMBER_REMOVED,
					WORKSPACE_MEMBER_ROLE_CHANGED,
					WORKSPACE_MEMBER_LEFT,
					WORKSPACE_DELETED -> prefs.isRoleAndMembershipChanges();
			case CHAT_MESSAGE_RECEIVED -> prefs.isChatMentionsAndMessages();
		};
	}

	private UserPreferencesEntity createDefaultSafely(String userId) {
		Instant now = dateTimeUtil.nowUtc();
		try {
			return preferencesRepository.save(UserPreferencesEntity.createDefault(userId, now));
		} catch (DuplicateKeyException ex) {
			return preferencesRepository.findByUserId(userId)
					.orElseThrow(() -> ex);
		}
	}
}
