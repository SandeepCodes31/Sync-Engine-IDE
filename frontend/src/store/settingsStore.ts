import { create } from 'zustand'
import {
  DEFAULT_APPEARANCE_PREFERENCES,
  DEFAULT_EDITOR_PREFERENCES,
  DEFAULT_NOTIFICATION_PREFERENCES,
  DEFAULT_PRIVACY_PREFERENCES,
  DEFAULT_WORKSPACE_PREFERENCES,
  type AppearancePreferences,
  type EditorPreferences,
  type NotificationPreferences,
  type PrivacyPreferences,
  type SettingsBundle,
  type WorkspaceDefaultPreferences,
} from '../types/settings'
import { applyAppearancePreferences } from '../utils/theme'

export interface TerminalPreferences {
  fontSize: number
  cursorStyle: 'block' | 'underline' | 'bar'
  cursorBlink: boolean
}

const TERMINAL_PREFS_STORAGE_KEY = 'sync_engine_ide_terminal_prefs_v1'

export const DEFAULT_TERMINAL_PREFERENCES: TerminalPreferences = {
  fontSize: 13,
  cursorStyle: 'block',
  cursorBlink: true,
}

function loadTerminalPreferences(): TerminalPreferences {
  if (typeof window === 'undefined') return DEFAULT_TERMINAL_PREFERENCES
  try {
    const raw = window.localStorage.getItem(TERMINAL_PREFS_STORAGE_KEY)
    if (!raw) return DEFAULT_TERMINAL_PREFERENCES
    const parsed = JSON.parse(raw) as Partial<TerminalPreferences>
    return {
      fontSize:
        typeof parsed.fontSize === 'number' && parsed.fontSize >= 10 && parsed.fontSize <= 22
          ? parsed.fontSize
          : DEFAULT_TERMINAL_PREFERENCES.fontSize,
      cursorStyle:
        parsed.cursorStyle === 'block' ||
        parsed.cursorStyle === 'underline' ||
        parsed.cursorStyle === 'bar'
          ? parsed.cursorStyle
          : DEFAULT_TERMINAL_PREFERENCES.cursorStyle,
      cursorBlink:
        typeof parsed.cursorBlink === 'boolean'
          ? parsed.cursorBlink
          : DEFAULT_TERMINAL_PREFERENCES.cursorBlink,
    }
  } catch {
    return DEFAULT_TERMINAL_PREFERENCES
  }
}

function persistTerminalPreferences(prefs: TerminalPreferences): void {
  if (typeof window === 'undefined') return
  try {
    window.localStorage.setItem(TERMINAL_PREFS_STORAGE_KEY, JSON.stringify(prefs))
  } catch {
    // Ignore storage failures
  }
}

interface SettingsState {
  bundle: SettingsBundle | null
  resolvedTheme: 'dark' | 'light'
  editor: EditorPreferences
  terminal: TerminalPreferences
  workspace: WorkspaceDefaultPreferences
  notifications: NotificationPreferences
  appearance: AppearancePreferences
  privacy: PrivacyPreferences
  setBundle: (bundle: SettingsBundle, persistThemeCache?: boolean) => void
  setEditor: (editor: EditorPreferences) => void
  setTerminal: (terminal: TerminalPreferences) => void
  setWorkspace: (workspace: WorkspaceDefaultPreferences) => void
  setNotifications: (notifications: NotificationPreferences) => void
  setAppearance: (appearance: AppearancePreferences, persistThemeCache?: boolean) => void
  setPrivacy: (privacy: PrivacyPreferences) => void
  resetToDefaults: () => void
}

export const useSettingsStore = create<SettingsState>((set) => ({
  bundle: null,
  resolvedTheme: 'dark',
  editor: DEFAULT_EDITOR_PREFERENCES,
  terminal: loadTerminalPreferences(),
  workspace: DEFAULT_WORKSPACE_PREFERENCES,
  notifications: DEFAULT_NOTIFICATION_PREFERENCES,
  appearance: DEFAULT_APPEARANCE_PREFERENCES,
  privacy: DEFAULT_PRIVACY_PREFERENCES,

  setBundle: (bundle, persistThemeCache = true) => {
    const resolvedTheme = applyAppearancePreferences(bundle.appearance, {
      persistThemeCache,
    })
    set({
      bundle,
      resolvedTheme,
      editor: bundle.editor,
      workspace: bundle.workspace,
      notifications: bundle.notifications,
      appearance: bundle.appearance,
      privacy: bundle.privacy,
    })
  },

  setEditor: (editor) =>
    set((state) => ({
      editor,
      bundle: state.bundle ? { ...state.bundle, editor } : state.bundle,
    })),

  setTerminal: (terminal) => {
    persistTerminalPreferences(terminal)
    set({ terminal })
  },

  setWorkspace: (workspace) =>
    set((state) => ({
      workspace,
      bundle: state.bundle ? { ...state.bundle, workspace } : state.bundle,
    })),

  setNotifications: (notifications) =>
    set((state) => ({
      notifications,
      bundle: state.bundle ? { ...state.bundle, notifications } : state.bundle,
    })),

  setAppearance: (appearance, persistThemeCache = true) => {
    const resolvedTheme = applyAppearancePreferences(appearance, {
      persistThemeCache,
    })
    set((state) => ({
      appearance,
      resolvedTheme,
      bundle: state.bundle ? { ...state.bundle, appearance } : state.bundle,
    }))
  },

  setPrivacy: (privacy) =>
    set((state) => ({
      privacy,
      bundle: state.bundle ? { ...state.bundle, privacy } : state.bundle,
    })),

  resetToDefaults: () => {
    applyAppearancePreferences(DEFAULT_APPEARANCE_PREFERENCES, {
      persistThemeCache: false,
    })
    set({
      bundle: null,
      resolvedTheme: 'dark',
      editor: DEFAULT_EDITOR_PREFERENCES,
      workspace: DEFAULT_WORKSPACE_PREFERENCES,
      notifications: DEFAULT_NOTIFICATION_PREFERENCES,
      appearance: DEFAULT_APPEARANCE_PREFERENCES,
      privacy: DEFAULT_PRIVACY_PREFERENCES,
    })
  },
}))
