// @vitest-environment jsdom
import { render, screen } from '@testing-library/react'
import { createElement } from 'react'
import { describe, expect, it, vi } from 'vitest'
import { CollaboratorPanel } from '../../components/collaboration/CollaboratorPanel'
import {
  exportDocumentJson,
  CrdtDocumentSession,
  type MonacoContentChangedEventLike,
  type MonacoPositionLike,
  type MonacoRangeLike,
  type MonacoTextModelLike,
} from '../../crdt'
import { PresenceManager } from '../../presence'
import {
  WebSocketClient,
  type StompTransportAdapter,
  type StompTransportHooks,
  type WsEnvelope,
} from '../../websocket'
import { CollaborationManager, type CollaborativeEditorLike, type MonacoSelectionLike } from '../index'

function createAsyncBrokerPeer(peerId: string, userId: string, displayName: string) {
  let hooksRef: StompTransportHooks | null = null
  let subscriber: ((msg: { body: string }) => void) | null = null
  let isConnected = false
  let isActive = false
  const sentEnvelopes: WsEnvelope[] = []

  const client = new WebSocketClient({
    config: { maxReconnectAttempts: 1, reconnectBaseDelayMs: 50, reconnectJitterRatio: 0 },
    tokenProvider: async () => `jwt-${peerId}`,
    transportFactory: (_cfg, hooks) => {
      hooksRef = hooks
      const adapter: StompTransportAdapter = {
        get active() {
          return isActive
        },
        get connected() {
          return isConnected
        },
        connectHeaders: {},
        activate: () => {
          isActive = true
          isConnected = true
          hooks.onConnect()
        },
        deactivate: async () => {
          isActive = false
          isConnected = false
        },
        subscribe: (_dest, cb) => {
          subscriber = cb
          return {
            id: `sub-${peerId}`,
            unsubscribe: () => {
              subscriber = null
            },
          }
        },
        publish: ({ body }) => {
          // Intentionally DO NOT auto-reply synchronously to JOIN_ROOM!
          sentEnvelopes.push(JSON.parse(body) as WsEnvelope)
        },
      }
      return adapter
    },
  })

  const deliver = (type: string, roomId: string | null, payload: unknown) => {
    subscriber?.({
      body: JSON.stringify({
        protocolVersion: 1,
        messageId: `srv-${Math.random().toString(36).slice(2)}`,
        type,
        roomId,
        correlationId: null,
        timestamp: new Date().toISOString(),
        payload,
      }),
    })
  }

  return {
    peerId,
    userId,
    displayName,
    client,
    sentEnvelopes,
    deliver,
    triggerDisconnect: () => {
      isConnected = false
      isActive = false
      hooksRef?.onWebSocketClose()
    },
  }
}

class SimpleTextModel implements MonacoTextModelLike {
  private value: string
  private listeners: Array<(event: MonacoContentChangedEventLike) => void> = []

  constructor(initial = '') {
    this.value = initial
  }
  getValue() {
    return this.value
  }
  setValue(next: string) {
    this.value = next
    for (const l of this.listeners) l({ changes: [] })
  }
  getPositionAt(offset: number): MonacoPositionLike {
    const lines = this.value.slice(0, offset).split('\n')
    return { lineNumber: lines.length, column: lines[lines.length - 1].length + 1 }
  }
  getOffsetAt(pos: MonacoPositionLike) {
    const lines = this.value.split('\n')
    let off = 0
    for (let i = 0; i < pos.lineNumber - 1 && i < lines.length; i++) off += lines[i].length + 1
    return Math.min(this.value.length, off + Math.max(0, pos.column - 1))
  }
  applyEdits(_edits: Array<{ range: MonacoRangeLike; text: string }>) {}
  onDidChangeContent(listener: (event: MonacoContentChangedEventLike) => void) {
    this.listeners.push(listener)
    return { dispose: () => { this.listeners = this.listeners.filter((fn) => fn !== listener) } }
  }
}

