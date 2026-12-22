import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  computeReconnectDelayMs,
  WebSocketClient,
  webSocketManager,
  type StompTransportAdapter,
  type StompTransportHooks,
  type WsEnvelope,
} from '../index'

interface SentFrame {
  destination: string
  body: string
}

function createMockTransportController() {
  const transports: Array<{
    adapter: StompTransportAdapter
    hooks: StompTransportHooks
    sent: SentFrame[]
    deliver: (envelope: Partial<WsEnvelope> & Pick<WsEnvelope, 'type'>) => void
  }> = []

  const factory = (_config: unknown, hooks: StompTransportHooks) => {
    const sent: SentFrame[] = []
    let subscriber: ((msg: { body: string }) => void) | null = null
    let isActive = false
    let isConnected = false

    const adapter: StompTransportAdapter = {
      get active() {
        return isActive
      },
      get connected() {
        return isConnected
      },
      connectHeaders: {},
      activate() {
        isActive = true
        void hooks.beforeConnect(adapter).then(() => {
          isConnected = true
          hooks.onConnect()
        })
      },
      async deactivate() {
        isActive = false
        isConnected = false
      },
      subscribe(_destination, callback) {
        subscriber = callback
        return {
          id: 'sub-ws-1',
          unsubscribe() {
            subscriber = null
          },
        }
      },
      publish(params) {
        sent.push(params)
      },
    }

    transports.push({
      adapter,
      hooks,
      sent,
      deliver: (partial) => {
        if (!subscriber) return
        const full: WsEnvelope = {
          protocolVersion: 1,
          messageId: partial.messageId ?? 'srv-1',
          type: partial.type,
          roomId: partial.roomId ?? null,
          correlationId: partial.correlationId ?? null,
          timestamp: partial.timestamp ?? new Date().toISOString(),
          payload: partial.payload ?? {},
        }
        subscriber({ body: JSON.stringify(full) })
      },
    })

    return adapter
  }

  return { factory, transports }
}

