import { WS_URL } from '../services/apiConfig'

export interface WebSocketRuntimeConfig {
  url: string
  appDestination: string
  userQueueDestination: string
  protocolVersion: number
  reconnectBaseDelayMs: number
  reconnectMaxDelayMs: number
  reconnectJitterRatio: number
  maxReconnectAttempts: number
  heartbeatIntervalMs: number
  heartbeatTimeoutMs: number
}

export const DEFAULT_WEBSOCKET_CONFIG: WebSocketRuntimeConfig = {
  url: WS_URL,
  appDestination: '/app/ws',
  userQueueDestination: '/user/queue/ws',
  protocolVersion: 1,
  reconnectBaseDelayMs: 1000,
  reconnectMaxDelayMs: 30000,
  reconnectJitterRatio: 0.25,
  maxReconnectAttempts: 6,
  heartbeatIntervalMs: 15000,
  heartbeatTimeoutMs: 45000,
}

/**
 * Computes bounded exponential backoff with random jitter so reconnecting tabs
 * do not synchronize into thundering-herd spikes against the backend.
 */
export function computeReconnectDelayMs(
  attempt: number,
  baseDelayMs: number,
  maxDelayMs: number,
  jitterRatio: number,
  randomFn: () => number = Math.random,
): number {
  const exponential = Math.min(maxDelayMs, baseDelayMs * 2 ** Math.max(0, attempt))
  const clampedRatio = Math.max(0, Math.min(0.5, jitterRatio))
  const jitterSpan = exponential * clampedRatio
  const offset = (randomFn() * 2 - 1) * jitterSpan
  return Math.max(100, Math.round(exponential + offset))
}