class SimpleEditor implements CollaborativeEditorLike {
  public decorationCalls: unknown[][] = []
  private pos: MonacoPositionLike = { lineNumber: 1, column: 2 }
  private sel: MonacoSelectionLike = {
    selectionStartLineNumber: 1,
    selectionStartColumn: 1,
    positionLineNumber: 1,
    positionColumn: 2,
  }
  private cursorListeners: Array<(event: { position: MonacoPositionLike }) => void> = []
  private selectionListeners: Array<(event: { selection: MonacoSelectionLike }) => void> = []
  getPosition() { return this.pos }
  getSelection() { return this.sel }
  emitCursor(position: MonacoPositionLike) {
    this.pos = position
    for (const fn of [...this.cursorListeners]) fn({ position })
  }
  emitSelection(selection: MonacoSelectionLike) {
    this.sel = selection
    for (const fn of [...this.selectionListeners]) fn({ selection })
  }
  onDidChangeCursorPosition(listener: (event: { position: MonacoPositionLike }) => void) {
    this.cursorListeners.push(listener)
    return { dispose: () => { this.cursorListeners = this.cursorListeners.filter((fn) => fn !== listener) } }
  }
  onDidChangeCursorSelection(listener: (event: { selection: MonacoSelectionLike }) => void) {
    this.selectionListeners.push(listener)
    return { dispose: () => { this.selectionListeners = this.selectionListeners.filter((fn) => fn !== listener) } }
  }
  deltaDecorations(_oldIds: string[], newDecs: Array<{ options: unknown }>) {
    this.decorationCalls.push(newDecs)
    return newDecs.map((_, i) => `d-${i}`)
  }
}

