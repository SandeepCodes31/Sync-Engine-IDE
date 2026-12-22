import type { AuthResponseData } from './auth'
import type { WorkspaceRole } from './workspace'

export type SettingsCategory =
  | 'account'
  | 'editor'
  | 'workspace'
  | 'notifications'
  | 'appearance'
  | 'privacy'

export type AvatarPresetId =
  | 'initials'
  | 'sky'
  | 'emerald'
  | 'amber'
  | 'violet'
  | 'rose'
  | 'indigo'
  | 'teal'

export type WordWrapMode = 'off' | 'on' | 'bounded'
export type LineNumbersMode = 'on' | 'off' | 'relative'
export type CursorStyleMode = 'line' | 'block' | 'underline'
export type StarterLanguage =
  | 'typescript'
  | 'javascript'
  | 'java'
  | 'python'
  | 'cpp'
  | 'plaintext'
export type AppThemePreference = 'dark' | 'light' | 'system'
export type EditorThemePreference = 'sync-auto' | 'vs-dark' | 'vs' | 'hc-black'
export type UiDensityPreference = 'comfortable' | 'compact'

export interface AccountProfile {
  id: string
  username: string
  displayName: string
  email: string
  bio: string
  avatarId: AvatarPresetId
  profilePhotoUrl?: string | null
  status: string
  createdAt: string
  updatedAt: string | null
}

export interface UpdateProfilePayload {
  displayName: string
  bio: string
  avatarId?: AvatarPresetId
}

export interface EditorPreferences {
  fontSize: number
  tabSize: 2 | 4
  wordWrap: WordWrapMode
  minimapEnabled: boolean
  lineNumbers: LineNumbersMode
  autoSaveEnabled: boolean
  autoSaveDelayMs: number
  formatOnSave: boolean
  bracketPairColorization: boolean
  cursorStyle: CursorStyleMode
}

export interface WorkspaceDefaultPreferences {
  defaultRoleForInvites: Exclude<WorkspaceRole, 'OWNER'>
  defaultLanguage: StarterLanguage
  defaultStarterFileEnabled: boolean
  confirmBeforeDelete: boolean
  autoOpenLastWorkspace: boolean
}

export interface NotificationPreferences {
  inAppNotificationsEnabled: boolean
  workspaceInvitations: boolean
  roleAndMembershipChanges: boolean
  chatMentionsAndMessages: boolean
  activityFeedEvents: boolean
  browserDesktopNotifications: boolean
  soundEffectsEnabled: boolean
}

export interface AppearancePreferences {
  theme: AppThemePreference
  editorTheme: EditorThemePreference
  uiDensity: UiDensityPreference
  reducedMotion: boolean
}

export interface PrivacyPreferences {
  showOnlinePresence: boolean
  showCurrentDocumentInPresence: boolean
  showEmailInMemberDirectory: boolean
  allowWorkspaceInvitations: boolean
  showActivityInRecentFeed: boolean
}

export interface SettingsBundle {
  profile: AccountProfile
  editor: EditorPreferences
  workspace: WorkspaceDefaultPreferences
  notifications: NotificationPreferences
  appearance: AppearancePreferences
  privacy: PrivacyPreferences
  updatedAt: string | null
}

export interface ChangePasswordPayload {
  currentPassword: string
  newPassword: string
  confirmNewPassword: string
}

export interface ChangePasswordResponse {
  message: string
  session: AuthResponseData
  revokedOtherSessions: number
}

export interface ActiveSession {
  sessionId: string
  deviceSummary: string
  ipAddressMasked: string
  createdAt: string
  lastUsedAt: string
  expiresAt: string
  current: boolean
}

export interface ActiveSessionsList {
  sessions: ActiveSession[]
  totalActive: number
}

export interface RevokeSessionResult {
  revokedSessionId: string
  revokedTokenCount: number
}

export interface RevokeOtherSessionsResponse {
  revokedSessionCount: number
  session: AuthResponseData
}

export const AVATAR_PRESETS: ReadonlyArray<{
  id: AvatarPresetId
  label: string
  swatchClass: string
}> = [
  { id: 'initials', label: 'Slate', swatchClass: 'bg-surface-elevated text-ink border-border-strong' },
  { id: 'sky', label: 'Sky', swatchClass: 'bg-sky-500/20 text-sky-300 border-sky-400/50' },
  { id: 'emerald', label: 'Emerald', swatchClass: 'bg-emerald-500/20 text-emerald-300 border-emerald-400/50' },
  { id: 'amber', label: 'Amber', swatchClass: 'bg-amber-500/20 text-amber-300 border-amber-400/50' },
  { id: 'violet', label: 'Violet', swatchClass: 'bg-violet-500/20 text-violet-300 border-violet-400/50' },
  { id: 'rose', label: 'Rose', swatchClass: 'bg-rose-500/20 text-rose-300 border-rose-400/50' },
  { id: 'indigo', label: 'Indigo', swatchClass: 'bg-indigo-500/20 text-indigo-300 border-indigo-400/50' },
  { id: 'teal', label: 'Teal', swatchClass: 'bg-teal-500/20 text-teal-300 border-teal-400/50' },
]

export const DEFAULT_EDITOR_PREFERENCES: EditorPreferences = {
  fontSize: 13,
  tabSize: 2,
  wordWrap: 'off',
  minimapEnabled: true,
  lineNumbers: 'on',
  autoSaveEnabled: true,
  autoSaveDelayMs: 1400,
  formatOnSave: false,
  bracketPairColorization: true,
  cursorStyle: 'line',
}

export const DEFAULT_WORKSPACE_PREFERENCES: WorkspaceDefaultPreferences = {
  defaultRoleForInvites: 'MEMBER',
  defaultLanguage: 'typescript',
  defaultStarterFileEnabled: false,
  confirmBeforeDelete: true,
  autoOpenLastWorkspace: false,
}

export const DEFAULT_NOTIFICATION_PREFERENCES: NotificationPreferences = {
  inAppNotificationsEnabled: true,
  workspaceInvitations: true,
  roleAndMembershipChanges: true,
  chatMentionsAndMessages: true,
  activityFeedEvents: true,
  browserDesktopNotifications: false,
  soundEffectsEnabled: false,
}

export const DEFAULT_APPEARANCE_PREFERENCES: AppearancePreferences = {
  theme: 'dark',
  editorTheme: 'sync-auto',
  uiDensity: 'comfortable',
  reducedMotion: false,
}

export const DEFAULT_PRIVACY_PREFERENCES: PrivacyPreferences = {
  showOnlinePresence: true,
  showCurrentDocumentInPresence: true,
  showEmailInMemberDirectory: true,
  allowWorkspaceInvitations: true,
  showActivityInRecentFeed: true,
}

export function isValidSettingsBundle(value: unknown): value is SettingsBundle {
  if (!value || typeof value !== 'object') return false
  const candidate = value as Record<string, unknown>
  return (
    Boolean(candidate.profile && typeof candidate.profile === 'object') &&
    Boolean(candidate.editor && typeof candidate.editor === 'object') &&
    Boolean(candidate.workspace && typeof candidate.workspace === 'object') &&
    Boolean(candidate.notifications && typeof candidate.notifications === 'object') &&
    Boolean(candidate.appearance && typeof candidate.appearance === 'object') &&
    Boolean(candidate.privacy && typeof candidate.privacy === 'object')
  )
}
