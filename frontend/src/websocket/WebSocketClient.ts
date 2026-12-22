import { Client, type IFrame, type IMessage, type StompSubscription } from '@stomp/stompjs'
import { refreshAccessTokenSingleFlight } from '../services/apiClient'
import { useAuthStore } from '../store/authStore'
import {
  computeReconnectDelayMs,
  DEFAULT_WEBSOCKET_CONFIG,
  type WebSocketRuntimeConfig,
} from './WebSocketConfig'
import { WebSocketEventHub, type EnvelopeListener, type SnapshotListener } from './WebSocketEvents'
import type {
  ConnectionAckPayload,
  ConnectionState,
  RoomEventPayload,
  WebSocketSnapshot,
  WsEnvelope,
  WsErrorPayload,
  WsMessageType,
} from './WebSocketTypes'

export interface StompTransportAdapter {
  active: boolean
  connected: boolean
  connectHeaders: Record<string, string>
  activate(): void
  deactivate(): Promise<void>
  subscribe(destination: string, callback: (message: Pick<IMessage, 'body'>) => void): StompSubscription
  publish(params: { destination: string; body: string }): void
}

export interface StompTransportHooks {
  beforeConnect: (adapter: StompTransportAdapter) => Promise<void>
  onConnect: () => void
  onStompError: (frame: Pick<IFrame, 'headers' | 'body'>) => void
  onWebSocketClose: () => void
  onWebSocketError: () => void
}

export type StompTransportFactory = (
  config: WebSocketRuntimeConfig,
  hooks: StompTransportHooks,
) => StompTransportAdapter

function createDefaultStompTransport(
  config: WebSocketRuntimeConfig,
  hooks: StompTransportHooks,
): StompTransportAdapter {
  const client = new Client({
    brokerURL: config.url,
    reconnectDelay: 0,
    heartbeatIncoming: config.heartbeatIntervalMs,
    heartbeatOutgoing: config.heartbeatIntervalMs,
    beforeConnect: async () => {
      await hooks.beforeConnect(adapter)
    },
    onConnect: () => {
      hooks.onConnect()
    },
    onStompError: (frame) => {
      hooks.onStompError(frame)
    },
    onWebSocketClose: () => {
      hooks.onWebSocketClose()
    },
    onWebSocketError: () => {
      hooks.onWebSocketError()
    },
  })

  const adapter: StompTransportAdapter = {
    get active() {
      return client.active
    },
    get connected() {
      return client.connected
    },
    get connectHeaders() {
      return client.connectHeaders as Record<string, string>
    },
    set connectHeaders(headers: Record<string, string>) {
      client.connectHeaders = headers
    },
    activate: () => client.activate(),
    deactivate: () => client.deactivate(),
    subscribe: (destination, callback) => client.subscribe(destination, callback),
    publish: (params) => client.publish(params),
  }
  return adapter
}