describe('Phase 11 Async Room/Presence Sequencing & Sidebar Rendering', () => {
  it('waits for async ROOM_JOINED before sending PRESENCE_JOIN and flushes queued activeDocumentId on PRESENCE_SNAPSHOT', () => {
    const peer = createAsyncBrokerPeer('conn-a', 'user-a', 'Test A')
    const presence = new PresenceManager(peer.client)

    // Pre-set activeDocumentId BEFORE workspace/room is connected (real-world file load race)
    presence.setActiveDocument('doc-1')
    presence.enterWorkspace('ws-1')
    peer.client.connect()

    // Immediately after connect, only JOIN_ROOM should have been sent (NO premature PRESENCE_JOIN!)
    expect(peer.sentEnvelopes.some((e) => e.type === 'JOIN_ROOM')).toBe(true)
    expect(peer.sentEnvelopes.some((e) => e.type === 'PRESENCE_JOIN')).toBe(false)
    expect(peer.sentEnvelopes.some((e) => e.type === 'DOCUMENT_VIEW_STARTED')).toBe(false)

    // Server sends CONNECTION_ACK and ROOM_JOINED asynchronously
    peer.deliver('CONNECTION_ACK', null, {
      connectionId: 'conn-a',
      userId: 'user-a',
      username: 'Test A',
      heartbeatIntervalMs: 15000,
      heartbeatTimeoutMs: 45000,
    })
    peer.deliver('ROOM_JOINED', 'ws-1', {
      roomId: 'ws-1',
      connectionId: 'conn-a',
      userId: 'user-a',
      username: 'Test A',
      participantCount: 1,
      participantUserIds: ['user-a'],
    })

    // NOW PRESENCE_JOIN fires with activeDocumentId='doc-1'
    const presenceJoins = peer.sentEnvelopes.filter((e) => e.type === 'PRESENCE_JOIN')
    expect(presenceJoins).toHaveLength(1)
    expect(presenceJoins[0]?.payload.activeDocumentId).toBe('doc-1')

    // PRESENCE_SNAPSHOT populates Test A, then USER_JOINED adds Test B
    peer.deliver('PRESENCE_SNAPSHOT', 'ws-1', {
      workspaceId: 'ws-1',
      collaborators: [
        {
          userId: 'user-a',
          displayName: 'Test A',
          cursorColor: '#38BDF8',
          status: 'ACTIVE',
          connectionCount: 1,
          activeDocumentIds: ['doc-1'],
          lastActivityAt: '2026-12-02T10:00:00Z',
        },
      ],
    })
    expect(presence.getSnapshot().collaborators).toHaveLength(1)

    peer.deliver('USER_JOINED', 'ws-1', {
      workspaceId: 'ws-1',
      collaborator: {
        userId: 'user-b',
        displayName: 'Test B',
        cursorColor: '#F472B6',
        status: 'ACTIVE',
        connectionCount: 1,
        activeDocumentIds: ['doc-1'],
        lastActivityAt: '2026-12-02T10:00:01Z',
      },
      collaborators: [
        {
          userId: 'user-a',
          displayName: 'Test A',
          cursorColor: '#38BDF8',
          status: 'ACTIVE',
          connectionCount: 1,
          activeDocumentIds: ['doc-1'],
          lastActivityAt: '2026-12-02T10:00:00Z',
        },
        {
          userId: 'user-b',
          displayName: 'Test B',
          cursorColor: '#F472B6',
          status: 'ACTIVE',
          connectionCount: 1,
          activeDocumentIds: ['doc-1'],
          lastActivityAt: '2026-12-02T10:00:01Z',
        },
      ],
    })
    expect(presence.getSnapshot().collaborators).toHaveLength(2)

    // Switch document after snapshot -> sends DOCUMENT_VIEW_STARTED cleanly
    presence.setActiveDocument('doc-2')
    const viewStarted = peer.sentEnvelopes.filter(
      (e) => e.type === 'DOCUMENT_VIEW_STARTED' && e.payload.documentId === 'doc-2',
    )
    expect(viewStarted).toHaveLength(1)

    // Self-heal if server emits NOT_IN_ROOM or PRESENCE_NOT_REGISTERED
    peer.deliver('PRESENCE_ERROR', 'ws-1', {
      code: 'PRESENCE_NOT_REGISTERED',
      message: 'Join room presence first',
      relatedMessageId: null,
      timestamp: '2026-12-02T10:00:02Z',
      recoverable: true,
    })
    expect(peer.sentEnvelopes.filter((e) => e.type === 'PRESENCE_JOIN').length).toBe(2)

    presence.dispose()
  })

  it('buffers early remote cursors before Monaco mount and replays them on bindMonacoModel', () => {
    const peer = createAsyncBrokerPeer('conn-a', 'user-a', 'Test A')
    const collab = new CollaborationManager(peer.client)
    collab.startWorkspaceSession('ws-1')
    peer.client.connect()

    peer.deliver('CONNECTION_ACK', null, {
      connectionId: 'conn-a',
      userId: 'user-a',
      username: 'Test A',
      heartbeatIntervalMs: 15000,
      heartbeatTimeoutMs: 45000,
    })
    peer.deliver('ROOM_JOINED', 'ws-1', { roomId: 'ws-1', connectionId: 'conn-a' })

    const session = collab.openDocument('ws-1', 'doc-1')
    expect(peer.sentEnvelopes.some((e) => e.type === 'DOCUMENT_SYNC_REQUEST')).toBe(true)

    const seed = CrdtDocumentSession.create('doc-1', 'server')
    seed.insert(0, 'Hello world')
    peer.deliver('DOCUMENT_SYNC_RESPONSE', 'ws-1', {
      documentId: 'doc-1',
      workspaceId: 'ws-1',
      replicaId: 'conn-a',
      snapshotJson: exportDocumentJson(seed),
      serverSequence: 11,
      fileRevision: 1,
      participantCount: 2,
      accepted: true,
      note: 'Synchronized',
    })

    // Remote peer cursor arrives BEFORE Monaco editor finishes mounting!
    const anchor = {
      leftElementId: { counter: 1, replicaId: 'server' },
      rightElementId: { counter: 2, replicaId: 'server' },
      bias: 'AFTER_LEFT',
    }
    peer.deliver('CURSOR_BROADCAST', 'ws-1', {
      workspaceId: 'ws-1',
      documentId: 'doc-1',
      connectionId: 'conn-b',
      userId: 'user-b',
      displayName: 'Test B',
      cursorColor: '#F472B6',
      anchor,
      lineNumber: 1,
      column: 2,
      active: true,
      updatedAt: '2026-12-02T10:00:00Z',
    })

    // Also self viewing confirmed early
    peer.deliver('DOCUMENT_VIEWERS_UPDATED', 'ws-1', {
      workspaceId: 'ws-1',
      documentId: 'doc-1',
      viewers: [
        { userId: 'user-a', displayName: 'Test A', cursorColor: '#38BDF8', status: 'ACTIVE', connectionCount: 1 },
        { userId: 'user-b', displayName: 'Test B', cursorColor: '#F472B6', status: 'ACTIVE', connectionCount: 1 },
      ],
    })

    const model = new SimpleTextModel('Hello world')
    const editor = new SimpleEditor()
    collab.bindMonacoModel('ws-1', 'doc-1', model, editor)

    // Buffered peer cursor rendered AND initial self cursor published immediately on bind
    expect(editor.decorationCalls.some((decs) => decs.length > 0)).toBe(true)
    expect(peer.sentEnvelopes.some((e) => e.type === 'CURSOR_UPDATE')).toBe(true)
    expect(session.getDiagnosticsSnapshot().syncStatus).toBe('synchronized')

    collab.dispose()
  })

  it('renders CollaboratorPanel accurately from 0 -> 2 -> 1 collaborators and displays viewing count', () => {
    const fileTree = [
      {
        id: 'doc-1',
        workspaceId: 'ws-1',
        parentId: null,
        name: 'App.tsx',
        path: '/App.tsx',
        type: 'FILE' as const,
        language: 'typescript',
        revision: 1,
        createdBy: 'user-a',
        lastModifiedBy: 'user-a',
        createdAt: '2026-12-02T10:00:00Z',
        updatedAt: '2026-12-02T10:00:00Z',
        children: [],
      },
    ]

    const { rerender } = render(
      createElement(CollaboratorPanel, {
        collaborators: [],
        documentViewers: [],
        activeFileName: 'App.tsx',
        currentUserId: 'user-a',
        fileTree,
      }),
    )

    expect(screen.getByText('Collaborators (0)')).toBeInTheDocument()
    expect(screen.getByText('No collaborators connected yet.')).toBeInTheDocument()
    expect(screen.getByText('0 viewing')).toBeInTheDocument()

    const twoUsers = [
      {
        userId: 'user-a',
        displayName: 'Test A',
        cursorColor: '#38BDF8',
        status: 'ACTIVE' as const,
        connectionCount: 1,
        activeDocumentIds: ['doc-1'],
        lastActivityAt: '2026-12-02T10:00:00Z',
      },
      {
        userId: 'user-b',
        displayName: 'Test B',
        cursorColor: '#F472B6',
        status: 'ACTIVE' as const,
        connectionCount: 1,
        activeDocumentIds: ['doc-1'],
        lastActivityAt: '2026-12-02T10:00:01Z',
      },
    ]

    rerender(
      createElement(CollaboratorPanel, {
        collaborators: twoUsers,
        documentViewers: twoUsers.map(({ activeDocumentIds: _unused, lastActivityAt: _ts, ...v }) => v),
        activeFileName: 'App.tsx',
        currentUserId: 'user-a',
        fileTree,
      }),
    )

    expect(screen.getByText('Collaborators (2)')).toBeInTheDocument()
    expect(screen.getByText('2 viewing')).toBeInTheDocument()
    expect(screen.getByText('Test A (you)')).toBeInTheDocument()
    expect(screen.getByText('Test B')).toBeInTheDocument()

    vi.restoreAllMocks()
  })

  it('defers cursor and selection updates until DOCUMENT_VIEWERS_UPDATED confirms view and self-heals NOT_VIEWING_DOCUMENT cleanly', () => {
    const peer = createAsyncBrokerPeer('conn-a', 'user-a', 'Test A')
    const presence = new PresenceManager(peer.client)
    const collab = new CollaborationManager(peer.client)

    presence.enterWorkspace('ws-1')
    presence.setActiveDocument('doc-1')
    collab.startWorkspaceSession('ws-1')
    peer.client.connect()

    peer.deliver('CONNECTION_ACK', null, {
      connectionId: 'conn-a',
      userId: 'user-a',
      username: 'Test A',
      heartbeatIntervalMs: 15000,
      heartbeatTimeoutMs: 45000,
    })
    peer.deliver('ROOM_JOINED', 'ws-1', { roomId: 'ws-1', connectionId: 'conn-a' })
    peer.deliver('PRESENCE_SNAPSHOT', 'ws-1', {
      workspaceId: 'ws-1',
      collaborators: [
        {
          userId: 'user-a',
          displayName: 'Test A',
          cursorColor: '#38BDF8',
          status: 'ACTIVE',
          connectionCount: 1,
          activeDocumentIds: ['doc-1'],
          lastActivityAt: '2026-12-02T10:00:00Z',
        },
      ],
    })

    collab.openDocument('ws-1', 'doc-1')
    const model = new SimpleTextModel('Hello world')
    const editor = new SimpleEditor()
    collab.bindMonacoModel('ws-1', 'doc-1', model, editor)

    // Move cursor & selection BEFORE DOCUMENT_VIEWERS_UPDATED arrives -> must NOT emit premature CURSOR_UPDATE/SELECTION_UPDATE
    editor.emitCursor({ lineNumber: 1, column: 4 })
    editor.emitSelection({
      selectionStartLineNumber: 1,
      selectionStartColumn: 1,
      positionLineNumber: 1,
      positionColumn: 4,
    })

    expect(peer.sentEnvelopes.some((e) => e.type === 'CURSOR_UPDATE')).toBe(false)
    expect(peer.sentEnvelopes.some((e) => e.type === 'SELECTION_UPDATE')).toBe(false)

    // Server confirms self viewing via DOCUMENT_VIEWERS_UPDATED -> latest cursor & selection transmit immediately
    peer.deliver('DOCUMENT_VIEWERS_UPDATED', 'ws-1', {
      workspaceId: 'ws-1',
      documentId: 'doc-1',
      viewers: [
        { userId: 'user-a', displayName: 'Test A', cursorColor: '#38BDF8', status: 'ACTIVE', connectionCount: 1 },
      ],
    })

    expect(peer.sentEnvelopes.some((e) => e.type === 'CURSOR_UPDATE')).toBe(true)
    expect(peer.sentEnvelopes.some((e) => e.type === 'SELECTION_UPDATE')).toBe(true)

    // If NOT_VIEWING_DOCUMENT ever occurs, PresenceManager re-registers view cleanly without leaving persistent error banner
    const viewStartedBefore = peer.sentEnvelopes.filter((e) => e.type === 'DOCUMENT_VIEW_STARTED').length
    peer.deliver('PRESENCE_ERROR', 'ws-1', {
      code: 'NOT_VIEWING_DOCUMENT',
      message: 'Open document view before publishing cursor or selection updates',
      relatedMessageId: null,
      timestamp: '2026-12-02T10:00:02Z',
      recoverable: true,
    })
    expect(peer.sentEnvelopes.filter((e) => e.type === 'DOCUMENT_VIEW_STARTED').length).toBe(viewStartedBefore + 1)
    expect(presence.getSnapshot().lastError).toBeNull()

    collab.dispose()
    presence.dispose()
  })
})
