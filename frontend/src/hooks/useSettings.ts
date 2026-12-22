import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect } from 'react'
import { settingsService } from '../services/settingsService'
import { useAuthStore } from '../store/authStore'
import { useSettingsStore } from '../store/settingsStore'
import {
  isValidSettingsBundle,
  type AppearancePreferences,
  type ChangePasswordPayload,
  type EditorPreferences,
  type NotificationPreferences,
  type PrivacyPreferences,
  type SettingsBundle,
  type UpdateProfilePayload,
  type WorkspaceDefaultPreferences,
} from '../types/settings'
import { applyAppearancePreferences } from '../utils/theme'
import { webSocketManager, type WsEnvelope } from '../websocket'

export const settingsKeys = {
  all: ['settings'] as const,
  bundle: () => [...settingsKeys.all, 'bundle'] as const,
  sessions: () => [...settingsKeys.all, 'sessions'] as const,
}

function syncUserStoreFromProfile(bundle: SettingsBundle): void {
  const auth = useAuthStore.getState()
  if (auth.user && auth.accessToken) {
    auth.setSession(
      {
        ...auth.user,
        displayName: bundle.profile.displayName,
        bio: bundle.profile.bio,
        avatarId: bundle.profile.avatarId,
        profilePhotoUrl: bundle.profile.profilePhotoUrl ?? null,
      },
      auth.accessToken,
    )
  }
}

export function useSettingsQuery(enabled = true) {
  const userId = useAuthStore((s) => s.user?.id ?? null)
  const accessToken = useAuthStore((s) => s.accessToken)
  const isAuthReady = Boolean(userId && accessToken)

  return useQuery({
    queryKey: settingsKeys.bundle(),
    queryFn: () => settingsService.getSettings(),
    enabled: enabled && isAuthReady,
    staleTime: 30_000,
    retry: false,
  })
}

export function useActiveSessionsQuery(enabled = true) {
  const userId = useAuthStore((s) => s.user?.id ?? null)
  const accessToken = useAuthStore((s) => s.accessToken)

  return useQuery({
    queryKey: settingsKeys.sessions(),
    queryFn: () => settingsService.listActiveSessions(),
    enabled: enabled && Boolean(userId && accessToken),
    retry: false,
  })
}

export function useUpdateProfileMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: UpdateProfilePayload) =>
      settingsService.updateProfile(payload),
    onSuccess: (bundle) => {
      useSettingsStore.getState().setBundle(bundle, false)
      syncUserStoreFromProfile(bundle)
      queryClient.setQueryData(settingsKeys.bundle(), bundle)
    },
  })
}

export function useUploadProfilePhotoMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (file: File) => settingsService.uploadProfilePhoto(file),
    onSuccess: (bundle) => {
      useSettingsStore.getState().setBundle(bundle, false)
      syncUserStoreFromProfile(bundle)
      queryClient.setQueryData(settingsKeys.bundle(), bundle)
    },
  })
}

export function useRemoveProfilePhotoMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () => settingsService.removeProfilePhoto(),
    onSuccess: (bundle) => {
      useSettingsStore.getState().setBundle(bundle, false)
      syncUserStoreFromProfile(bundle)
      queryClient.setQueryData(settingsKeys.bundle(), bundle)
    },
  })
}

export function useUpdateEditorPreferencesMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: EditorPreferences) =>
      settingsService.updateEditorPreferences(payload),
    onSuccess: (editor) => {
      useSettingsStore.getState().setEditor(editor)
      queryClient.setQueryData<SettingsBundle | undefined>(
        settingsKeys.bundle(),
        (prev) => (prev ? { ...prev, editor } : prev),
      )
    },
  })
}

export function useUpdateWorkspaceDefaultsMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: WorkspaceDefaultPreferences) =>
      settingsService.updateWorkspaceDefaults(payload),
    onSuccess: (workspace) => {
      useSettingsStore.getState().setWorkspace(workspace)
      queryClient.setQueryData<SettingsBundle | undefined>(
        settingsKeys.bundle(),
        (prev) => (prev ? { ...prev, workspace } : prev),
      )
    },
  })
}

export function useUpdateNotificationPreferencesMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: NotificationPreferences) =>
      settingsService.updateNotificationPreferences(payload),
    onSuccess: (notifications) => {
      useSettingsStore.getState().setNotifications(notifications)
      queryClient.setQueryData<SettingsBundle | undefined>(
        settingsKeys.bundle(),
        (prev) => (prev ? { ...prev, notifications } : prev),
      )
    },
  })
}

export function useUpdateAppearancePreferencesMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: AppearancePreferences) =>
      settingsService.updateAppearancePreferences(payload),
    onSuccess: (appearance) => {
      useSettingsStore.getState().setAppearance(appearance, true)
      queryClient.setQueryData<SettingsBundle | undefined>(
        settingsKeys.bundle(),
        (prev) => (prev ? { ...prev, appearance } : prev),
      )
    },
  })
}

export function useUpdatePrivacyPreferencesMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: PrivacyPreferences) =>
      settingsService.updatePrivacyPreferences(payload),
    onSuccess: (privacy) => {
      useSettingsStore.getState().setPrivacy(privacy)
      queryClient.setQueryData<SettingsBundle | undefined>(
        settingsKeys.bundle(),
        (prev) => (prev ? { ...prev, privacy } : prev),
      )
    },
  })
}

export function useChangePasswordMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: ChangePasswordPayload) =>
      settingsService.changePassword(payload),
    onSuccess: (res) => {
      useAuthStore
        .getState()
        .setSession(res.session.user, res.session.accessToken)
      void queryClient.invalidateQueries({ queryKey: settingsKeys.sessions() })
    },
  })
}

export function useRevokeSessionMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (sessionId: string) =>
      settingsService.revokeSession(sessionId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: settingsKeys.sessions() })
    },
  })
}

export function useRevokeOtherSessionsMutation() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () => settingsService.revokeOtherSessions(),
    onSuccess: (res) => {
      useAuthStore
        .getState()
        .setSession(res.session.user, res.session.accessToken)
      void queryClient.invalidateQueries({ queryKey: settingsKeys.sessions() })
    },
  })
}

/**
 * Hydrates persisted settings into global Zustand store & DOM theme tokens across protected routes,
 * watches OS color-scheme changes when theme='system', and reacts to live USER_SETTINGS_UPDATED
 * / SESSION_REVOKED events across multiple browser tabs.
 */
export function useSettingsBootstrap(): void {
  const queryClient = useQueryClient()
  const userId = useAuthStore((s) => s.user?.id ?? null)
  const accessToken = useAuthStore((s) => s.accessToken)
  const appearance = useSettingsStore((s) => s.appearance)
  const { data } = useSettingsQuery(Boolean(userId && accessToken))

  useEffect(() => {
    if (isValidSettingsBundle(data)) {
      const shouldCacheTheme =
        data.appearance.theme !== 'dark' ||
        data.appearance.uiDensity !== 'comfortable' ||
        data.appearance.reducedMotion
      useSettingsStore.getState().setBundle(data, shouldCacheTheme)
      syncUserStoreFromProfile(data)
    }
  }, [data])

  useEffect(() => {
    if (
      appearance.theme !== 'system' ||
      typeof window === 'undefined' ||
      typeof window.matchMedia !== 'function'
    ) {
      return
    }
    const media = window.matchMedia('(prefers-color-scheme: light)')
    const listener = () => {
      const resolved = applyAppearancePreferences(appearance, {
        persistThemeCache: true,
      })
      useSettingsStore.setState({ resolvedTheme: resolved })
    }
    media.addEventListener('change', listener)
    return () => media.removeEventListener('change', listener)
  }, [appearance])

  useEffect(() => {
    if (!userId || !accessToken) {
      return
    }
    const client = webSocketManager.getClient()
    return client.subscribeMessages((envelope: WsEnvelope) => {
      if (envelope.type === 'USER_SETTINGS_UPDATED') {
        void queryClient.invalidateQueries({ queryKey: settingsKeys.bundle() })
      } else if (envelope.type === 'SESSION_REVOKED') {
        void queryClient.invalidateQueries({ queryKey: settingsKeys.sessions() })
      }
    })
  }, [userId, accessToken, queryClient])
}
