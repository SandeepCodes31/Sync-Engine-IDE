import { defaultOfflineStore, defaultReconnectionMonitor } from '../offline'
import { useAuthStore } from '../store/authStore'
import type { ApiResponse } from '../types/api'
import type { AuthResponseData, BackendErrorResponse } from '../types/auth'
import { buildApiUrl } from './apiConfig'

export class ApiClientError extends Error {
  readonly status: number
  readonly validationErrors?: Record<string, string>

  constructor(
    message: string,
    status: number,
    validationErrors?: Record<string, string>,
  ) {
    super(message)
    this.name = 'ApiClientError'
    this.status = status
    this.validationErrors = validationErrors
  }
}

let inFlightRefresh: Promise<string | null> | null = null

async function parseErrorResponse(response: Response): Promise<ApiClientError> {
  try {
    const body = (await response.json()) as Partial<BackendErrorResponse>
    return new ApiClientError(
      body.message || `Request failed with status ${response.status}`,
      response.status,
      body.validationErrors,
    )
  } catch {
    return new ApiClientError(
      `Request failed with status ${response.status}`,
      response.status,
    )
  }
}

export async function refreshAccessTokenSingleFlight(): Promise<string | null> {
  if (inFlightRefresh) {
    return inFlightRefresh
  }

  inFlightRefresh = (async () => {
    try {
      const response = await fetch(buildApiUrl('/auth/refresh'), {
        method: 'POST',
        credentials: 'include',
        headers: {
          'Content-Type': 'application/json',
          'X-Requested-With': 'XMLHttpRequest',
        },
      })

      if (!response.ok) {
        useAuthStore.getState().clearSession()
        if (defaultOfflineStore.isSupported()) {
          void defaultOfflineStore.clearOfflineSession().catch(() => undefined)
        }
        return null
      }

      const payload = (await response.json()) as ApiResponse<AuthResponseData>
      useAuthStore
        .getState()
        .setSession(payload.data.user, payload.data.accessToken)
      defaultReconnectionMonitor.markBackendReachable()
      return payload.data.accessToken
    } catch {
      defaultReconnectionMonitor.markBackendUnreachable('Unable to reach authentication server')
      if (defaultOfflineStore.isSupported()) {
        try {
          const cachedProfile = await defaultOfflineStore.getOfflineSession()
          if (cachedProfile?.user && cachedProfile.offlineActive) {
            useAuthStore.getState().setOfflineCachedSession(cachedProfile.user)
            return null
          }
        } catch {
          // Fall back cleanly when IndexedDB session lookup fails
        }
      }
      useAuthStore.getState().clearSession()
      return null
    } finally {
      inFlightRefresh = null
    }
  })()

  return inFlightRefresh
}

export interface ApiRequestOptions extends RequestInit {
  authenticated?: boolean
  skipAuthRefresh?: boolean
}

export async function apiRequest<T>(
  path: string,
  options: ApiRequestOptions = {},
): Promise<T> {
  const {
    authenticated = false,
    skipAuthRefresh = false,
    headers: customHeaders,
    ...restInit
  } = options

  const makeHeaders = (tokenOverride?: string | null): HeadersInit => {
    const token =
      tokenOverride !== undefined
        ? tokenOverride
        : useAuthStore.getState().accessToken

    const baseHeaders: Record<string, string> = {}
    if (!(restInit.body instanceof FormData)) {
      baseHeaders['Content-Type'] = 'application/json'
    }

    if (authenticated && token) {
      baseHeaders.Authorization = `Bearer ${token}`
    }

    if (customHeaders) {
      const incoming = new Headers(customHeaders)
      incoming.forEach((value, key) => {
        baseHeaders[key] = value
      })
    }

    return baseHeaders
  }

  let response: Response
  try {
    response = await fetch(buildApiUrl(path), {
      ...restInit,
      credentials: 'include',
      headers: makeHeaders(),
    })
  } catch {
    defaultReconnectionMonitor.markBackendUnreachable('Unable to reach server')
    throw new ApiClientError(
      'Unable to reach the server. Please verify the backend is running.',
      0,
    )
  }

  if (response.status === 401 && authenticated && !skipAuthRefresh) {
    const newAccessToken = await refreshAccessTokenSingleFlight()
    if (newAccessToken) {
      try {
        response = await fetch(buildApiUrl(path), {
          ...restInit,
          credentials: 'include',
          headers: makeHeaders(newAccessToken),
        })
      } catch {
        throw new ApiClientError(
          'Unable to reach the server. Please verify the backend is running.',
          0,
        )
      }
    }
  }

  if (!response.ok) {
    throw await parseErrorResponse(response)
  }

  defaultReconnectionMonitor.markBackendReachable()
  return (await response.json()) as T
}
