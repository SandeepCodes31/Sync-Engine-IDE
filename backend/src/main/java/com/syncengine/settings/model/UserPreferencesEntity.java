package com.syncengine.settings.model;

import com.syncengine.model.WorkspaceRole;
import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Durable per-user preferences stored in MongoDB for Editor, Workspace Defaults,
 * Notifications, Appearance, and Privacy & Security.
 */
@Document(collection = "user_preferences")
public class UserPreferencesEntity {

	@Id
	private String id;

	@Indexed(unique = true)
	private String userId;

	private EditorPreferences editor = new EditorPreferences();
	private WorkspaceDefaultPreferences workspace = new WorkspaceDefaultPreferences();
	private NotificationPreferences notifications = new NotificationPreferences();
	private AppearancePreferences appearance = new AppearancePreferences();
	private PrivacyPreferences privacy = new PrivacyPreferences();

	private Instant createdAt;
	private Instant updatedAt;

	public UserPreferencesEntity() {
	}

	public static UserPreferencesEntity createDefault(String userId, Instant now) {
		UserPreferencesEntity entity = new UserPreferencesEntity();
		entity.setUserId(userId);
		entity.setEditor(new EditorPreferences());
		entity.setWorkspace(new WorkspaceDefaultPreferences());
		entity.setNotifications(new NotificationPreferences());
		entity.setAppearance(new AppearancePreferences());
		entity.setPrivacy(new PrivacyPreferences());
		entity.setCreatedAt(now);
		entity.setUpdatedAt(now);
		return entity;
	}

	public String getId() {
		return id;
	}

	public void setId(String id) {
		this.id = id;
	}

	public String getUserId() {
		return userId;
	}

	public void setUserId(String userId) {
		this.userId = userId;
	}

	public EditorPreferences getEditor() {
		if (editor == null) {
			editor = new EditorPreferences();
		}
		return editor;
	}

	public void setEditor(EditorPreferences editor) {
		this.editor = editor != null ? editor : new EditorPreferences();
	}

	public WorkspaceDefaultPreferences getWorkspace() {
		if (workspace == null) {
			workspace = new WorkspaceDefaultPreferences();
		}
		return workspace;
	}

	public void setWorkspace(WorkspaceDefaultPreferences workspace) {
		this.workspace = workspace != null ? workspace : new WorkspaceDefaultPreferences();
	}

	public NotificationPreferences getNotifications() {
		if (notifications == null) {
			notifications = new NotificationPreferences();
		}
		return notifications;
	}

	public void setNotifications(NotificationPreferences notifications) {
		this.notifications = notifications != null ? notifications : new NotificationPreferences();
	}

	public AppearancePreferences getAppearance() {
		if (appearance == null) {
			appearance = new AppearancePreferences();
		}
		return appearance;
	}

	public void setAppearance(AppearancePreferences appearance) {
		this.appearance = appearance != null ? appearance : new AppearancePreferences();
	}

	public PrivacyPreferences getPrivacy() {
		if (privacy == null) {
			privacy = new PrivacyPreferences();
		}
		return privacy;
	}