describe('Phase 9 Frontend WebSocket Client & Manager', () => {
  afterEach(() => {
    vi.useRealTimers()
    webSocketManager.resetForTests()
  })

  it('prevents duplicate clients via singleton manager', () => {
    const first = webSocketManager.getClient()
    const second = webSocketManager.getClient()
    expect(first).toBe(second)
  })

  it('connects with JWT, handles CONNECTION_ACK, room join/leave, messages, and PING/PONG', async () => {
    const mock = createMockTransportController()
    const received: WsEnvelope[] = []

    const client = new WebSocketClient({
      tokenProvider: async () => 'jwt-abc-123',
      transportFactory: mock.factory,
    })
    client.subscribeMessages((env) => received.push(env))

    client.connect()
    expect(client.getSnapshot().connectionState).toBe('CONNECTING')
    await vi.waitFor(() => {
      expect(client.getSnapshot().connectionState).toBe('CONNECTED')
    })

    const t = mock.transports[0]
    expect(t.adapter.connectHeaders.Authorization).toBe('Bearer jwt-abc-123')
    expect(JSON.parse(t.sent[0].body).type).toBe('CONNECTED')

    // CONNECTION_ACK updates connectionId and user identity
    t.deliver({
      type: 'CONNECTION_ACK',
      payload: {
        connectionId: 'conn-1',
        userId: 'user-a',
        username: 'alice',
        heartbeatIntervalMs: 15000,
        heartbeatTimeoutMs: 45000,
      },
    })
    expect(client.getSnapshot().connectionId).toBe('conn-1')
    expect(client.getSnapshot().username).toBe('alice')

    // Join room, confirm ROOM_JOINED, send message, receive ROOM_BROADCAST
    const roomId = '675000000000000000000010'
    expect(client.joinRoom(roomId)).toBe(true)
    t.deliver({
      type: 'ROOM_JOINED',
      roomId,
      payload: {
        roomId,
        connectionId: 'conn-1',
        userId: 'user-a',
        username: 'alice',
        participantCount: 1,
        participantUserIds: ['user-a'],
      },
    })
    expect(client.getSnapshot().joinedRooms).toEqual([roomId])

    expect(client.sendRoomMessage(roomId, 'hello phase 9')).toBe(true)
    const sentChat = JSON.parse(t.sent[t.sent.length - 1].body) as WsEnvelope
    expect(sentChat.type).toBe('CLIENT_MESSAGE')
    expect(sentChat.roomId).toBe(roomId)

    // Server PING triggers automatic PONG reply
    t.deliver({ type: 'PING', messageId: 'srv-ping-1', payload: {} })
    const sentPong = JSON.parse(t.sent[t.sent.length - 1].body) as WsEnvelope
    expect(sentPong.type).toBe('PONG')
    expect(sentPong.correlationId).toBe('srv-ping-1')

    // Leave room removes membership cleanly
    client.leaveRoom(roomId)
    t.deliver({
      type: 'ROOM_LEFT',
      roomId,
      payload: { roomId, connectionId: 'conn-1' },
    })
    expect(client.getSnapshot().joinedRooms).toEqual([])
    expect(received.length).toBeGreaterThanOrEqual(4)

    client.disconnect()
  })

  it('reconnects with backoff, replays intended rooms, and respects intentional disconnect or auth failures', async () => {
    vi.useFakeTimers()
    const mock = createMockTransportController()

    const client = new WebSocketClient({
      config: {
        maxReconnectAttempts: 2,
        reconnectBaseDelayMs: 500,
        reconnectMaxDelayMs: 2000,
        reconnectJitterRatio: 0,
      },
      tokenProvider: async () => 'jwt-reconn',
      transportFactory: mock.factory,
    })

    client.connect()
    await vi.advanceTimersByTimeAsync(0)

    const roomId = '675000000000000000000022'
    client.joinRoom(roomId)
    expect(client.getSnapshot().connectionState).toBe('CONNECTED')

    // Drop transport unexpectedly -> schedules reconnect attempt 1
    mock.transports[0].hooks.onWebSocketClose()
    expect(client.getSnapshot().connectionState).toBe('RECONNECTING')
    expect(client.getSnapshot().reconnectAttempt).toBe(1)

    await vi.advanceTimersByTimeAsync(600)
    await vi.advanceTimersByTimeAsync(0)

    expect(mock.transports).toHaveLength(2)
    expect(client.getSnapshot().connectionState).toBe('CONNECTED')
    // Must automatically send CONNECTED + replay JOIN_ROOM for intended room
    const replayTypes = mock.transports[1].sent.map((frame) => (JSON.parse(frame.body) as WsEnvelope).type)
    expect(replayTypes).toContain('CONNECTED')
    expect(replayTypes).toContain('JOIN_ROOM')

    // Intentional disconnect must NOT trigger reconnect
    client.disconnect()
    mock.transports[1].hooks.onWebSocketClose()
    await vi.advanceTimersByTimeAsync(5000)
    expect(mock.transports).toHaveLength(2)
    expect(client.getSnapshot().connectionState).toBe('DISCONNECTED')

    // Fatal auth STOMP error moves directly to FAILED
    client.connect()
    await vi.advanceTimersByTimeAsync(0)
    mock.transports[2].hooks.onStompError({ headers: { message: 'Invalid or expired WebSocket JWT token' }, body: '' })
    expect(client.getSnapshot().connectionState).toBe('FAILED')
    expect(client.getSnapshot().lastError?.code).toBe('AUTHENTICATION_FAILED')
  })

  it('computes bounded exponential backoff with jitter', () => {
    const low = computeReconnectDelayMs(2, 1000, 30000, 0.25, () => 0)
    const high = computeReconnectDelayMs(2, 1000, 30000, 0.25, () => 1)
    const capped = computeReconnectDelayMs(10, 1000, 15000, 0, () => 0.5)

    expect(low).toBe(3000)
    expect(high).toBe(5000)
    expect(capped).toBe(15000)
  })
})
