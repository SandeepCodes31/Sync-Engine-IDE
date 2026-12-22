import { defaultOfflineStore } from '../offline'
import { useAuthStore } from '../store/authStore'
import { useSettingsStore } from '../store/settingsStore'
import type { ApiResponse } from '../types/api'
import type {
  AuthResponseData,
  AuthUser,
  LoginRequestPayload,
  RegisterRequestPayload,
} from '../types/auth'
import { webSocketManager } from '../websocket'
import { apiRequest, refreshAccessTokenSingleFlight } from './apiClient'

let bootstrapSessionPromise: Promise<void> | null = null

function generateDeviceSuffix(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID().replace(/-/g, '').slice(0, 12)
  }
  return Math.random().toString(36).slice(2, 12)
}

async function persistActiveUserProfile(user: AuthUser): Promise<void> {
  if (!defaultOfflineStore.isSupported()) {
    return
  }
  try {
    const existing = await defaultOfflineStore.getOfflineSession()
    const deviceSuffix =
      existing && existing.user.id === user.id && existing.deviceReplicaSuffix
        ? existing.deviceReplicaSuffix
        : generateDeviceSuffix()
    await defaultOfflineStore.saveOfflineSession({
      key: 'active_profile',
      user: {
        id: user.id,
        username: user.username,
        email: user.email,
        createdAt: user.createdAt,
      },
      deviceReplicaSuffix: deviceSuffix,
      offlineActive: true,
      lastVerifiedAt: new Date().toISOString(),
      schemaVersion: 1,
    })
  } catch {
    // Non-fatal when IndexedDB is restricted in tests/private mode
  }
}

export const authService = {
  async register(payload: RegisterRequestPayload): Promise<AuthUser> {
    const result = await apiRequest<ApiResponse<AuthUser>>('/auth/register', {
      method: 'POST',
      body: JSON.stringify(payload),
      skipAuthRefresh: true,
    })
    return result.data
  },

  async login(payload: LoginRequestPayload): Promise<AuthResponseData> {
    webSocketManager.resetOnAuthChange()
    const result = await apiRequest<ApiResponse<AuthResponseData>>(
      '/auth/login',
      {
        method: 'POST',
        body: JSON.stringify(payload),
        skipAuthRefresh: true,
      },
    )
    useAuthStore.getState().setSession(result.data.user, result.data.accessToken)
    await persistActiveUserProfile(result.data.user)
    return result.data
  },

  async getCurrentUser(): Promise<AuthUser> {
    const result = await apiRequest<ApiResponse<AuthUser>>('/auth/me', {
      method: 'GET',
      authenticated: true,
    })
    await persistActiveUserProfile(result.data)
    return result.data
  },

  async logout(options: { clearPendingLocalData?: boolean } = {}): Promise<void> {
    const currentUserId = useAuthStore.getState().user?.id ?? null
    try {
      await apiRequest<ApiResponse<null>>('/auth/logout', {
        method: 'POST',
        headers: {
          'X-Requested-With': 'XMLHttpRequest',
        },
        skipAuthRefresh: true,
      })
    } catch {
      // Allow local sign-out even while backend is offline
    } finally {
      webSocketManager.resetOnAuthChange()
      useAuthStore.getState().clearSession()
      useSettingsStore.getState().resetToDefaults()
      if (defaultOfflineStore.isSupported()) {
        try {
          if (currentUserId) {
            await defaultOfflineStore.clearAllDataForUser(
              currentUserId,
              Boolean(options.clearPendingLocalData),
            )
          } else {
            await defaultOfflineStore.clearOfflineSession()
          }
        } catch {
          // Non-fatal IndexedDB cleanup failure
        }
      }
    }
  },

  /**
   * Restores an authenticated session on initial app load using the HttpOnly refresh cookie.
   * Guarded as a single-flight promise so React StrictMode double-mounts do not rotate twice.
   */
  initializeSession(): Promise<void> {
    if (bootstrapSessionPromise) {
      return bootstrapSessionPromise
    }

    bootstrapSessionPromise = (async () => {
      const store = useAuthStore.getState()
      if (store.accessToken && store.user) {
        store.setStatus('authenticated')
        await persistActiveUserProfile(store.user)
        return
      }

      const token = await refreshAccessTokenSingleFlight()
      const nextStore = useAuthStore.getState()
      if (token && nextStore.user) {
        await persistActiveUserProfile(nextStore.user)
      } else if (!token && !nextStore.isOfflineSession) {
        useAuthStore.getState().clearSession()
      useSettingsStore.getState().resetToDefaults()
      }
    })().finally(() => {
      bootstrapSessionPromise = null
    })

    return bootstrapSessionPromise
  },
}
