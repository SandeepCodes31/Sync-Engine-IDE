declare global {
  interface Window {
    __SYNC_ENGINE_CONFIG__?: {
      API_BASE_URL?: string
      WS_URL?: string
    }
  }
}

const DEFAULT_DEV_API_BASE_URL = 'http://localhost:8080/api/v1'
const DEFAULT_DEV_WS_URL = 'ws://localhost:8080/ws'

function getRuntimeConfigValue(key: 'API_BASE_URL' | 'WS_URL'): string | undefined {
  if (typeof window === 'undefined') {
    return undefined
  }
  const value = window.__SYNC_ENGINE_CONFIG__?.[key]
  if (typeof value !== 'string') {
    return undefined
  }
  const trimmed = value.trim()
  return trimmed.length > 0 ? trimmed : undefined
}

function isLocalDevServerOrTest(): boolean {
  if (import.meta.env.MODE === 'test' || typeof window === 'undefined') {
    return true
  }
  const { hostname, port } = window.location
  const isLocalHost = hostname === 'localhost' || hostname === '127.0.0.1'
  return isLocalHost && (port === '5173' || port === '5174')
}

function resolveApiBaseUrl(): string {
  const runtimeUrl = getRuntimeConfigValue('API_BASE_URL')
  if (runtimeUrl) {
    return runtimeUrl.replace(/\/+$/, '')
  }
  const envUrl = import.meta.env.VITE_API_BASE_URL
  if (envUrl && envUrl.trim().length > 0) {
    return envUrl.trim().replace(/\/+$/, '')
  }
  return isLocalDevServerOrTest() ? DEFAULT_DEV_API_BASE_URL : '/api/v1'
}

export const API_BASE_URL = resolveApiBaseUrl()

export function buildApiUrl(path: string): string {
  const normalizedPath = path.startsWith('/') ? path : `/${path}`
  return `${API_BASE_URL}${normalizedPath}`
}

export function resolveAssetUrl(pathOrUrl: string | null | undefined): string | null {
  if (!pathOrUrl) return null
  const trimmed = pathOrUrl.trim()
  if (!trimmed) return null
  if (
    trimmed.startsWith('http://') ||
    trimmed.startsWith('https://') ||
    trimmed.startsWith('blob:') ||
    trimmed.startsWith('data:')
  ) {
    return trimmed
  }
  if (trimmed.startsWith('/api/v1/')) {
    return buildApiUrl(trimmed.slice('/api/v1'.length))
  }
  return buildApiUrl(trimmed)
}

function deriveWebSocketUrl(apiBaseUrl: string): string {
  const runtimeWsUrl = getRuntimeConfigValue('WS_URL')
  if (runtimeWsUrl) {
    return runtimeWsUrl.replace(/\/+$/, '')
  }

  const explicitWsUrl = import.meta.env.VITE_WS_URL
  if (explicitWsUrl && explicitWsUrl.trim().length > 0) {
    return explicitWsUrl.trim().replace(/\/+$/, '')
  }

  const originBase = apiBaseUrl.replace(/\/api\/v\d+$/, '')
  if (originBase.startsWith('https://')) {
    return `${originBase.replace(/^https:\/\//, 'wss://')}/ws`
  }
  if (originBase.startsWith('http://')) {
    return `${originBase.replace(/^http:\/\//, 'ws://')}/ws`
  }

  if (typeof window !== 'undefined' && !isLocalDevServerOrTest()) {
    const wsProtocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:'
    return `${wsProtocol}//${window.location.host}/ws`
  }
  return DEFAULT_DEV_WS_URL
}

export const WS_URL = deriveWebSocketUrl(API_BASE_URL)
