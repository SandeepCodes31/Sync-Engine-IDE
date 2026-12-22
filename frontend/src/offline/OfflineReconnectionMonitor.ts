import { buildApiUrl } from '../services/apiConfig'

export type ConnectivityStateListener = (state: {
  browserOnline: boolean
  backendReachable: boolean
  lastCheckedAt: string | null
  lastError: string | null
}) => void

const DEFAULT_BASE_RETRY_MS = 1500
const DEFAULT_MAX_RETRY_MS = 30000
const HEALTH_PROBE_TIMEOUT_MS = 4000

/**
 * Verifies real backend reachability (`/api/v1/system/status`) beyond `navigator.onLine`
 * using a single-flight exponential backoff with jitter so offline recovery never floods
 * the server or prematurely reports Online.
 */
export class OfflineReconnectionMonitor {
  private readonly probeFn: () => Promise<boolean>
  private readonly baseRetryMs: number
  private readonly maxRetryMs: number
  private readonly listeners = new Set<ConnectivityStateListener>()

  private browserOnline: boolean =
    typeof navigator !== 'undefined' && typeof navigator.onLine === 'boolean'
      ? navigator.onLine
      : true
  private backendReachable = true
  private lastCheckedAt: string | null = null
  private lastError: string | null = null
  private retryAttempt = 0
  private retryTimer: ReturnType<typeof setTimeout> | null = null
  private inFlightProbe: Promise<boolean> | null = null
  private started = false

  constructor(options: {
    probeFn?: () => Promise<boolean>
    baseRetryMs?: number
    maxRetryMs?: number
  } = {}) {
    this.baseRetryMs = options.baseRetryMs ?? DEFAULT_BASE_RETRY_MS
    this.maxRetryMs = options.maxRetryMs ?? DEFAULT_MAX_RETRY_MS
    this.probeFn =
      options.probeFn ??
      (async () => {
        const controller = new AbortController()
        const timer = setTimeout(() => controller.abort(), HEALTH_PROBE_TIMEOUT_MS)
        try {
          const response = await fetch(buildApiUrl('/system/status'), {
            method: 'GET',
            cache: 'no-store',
            signal: controller.signal,
          })
          return response.ok
        } catch {
          return false
        } finally {
          clearTimeout(timer)
        }
      })
  }

  public start(): void {
    if (this.started || typeof window === 'undefined') {
      return
    }
    this.started = true
    window.addEventListener('online', this.handleBrowserOnline)
    window.addEventListener('offline', this.handleBrowserOffline)
  }

  public stop(): void {
    if (typeof window !== 'undefined' && this.started) {
      window.removeEventListener('online', this.handleBrowserOnline)
      window.removeEventListener('offline', this.handleBrowserOffline)
    }
    this.started = false
    this.clearRetryTimer()
  }

  public subscribe(listener: ConnectivityStateListener): () => void {
    this.listeners.add(listener)
    return () => {
      this.listeners.delete(listener)
    }
  }

  public getSnapshot() {
    return {
      browserOnline: this.browserOnline,
      backendReachable: this.backendReachable,
      lastCheckedAt: this.lastCheckedAt,
      lastError: this.lastError,
    }
  }

  public markBackendUnreachable(reason = 'Backend server is unreachable'): void {
    this.backendReachable = false
    this.lastError = reason
    this.emit()
    this.scheduleNextProbe()
  }

  public markBackendReachable(): void {
    this.clearRetryTimer()
    this.retryAttempt = 0
    this.backendReachable = true
    this.browserOnline = true
    this.lastError = null
    this.lastCheckedAt = new Date().toISOString()
    this.emit()
  }

  public verifyBackendNow(): Promise<boolean> {
    if (this.inFlightProbe) {
      return this.inFlightProbe
    }
    this.inFlightProbe = (async () => {
      if (typeof navigator !== 'undefined' && navigator.onLine === false) {
        this.browserOnline = false
        this.backendReachable = false
        this.lastCheckedAt = new Date().toISOString()
        this.lastError = 'Browser reports no network connection'
        this.emit()
        return false
      }
      this.browserOnline = true
      const reachable = await this.probeFn()
      this.lastCheckedAt = new Date().toISOString()
      if (reachable) {
        this.clearRetryTimer()
        this.retryAttempt = 0
        this.backendReachable = true
        this.lastError = null
        this.emit()
        return true
      }
      this.backendReachable = false
      this.lastError = 'Waiting for Sync Engine backend to respond'
      this.emit()
      this.scheduleNextProbe()
      return false
    })().finally(() => {
      this.inFlightProbe = null
    })

    return this.inFlightProbe
  }

  private readonly handleBrowserOnline = (): void => {
    this.browserOnline = true
    this.retryAttempt = 0
    this.clearRetryTimer()
    void this.verifyBackendNow()
  }

  private readonly handleBrowserOffline = (): void => {
    this.browserOnline = false
    this.backendReachable = false
    this.lastError = 'Network connection lost'
    this.clearRetryTimer()
    this.emit()
  }

  private scheduleNextProbe(): void {
    if (this.retryTimer || !this.browserOnline) {
      return
    }
    const rawDelay = Math.min(this.maxRetryMs, this.baseRetryMs * 2 ** this.retryAttempt)
    const jitter = rawDelay * (0.2 * (Math.random() * 2 - 1))
    const delayMs = Math.max(500, Math.round(rawDelay + jitter))
    this.retryAttempt = Math.min(this.retryAttempt + 1, 6)

    this.retryTimer = setTimeout(() => {
      this.retryTimer = null
      void this.verifyBackendNow()
    }, delayMs)
  }

  private clearRetryTimer(): void {
    if (this.retryTimer) {
      clearTimeout(this.retryTimer)
      this.retryTimer = null
    }
  }

  private emit(): void {
    const snap = this.getSnapshot()
    for (const listener of this.listeners) {
      listener(snap)
    }
  }
}

export const defaultReconnectionMonitor = new OfflineReconnectionMonitor()
