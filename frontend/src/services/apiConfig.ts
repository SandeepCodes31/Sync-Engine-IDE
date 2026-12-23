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
const DEFAULT_VERCEL_PROD_API_BASE_URL = 'https://sync-engine-backend-498c.onrender.com/api/v1'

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

export function normalizeApiBaseUrl(rawUrl: string): string {
  const trimmed = rawUrl.trim().replace(/\/+$/, '')
  if (!trimmed) return '/api/v1'
  if (trimmed.startsWith('http://') || trimmed.startsWith('https://')) {
    try {
      const parsed = new URL(trimmed)
      if (!parsed.pathname || parsed.pathname === '/') {
        return `${parsed.origin}/api/v1`
      }
    } catch {
      return trimmed
    }
  }
  return trimmed
}

export function normalizeWsUrl(rawUrl: string): string {
  const trimmed = rawUrl.trim().replace(/\/+$/, '')
  if (!trimmed) return DEFAULT_DEV_WS_URL
  if (trimmed.startsWith('ws://') || trimmed.startsWith('wss://')) {
    try {
      const parsed = new URL(trimmed)
      if (!parsed.pathname || parsed.pathname === '/') {
        return `${parsed.protocol}//${parsed.host}/ws`
      }
    } catch {
      return trimmed
    }
  }
  return trimmed
}

function isLocalDevServerOrTest(
  mode: string = import.meta.env.MODE,
  loc: Pick<Location, 'hostname' | 'port'> | undefined = typeof window !== 'undefined' ? window.location : undefined,
): boolean {
  if (mode === 'test' || !loc) {
    return true
  }
  const { hostname, port } = loc
  const isLocalHost = hostname === 'localhost' || hostname === '127.0.0.1'
  return isLocalHost && (port === '5173' || port === '5174')
}

export function resolveApiBaseUrl(options?: {
  runtimeApiBaseUrl?: string
  envApiBaseUrl?: string
  mode?: string
  location?: Pick<Location, 'hostname' | 'port'>
}): string {
  const runtimeUrl = options?.runtimeApiBaseUrl ?? getRuntimeConfigValue('API_BASE_URL')
  if (runtimeUrl && runtimeUrl.trim().length > 0) {
    return normalizeApiBaseUrl(runtimeUrl)
  }
  const envUrl =
    options?.envApiBaseUrl ??
    import.meta.env.VITE_API_BASE_URL ??
    import.meta.env.VITE_API_URL
  if (envUrl && envUrl.trim().length > 0) {
    return normalizeApiBaseUrl(envUrl)
  }
  const loc = options?.location ?? (typeof window !== 'undefined' ? window.location : undefined)
  if (isLocalDevServerOrTest(options?.mode ?? import.meta.env.MODE, loc)) {
    return DEFAULT_DEV_API_BASE_URL
  }
  if (loc && (loc.hostname === 'sync-engine-ide.vercel.app' || loc.hostname.endsWith('.vercel.app'))) {
    return DEFAULT_VERCEL_PROD_API_BASE_URL
  }
  return '/api/v1'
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

export function deriveWebSocketUrl(
  apiBaseUrl: string,
  options?: {
    runtimeWsUrl?: string
    envWsUrl?: string
    mode?: string
    location?: Pick<Location, 'hostname' | 'port' | 'protocol' | 'host'>
  },
): string {
  const runtimeWsUrl = options?.runtimeWsUrl ?? getRuntimeConfigValue('WS_URL')
  if (runtimeWsUrl && runtimeWsUrl.trim().length > 0) {
    return normalizeWsUrl(runtimeWsUrl)
  }

  const explicitWsUrl = options?.envWsUrl ?? import.meta.env.VITE_WS_URL
  if (explicitWsUrl && explicitWsUrl.trim().length > 0) {
    return normalizeWsUrl(explicitWsUrl)
  }

  const originBase = apiBaseUrl.replace(/\/api\/v\d+$/, '')
  if (originBase.startsWith('https://')) {
    return `${originBase.replace(/^https:\/\//, 'wss://')}/ws`
  }
  if (originBase.startsWith('http://')) {
    return `${originBase.replace(/^http:\/\//, 'ws://')}/ws`
  }

  const loc = options?.location ?? (typeof window !== 'undefined' ? window.location : undefined)
  if (loc && !isLocalDevServerOrTest(options?.mode ?? import.meta.env.MODE, loc)) {
    const wsProtocol = loc.protocol === 'https:' ? 'wss:' : 'ws:'
    return `${wsProtocol}//${loc.host}/ws`
  }
  return DEFAULT_DEV_WS_URL
}

export const WS_URL = deriveWebSocketUrl(API_BASE_URL)
