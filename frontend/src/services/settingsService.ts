import type { ApiResponse } from '../types/api'
import type {
  ActiveSessionsList,
  AppearancePreferences,
  ChangePasswordPayload,
  ChangePasswordResponse,
  EditorPreferences,
  NotificationPreferences,
  PrivacyPreferences,
  RevokeOtherSessionsResponse,
  RevokeSessionResult,
  SettingsBundle,
  UpdateProfilePayload,
  WorkspaceDefaultPreferences,
} from '../types/settings'
import { apiRequest } from './apiClient'

export const settingsService = {
  async getSettings(): Promise<SettingsBundle> {
    const result = await apiRequest<ApiResponse<SettingsBundle>>('/settings', {
      method: 'GET',
      authenticated: true,
    })
    return result.data
  },

  async updateProfile(payload: UpdateProfilePayload): Promise<SettingsBundle> {
    const result = await apiRequest<ApiResponse<SettingsBundle>>(
      '/settings/profile',
      {
        method: 'PATCH',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async uploadProfilePhoto(file: File): Promise<SettingsBundle> {
    const formData = new FormData()
    formData.append('file', file)
    const result = await apiRequest<ApiResponse<SettingsBundle>>(
      '/settings/profile/photo',
      {
        method: 'POST',
        body: formData,
        authenticated: true,
      },
    )
    return result.data
  },

  async removeProfilePhoto(): Promise<SettingsBundle> {
    const result = await apiRequest<ApiResponse<SettingsBundle>>(
      '/settings/profile/photo',
      {
        method: 'DELETE',
        authenticated: true,
      },
    )
    return result.data
  },

  async updateEditorPreferences(
    payload: EditorPreferences,
  ): Promise<EditorPreferences> {
    const result = await apiRequest<ApiResponse<EditorPreferences>>(
      '/settings/editor',
      {
        method: 'PATCH',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async updateWorkspaceDefaults(
    payload: WorkspaceDefaultPreferences,
  ): Promise<WorkspaceDefaultPreferences> {
    const result = await apiRequest<ApiResponse<WorkspaceDefaultPreferences>>(
      '/settings/workspace',
      {
        method: 'PATCH',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async updateNotificationPreferences(
    payload: NotificationPreferences,
  ): Promise<NotificationPreferences> {
    const result = await apiRequest<ApiResponse<NotificationPreferences>>(
      '/settings/notifications',
      {
        method: 'PATCH',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async updateAppearancePreferences(
    payload: AppearancePreferences,
  ): Promise<AppearancePreferences> {
    const result = await apiRequest<ApiResponse<AppearancePreferences>>(
      '/settings/appearance',
      {
        method: 'PATCH',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async updatePrivacyPreferences(
    payload: PrivacyPreferences,
  ): Promise<PrivacyPreferences> {
    const result = await apiRequest<ApiResponse<PrivacyPreferences>>(
      '/settings/privacy',
      {
        method: 'PATCH',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async changePassword(
    payload: ChangePasswordPayload,
  ): Promise<ChangePasswordResponse> {
    const result = await apiRequest<ApiResponse<ChangePasswordResponse>>(
      '/settings/change-password',
      {
        method: 'POST',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async listActiveSessions(): Promise<ActiveSessionsList> {
    const result = await apiRequest<ApiResponse<ActiveSessionsList>>(
      '/settings/sessions',
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async revokeSession(sessionId: string): Promise<RevokeSessionResult> {
    const result = await apiRequest<ApiResponse<RevokeSessionResult>>(
      `/settings/sessions/${encodeURIComponent(sessionId)}`,
      {
        method: 'DELETE',
        authenticated: true,
      },
    )
    return result.data
  },

  async revokeOtherSessions(): Promise<RevokeOtherSessionsResponse> {
    const result = await apiRequest<ApiResponse<RevokeOtherSessionsResponse>>(
      '/settings/sessions/revoke-others',
      {
        method: 'POST',
        authenticated: true,
      },
    )
    return result.data
  },
}