	public void setPrivacy(PrivacyPreferences privacy) {
		this.privacy = privacy != null ? privacy : new PrivacyPreferences();
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public void setCreatedAt(Instant createdAt) {
		this.createdAt = createdAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	public void setUpdatedAt(Instant updatedAt) {
		this.updatedAt = updatedAt;
	}

	public static class EditorPreferences {
		private int fontSize = 13;
		private int tabSize = 2;
		private String wordWrap = "off";
		private boolean minimapEnabled = true;
		private String lineNumbers = "on";
		private boolean autoSaveEnabled = true;
		private int autoSaveDelayMs = 1400;
		private boolean formatOnSave = false;
		private boolean bracketPairColorization = true;
		private String cursorStyle = "line";

		public int getFontSize() {
			return fontSize;
		}

		public void setFontSize(int fontSize) {
			this.fontSize = fontSize;
		}

		public int getTabSize() {
			return tabSize;
		}

		public void setTabSize(int tabSize) {
			this.tabSize = tabSize;
		}

		public String getWordWrap() {
			return wordWrap;
		}

		public void setWordWrap(String wordWrap) {
			this.wordWrap = wordWrap;
		}

		public boolean isMinimapEnabled() {
			return minimapEnabled;
		}

		public void setMinimapEnabled(boolean minimapEnabled) {
			this.minimapEnabled = minimapEnabled;
		}

		public String getLineNumbers() {
			return lineNumbers;
		}

		public void setLineNumbers(String lineNumbers) {
			this.lineNumbers = lineNumbers;
		}

		public boolean isAutoSaveEnabled() {
			return autoSaveEnabled;
		}

		public void setAutoSaveEnabled(boolean autoSaveEnabled) {
			this.autoSaveEnabled = autoSaveEnabled;
		}

		public int getAutoSaveDelayMs() {
			return autoSaveDelayMs;
		}

		public void setAutoSaveDelayMs(int autoSaveDelayMs) {
			this.autoSaveDelayMs = autoSaveDelayMs;
		}

		public boolean isFormatOnSave() {
			return formatOnSave;
		}

		public void setFormatOnSave(boolean formatOnSave) {
			this.formatOnSave = formatOnSave;
		}

		public boolean isBracketPairColorization() {
			return bracketPairColorization;
		}

		public void setBracketPairColorization(boolean bracketPairColorization) {
			this.bracketPairColorization = bracketPairColorization;
		}

		public String getCursorStyle() {
			return cursorStyle;
		}

		public void setCursorStyle(String cursorStyle) {
			this.cursorStyle = cursorStyle;
		}
	}

	public static class WorkspaceDefaultPreferences {
		private WorkspaceRole defaultRoleForInvites = WorkspaceRole.MEMBER;
		private String defaultLanguage = "typescript";
		private boolean defaultStarterFileEnabled = false;
		private boolean confirmBeforeDelete = true;
		private boolean autoOpenLastWorkspace = false;

		public WorkspaceRole getDefaultRoleForInvites() {
			return defaultRoleForInvites;
		}

		public void setDefaultRoleForInvites(WorkspaceRole defaultRoleForInvites) {
			this.defaultRoleForInvites = defaultRoleForInvites;
		}

		public String getDefaultLanguage() {
			return defaultLanguage;
		}

		public void setDefaultLanguage(String defaultLanguage) {
			this.defaultLanguage = defaultLanguage;
		}

		public boolean isDefaultStarterFileEnabled() {
			return defaultStarterFileEnabled;
		}

		public void setDefaultStarterFileEnabled(boolean defaultStarterFileEnabled) {
			this.defaultStarterFileEnabled = defaultStarterFileEnabled;
		}

		public boolean isConfirmBeforeDelete() {
			return confirmBeforeDelete;
		}

		public void setConfirmBeforeDelete(boolean confirmBeforeDelete) {
			this.confirmBeforeDelete = confirmBeforeDelete;
		}

		public boolean isAutoOpenLastWorkspace() {
			return autoOpenLastWorkspace;
		}

		public void setAutoOpenLastWorkspace(boolean autoOpenLastWorkspace) {
			this.autoOpenLastWorkspace = autoOpenLastWorkspace;
		}
	}

	public static class NotificationPreferences {
		private boolean inAppNotificationsEnabled = true;
		private boolean workspaceInvitations = true;
		private boolean roleAndMembershipChanges = true;
		private boolean chatMentionsAndMessages = true;
		private boolean activityFeedEvents = true;
		private boolean browserDesktopNotifications = false;
		private boolean soundEffectsEnabled = false;

		public boolean isInAppNotificationsEnabled() {
			return inAppNotificationsEnabled;
		}

		public void setInAppNotificationsEnabled(boolean inAppNotificationsEnabled) {
			this.inAppNotificationsEnabled = inAppNotificationsEnabled;
		}

		public boolean isWorkspaceInvitations() {
			return workspaceInvitations;
		}

		public void setWorkspaceInvitations(boolean workspaceInvitations) {
			this.workspaceInvitations = workspaceInvitations;
		}

		public boolean isRoleAndMembershipChanges() {
			return roleAndMembershipChanges;
		}

		public void setRoleAndMembershipChanges(boolean roleAndMembershipChanges) {
			this.roleAndMembershipChanges = roleAndMembershipChanges;
		}

		public boolean isChatMentionsAndMessages() {
			return chatMentionsAndMessages;
		}

		public void setChatMentionsAndMessages(boolean chatMentionsAndMessages) {
			this.chatMentionsAndMessages = chatMentionsAndMessages;
		}

		public boolean isActivityFeedEvents() {
			return activityFeedEvents;
		}

		public void setActivityFeedEvents(boolean activityFeedEvents) {
			this.activityFeedEvents = activityFeedEvents;
		}

		public boolean isBrowserDesktopNotifications() {
			return browserDesktopNotifications;
		}

		public void setBrowserDesktopNotifications(boolean browserDesktopNotifications) {
			this.browserDesktopNotifications = browserDesktopNotifications;
		}

		public boolean isSoundEffectsEnabled() {
			return soundEffectsEnabled;
		}

		public void setSoundEffectsEnabled(boolean soundEffectsEnabled) {
			this.soundEffectsEnabled = soundEffectsEnabled;
		}
	}

	public static class AppearancePreferences {
		private String theme = "dark";
		private String editorTheme = "sync-auto";
		private String uiDensity = "comfortable";
		private boolean reducedMotion = false;

		public String getTheme() {
			return theme;
		}

		public void setTheme(String theme) {
			this.theme = theme;
		}

		public String getEditorTheme() {
			return editorTheme;
		}

		public void setEditorTheme(String editorTheme) {
			this.editorTheme = editorTheme;
		}

		public String getUiDensity() {
			return uiDensity;
		}

		public void setUiDensity(String uiDensity) {
			this.uiDensity = uiDensity;
		}

		public boolean isReducedMotion() {
			return reducedMotion;
		}

		public void setReducedMotion(boolean reducedMotion) {
			this.reducedMotion = reducedMotion;
		}
	}

	public static class PrivacyPreferences {
		private boolean showOnlinePresence = true;
		private boolean showCurrentDocumentInPresence = true;
		private boolean showEmailInMemberDirectory = true;
		private boolean allowWorkspaceInvitations = true;
		private boolean showActivityInRecentFeed = true;

		public boolean isShowOnlinePresence() {
			return showOnlinePresence;
		}

		public void setShowOnlinePresence(boolean showOnlinePresence) {
			this.showOnlinePresence = showOnlinePresence;
		}

		public boolean isShowCurrentDocumentInPresence() {
			return showCurrentDocumentInPresence;
		}

		public void setShowCurrentDocumentInPresence(boolean showCurrentDocumentInPresence) {
			this.showCurrentDocumentInPresence = showCurrentDocumentInPresence;
		}

		public boolean isShowEmailInMemberDirectory() {
			return showEmailInMemberDirectory;
		}

		public void setShowEmailInMemberDirectory(boolean showEmailInMemberDirectory) {
			this.showEmailInMemberDirectory = showEmailInMemberDirectory;
		}

		public boolean isAllowWorkspaceInvitations() {
			return allowWorkspaceInvitations;
		}

		public void setAllowWorkspaceInvitations(boolean allowWorkspaceInvitations) {
			this.allowWorkspaceInvitations = allowWorkspaceInvitations;
		}

		public boolean isShowActivityInRecentFeed() {
			return showActivityInRecentFeed;
		}

		public void setShowActivityInRecentFeed(boolean showActivityInRecentFeed) {
			this.showActivityInRecentFeed = showActivityInRecentFeed;
		}
	}
}