function generateMessageId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID()
  }
  return `ws-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
}

/**
 * Reusable Phase 9 WebSocket client managing authenticated connections,
 * typed envelope dispatch, room rejoining, heartbeat health, and jittered backoff reconnects.
 */
export class WebSocketClient {
  private readonly config: WebSocketRuntimeConfig
  private readonly tokenProvider: () => Promise<string | null>
  private readonly transportFactory: StompTransportFactory
  private readonly randomFn: () => number
  private readonly hub = new WebSocketEventHub()

  private transport: StompTransportAdapter | null = null
  private controlSubscription: StompSubscription | null = null
  private readonly topicSubscriptions = new Map<
    string,
    {
      callbacks: Set<(body: string) => void>
      stompSub: StompSubscription | null
    }
  >()
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null
  private heartbeatTimer: ReturnType<typeof setInterval> | null = null

  private intentionallyClosed = false
  private connectionState: ConnectionState = 'DISCONNECTED'
  private connectionId: string | null = null
  private userId: string | null = null
  private username: string | null = null
  private readonly joinedRooms = new Set<string>()
  private readonly intendedRooms = new Set<string>()
  private lastError: WsErrorPayload | null = null
  private reconnectAttempt = 0
  private lastHeartbeatAt: string | null = null
  private lastActivityEpochMs = 0
  private cachedSnapshot: WebSocketSnapshot = {
    connectionState: 'DISCONNECTED',
    connectionId: null,
    userId: null,
    username: null,
    joinedRooms: [],
    intendedRooms: [],
    lastError: null,
    reconnectAttempt: 0,
    lastHeartbeatAt: null,
  }

  constructor(options: {
    config?: Partial<WebSocketRuntimeConfig>
    tokenProvider?: () => Promise<string | null>
    transportFactory?: StompTransportFactory
    randomFn?: () => number
  } = {}) {
    this.config = { ...DEFAULT_WEBSOCKET_CONFIG, ...(options.config ?? {}) }
    this.tokenProvider =
      options.tokenProvider ??
      (async () => {
        const existing = useAuthStore.getState().accessToken
        if (existing) {
          return existing
        }
        return refreshAccessTokenSingleFlight()
      })
    this.transportFactory = options.transportFactory ?? createDefaultStompTransport
    this.randomFn = options.randomFn ?? Math.random
  }

  public getSnapshot(): WebSocketSnapshot {
    return this.cachedSnapshot
  }

  private buildSnapshot(): WebSocketSnapshot {
    return {
      connectionState: this.connectionState,
      connectionId: this.connectionId,
      userId: this.userId,
      username: this.username,
      joinedRooms: Array.from(this.joinedRooms),
      intendedRooms: Array.from(this.intendedRooms),
      lastError: this.lastError,
      reconnectAttempt: this.reconnectAttempt,
      lastHeartbeatAt: this.lastHeartbeatAt,
    }
  }

  public subscribeSnapshot(listener: SnapshotListener): () => void {
    return this.hub.onSnapshot(listener)
  }

  public subscribeMessages(listener: EnvelopeListener): () => void {
    return this.hub.onEnvelope(listener)
  }

  public subscribeMessageType(type: WsMessageType, listener: EnvelopeListener): () => void {
    return this.hub.onMessageType(type, listener)
  }

  public connect(): void {
    if (
      (this.connectionState === 'CONNECTING' || this.connectionState === 'CONNECTED') &&
      this.transport?.active
    ) {
      return
    }
    if (this.transport) {
      const stale = this.transport
      this.transport = null
      try {
        void stale.deactivate()
      } catch {
        // Ignore stale transport teardown error
      }
    }
    this.clearReconnectTimer()
    this.intentionallyClosed = false
    this.reconnectAttempt = 0
    this.lastError = null
    this.setConnectionState('CONNECTING')
    this.activateTransport()
  }

  public disconnect(): void {
    this.intentionallyClosed = true
    this.clearReconnectTimer()
    this.stopHeartbeatMonitor()
    this.intendedRooms.clear()
    this.joinedRooms.clear()
    this.connectionId = null

    const currentTransport = this.transport
    const wasConnected = Boolean(currentTransport?.connected)
    if (this.controlSubscription) {
      if (wasConnected) {
        try {
          this.controlSubscription.unsubscribe()
        } catch {
          // Ignore teardown unsubscribe failures
        }
      }
      this.controlSubscription = null
    }

    for (const entry of this.topicSubscriptions.values()) {
      if (entry.stompSub) {
        if (wasConnected) {
          try {
            entry.stompSub.unsubscribe()
          } catch {
            // Ignore teardown unsubscribe failures
          }
        }
        entry.stompSub = null
      }
    }

    this.transport = null
    this.setConnectionState('DISCONNECTED')
    if (currentTransport) {
      try {
        void currentTransport.deactivate()
      } catch {
        // Ignore teardown deactivation failures on closed sockets
      }
    }
  }

  public joinRoom(roomId: string): boolean {
    const trimmed = roomId.trim()
    if (!trimmed) {
      return false
    }
    this.intendedRooms.add(trimmed)
    this.emitSnapshot()
    return this.sendEnvelope('JOIN_ROOM', trimmed, { roomId: trimmed })
  }

  public leaveRoom(roomId: string): boolean {
    const trimmed = roomId.trim()
    this.intendedRooms.delete(trimmed)
    this.joinedRooms.delete(trimmed)
    this.emitSnapshot()
    return this.sendEnvelope('LEAVE_ROOM', trimmed, { roomId: trimmed })
  }

  public sendRoomMessage(roomId: string, content: string, metadata: Record<string, unknown> = {}): boolean {
    return this.sendEnvelope('CLIENT_MESSAGE', roomId, { content, metadata })
  }

  public sendPing(): boolean {
    return this.sendEnvelope('PING', null, {
      clientTimestampEpochMs: Date.now(),
      serverTimestampEpochMs: null,
    })
  }

  public sendEnvelope<TPayload extends Record<string, unknown>>(
    type: WsMessageType,
    roomId: string | null,
    payload: TPayload,
    correlationId: string | null = null,
  ): boolean {
    if (!this.transport?.connected) {
      return false
    }
    const envelope: WsEnvelope<TPayload> = {
      protocolVersion: this.config.protocolVersion,
      messageId: generateMessageId(),
      type,
      roomId,
      correlationId,
      timestamp: new Date().toISOString(),
      payload,
    }
    this.transport.publish({
      destination: this.config.appDestination,
      body: JSON.stringify(envelope),
    })
    return true
  }

  public publishToDestination(destination: string, body: string): boolean {
    if (!this.transport?.connected) {
      return false
    }
    this.transport.publish({ destination, body })
    return true
  }

  public subscribeTopic(
    destination: string,
    callback: (body: string) => void,
  ): () => void {
    let entry = this.topicSubscriptions.get(destination)
    if (!entry) {
      entry = { callbacks: new Set(), stompSub: null }
      this.topicSubscriptions.set(destination, entry)
    }
    entry.callbacks.add(callback)

    if (this.transport?.connected && !entry.stompSub) {
      entry.stompSub = this.transport.subscribe(destination, (frame) => {
        const current = this.topicSubscriptions.get(destination)
        if (!current) return
        for (const cb of current.callbacks) {
          cb(frame.body)
        }
      })
    }

    return () => {
      const current = this.topicSubscriptions.get(destination)
      if (!current) return
      current.callbacks.delete(callback)
      if (current.callbacks.size === 0) {
        if (current.stompSub) {
          try {
            current.stompSub.unsubscribe()
          } catch {
            // Ignore unsubscribe failures
          }
        }
        this.topicSubscriptions.delete(destination)
      }
    }
  }

  private activateTransport(): void {
    if (this.intentionallyClosed) {
      return
    }

    const nextTransport = this.transportFactory(this.config, {
      beforeConnect: async (adapter) => {
        const token = await this.tokenProvider()
        if (!token) {
          this.lastError = {
            code: 'AUTHENTICATION_FAILED',
            message: 'Missing active authentication token for WebSocket connection',
            relatedMessageId: null,
            timestamp: new Date().toISOString(),
            recoverable: true,
          }
          if (this.transport === nextTransport) {
            this.transport = null
          }
          this.stopHeartbeatMonitor()
          this.clearReconnectTimer()
          this.intentionallyClosed = true
          this.setConnectionState('FAILED')
          throw new Error('Missing authentication token')
        }
        adapter.connectHeaders = { Authorization: `Bearer ${token}` }
      },
      onConnect: () => {
        this.handleConnected(nextTransport)
      },
      onStompError: (frame) => {
        if (this.transport !== nextTransport) {
          return
        }
        const message =
          frame.headers?.message || 'WebSocket authentication or protocol failure'
        const isAuthFailure =
          message.toLowerCase().includes('token') ||
          message.toLowerCase().includes('access') ||
          message.toLowerCase().includes('denied') ||
          message.toLowerCase().includes('unauthorized')

        this.lastError = {
          code: isAuthFailure ? 'AUTHENTICATION_FAILED' : 'STOMP_PROTOCOL_ERROR',
          message,
          relatedMessageId: null,
          timestamp: new Date().toISOString(),
          recoverable: !isAuthFailure,
        }
        if (isAuthFailure) {
          this.stopHeartbeatMonitor()
          this.clearReconnectTimer()
          this.intentionallyClosed = true
          this.transport = null
          this.setConnectionState('FAILED')
          try {
            void nextTransport.deactivate()
          } catch {
            // Ignore teardown errors
          }
          return
        }
        this.emitSnapshot()
      },
      onWebSocketClose: () => {
        this.handleTransportClosed(nextTransport)
      },
      onWebSocketError: () => {
        if (!this.intentionallyClosed && this.reconnectAttempt >= this.config.maxReconnectAttempts) {
          this.lastError = {
            code: 'TRANSPORT_ERROR',
            message: 'Unable to reach Sync Engine WebSocket endpoint',
            relatedMessageId: null,
            timestamp: new Date().toISOString(),
            recoverable: false,
          }
          this.setConnectionState('FAILED')
        }
      },
    })

    this.transport = nextTransport
    nextTransport.activate()
  }

  private handleConnected(transport: StompTransportAdapter): void {
    if (this.intentionallyClosed || this.transport !== transport) {
      void transport.deactivate()
      return
    }

    this.reconnectAttempt = 0
    this.lastError = null
    this.lastActivityEpochMs = Date.now()
    this.lastHeartbeatAt = new Date(this.lastActivityEpochMs).toISOString()

    if (this.controlSubscription) {
      try {
        this.controlSubscription.unsubscribe()
      } catch {
        // Ignore stale subscription cleanup
      }
    }

    this.controlSubscription = transport.subscribe(
      this.config.userQueueDestination,
      (rawFrame) => this.handleIncomingFrame(rawFrame.body),
    )

    for (const [destination, entry] of this.topicSubscriptions.entries()) {
      if (entry.stompSub) {
        try {
          entry.stompSub.unsubscribe()
        } catch {
          // Ignore stale topic subscription cleanup
        }
        entry.stompSub = null
      }
      if (entry.callbacks.size > 0) {
        entry.stompSub = transport.subscribe(destination, (rawFrame) => {
          const current = this.topicSubscriptions.get(destination)
          if (!current) return
          for (const cb of current.callbacks) {
            cb(rawFrame.body)
          }
        })
      }
    }

    this.connectionState = 'CONNECTED'
    this.startHeartbeatMonitor()

    // Explicit CONNECTED signal guarantees deterministic CONNECTION_ACK and room rejoin after reconnect
    this.sendEnvelope('CONNECTED', null, {})
    for (const roomId of this.intendedRooms) {
      this.sendEnvelope('JOIN_ROOM', roomId, { roomId })
    }
    this.emitSnapshot()
  }

  private handleIncomingFrame(rawBody: string): void {
    let envelope: WsEnvelope
    try {
      envelope = JSON.parse(rawBody) as WsEnvelope
    } catch {
      this.lastError = {
        code: 'INVALID_SERVER_MESSAGE',
        message: 'Received malformed WebSocket message payload',
        relatedMessageId: null,
        timestamp: new Date().toISOString(),
        recoverable: true,
      }
      this.emitSnapshot()
      return
    }

    const nowMs = Date.now()
    this.lastActivityEpochMs = nowMs
    this.lastHeartbeatAt = new Date(nowMs).toISOString()

    switch (envelope.type) {
      case 'CONNECTION_ACK': {
        const ack = envelope.payload as unknown as ConnectionAckPayload
        this.connectionId = ack.connectionId
        this.userId = ack.userId
        this.username = ack.username
        this.emitSnapshot()
        break
      }
      case 'ROOM_JOINED': {
        const roomPayload = envelope.payload as unknown as RoomEventPayload
        if (roomPayload?.roomId) {
          this.joinedRooms.add(roomPayload.roomId)
          this.emitSnapshot()
        }
        break
      }
      case 'ROOM_LEFT': {
        const roomPayload = envelope.payload as unknown as RoomEventPayload
        if (roomPayload?.roomId && roomPayload.connectionId === this.connectionId) {
          this.joinedRooms.delete(roomPayload.roomId)
          this.emitSnapshot()
        }
        break
      }
      case 'ROOM_ERROR':
      case 'CONNECTION_ERROR': {
        this.lastError = envelope.payload as unknown as WsErrorPayload
        this.emitSnapshot()
        break
      }
      case 'PING': {
        this.sendEnvelope(
          'PONG',
          envelope.roomId,
          { clientTimestampEpochMs: nowMs, serverTimestampEpochMs: null },
          envelope.messageId,
        )
        break
      }
      case 'PONG': {
        this.emitSnapshot()
        break
      }
      default:
        break
    }

    this.hub.emitEnvelope(envelope)
  }

  private handleTransportClosed(closedTransport: StompTransportAdapter): void {
    if (this.transport !== closedTransport) {
      return
    }
    this.stopHeartbeatMonitor()
    this.controlSubscription = null
    for (const entry of this.topicSubscriptions.values()) {
      entry.stompSub = null
    }
    this.joinedRooms.clear()
    this.connectionId = null

    if (this.intentionallyClosed) {
      this.setConnectionState('DISCONNECTED')
      return
    }
    this.scheduleReconnect()
  }

  private scheduleReconnect(): void {
    if (this.intentionallyClosed) {
      return
    }
    if (this.reconnectAttempt >= this.config.maxReconnectAttempts) {
      this.lastError = {
        code: 'RECONNECT_EXHAUSTED',
        message: 'WebSocket connection lost after maximum reconnect attempts',
        relatedMessageId: null,
        timestamp: new Date().toISOString(),
        recoverable: false,
      }
      this.transport = null
      this.setConnectionState('FAILED')
      return
    }

    const delayMs = computeReconnectDelayMs(
      this.reconnectAttempt,
      this.config.reconnectBaseDelayMs,
      this.config.reconnectMaxDelayMs,
      this.config.reconnectJitterRatio,
      this.randomFn,
    )
    this.reconnectAttempt += 1
    this.setConnectionState('RECONNECTING')

    this.clearReconnectTimer()
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null
      if (!this.intentionallyClosed) {
        const staleTransport = this.transport
        this.transport = null
        if (staleTransport) {
          void staleTransport.deactivate().finally(() => {
            if (!this.intentionallyClosed) {
              this.activateTransport()
            }
          })
        } else {
          this.activateTransport()
        }
      }
    }, delayMs)
  }

  private startHeartbeatMonitor(): void {
    this.stopHeartbeatMonitor()
    this.heartbeatTimer = setInterval(() => {
      if (this.connectionState !== 'CONNECTED' || !this.transport?.connected) {
        return
      }
      const idleMs = Date.now() - this.lastActivityEpochMs
      if (idleMs > this.config.heartbeatTimeoutMs) {
        this.lastError = {
          code: 'HEARTBEAT_TIMEOUT',
          message: 'WebSocket heartbeat timed out waiting for server response',
          relatedMessageId: null,
          timestamp: new Date().toISOString(),
          recoverable: true,
        }
        const stale = this.transport
        this.handleTransportClosed(stale)
        void stale.deactivate()
        return
      }
      this.sendPing()
    }, this.config.heartbeatIntervalMs)
  }

  private stopHeartbeatMonitor(): void {
    if (this.heartbeatTimer) {
      clearInterval(this.heartbeatTimer)
      this.heartbeatTimer = null
    }
  }

  private clearReconnectTimer(): void {
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer)
      this.reconnectTimer = null
    }
  }

  private setConnectionState(next: ConnectionState): void {
    this.connectionState = next
    this.emitSnapshot()
  }

  private emitSnapshot(): void {
    this.cachedSnapshot = this.buildSnapshot()
    this.hub.emitSnapshot(this.cachedSnapshot)
  }
}
