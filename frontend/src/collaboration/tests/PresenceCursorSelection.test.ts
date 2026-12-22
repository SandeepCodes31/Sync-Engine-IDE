// @vitest-environment jsdom
import { render, screen } from '@testing-library/react'
import { createElement } from 'react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import * as Y from 'yjs'
import {
  CrdtDocumentSession,
  exportDocumentJson,
  type MonacoContentChangedEventLike,
  type MonacoPositionLike,
  type MonacoRangeLike,
  type MonacoTextModelLike,
} from '../../crdt'
import { PresenceManager, usePresence } from '../../presence'
import {
  WebSocketClient,
  type StompTransportAdapter,
  type StompTransportHooks,
  type WsEnvelope,
} from '../../websocket'
import {
  CollaborationManager,
  CursorManager,
  RemoteCursorRenderer,
  RemoteSelectionRenderer,
  SelectionManager,
  createCursorAnchor,
  resolveCursorAnchor,
  type CollaborativeEditorLike,
  type MonacoSelectionLike,
} from '../index'

class TestModel implements MonacoTextModelLike {
  private value: string
  private listeners: Array<(event: MonacoContentChangedEventLike) => void> = []

  constructor(initial = '') {
    this.value = initial
  }

  public getValue(): string {
    return this.value
  }

  public setValue(nextValue: string): void {
    const oldLen = this.value.length
    this.value = nextValue
    this.emit([{ rangeOffset: 0, rangeLength: oldLen, text: nextValue }])
  }

  public getPositionAt(offset: number): MonacoPositionLike {
    const clamped = Math.max(0, Math.min(offset, this.value.length))
    const lines = this.value.slice(0, clamped).split('\n')
    return {
      lineNumber: lines.length,
      column: lines[lines.length - 1].length + 1,
    }
  }

  public getOffsetAt(pos: MonacoPositionLike): number {
    const lines = this.value.split('\n')
    let offset = 0
    for (let i = 0; i < pos.lineNumber - 1 && i < lines.length; i += 1) {
      offset += lines[i].length + 1
    }
    return Math.min(this.value.length, offset + Math.max(0, pos.column - 1))
  }

  public applyEdits(edits: Array<{ range: MonacoRangeLike; text: string }>): void {
    const changes = edits.map((edit) => {
      const start = this.getOffsetAt({
        lineNumber: edit.range.startLineNumber,
        column: edit.range.startColumn,
      })
      const end = this.getOffsetAt({
        lineNumber: edit.range.endLineNumber,
        column: edit.range.endColumn,
      })
      const rangeLength = end - start
      this.value = this.value.slice(0, start) + edit.text + this.value.slice(end)
      return { rangeOffset: start, rangeLength, text: edit.text }
    })
    this.emit(changes)
  }

  public onDidChangeContent(listener: (event: MonacoContentChangedEventLike) => void) {
    this.listeners.push(listener)
    return {
      dispose: () => {
        this.listeners = this.listeners.filter((fn) => fn !== listener)
      },
    }
  }

  private emit(changes: Array<{ rangeOffset: number; rangeLength: number; text: string }>): void {
    for (const listener of [...this.listeners]) {
      listener({ changes })
    }
  }
}

class TestMonacoEditor implements CollaborativeEditorLike {
  private position: MonacoPositionLike = { lineNumber: 1, column: 1 }
  private selection: MonacoSelectionLike = {
    selectionStartLineNumber: 1,
    selectionStartColumn: 1,
    positionLineNumber: 1,
    positionColumn: 1,
  }
  private cursorListeners: Array<(event: { position: MonacoPositionLike }) => void> = []
  private selectionListeners: Array<(event: { selection: MonacoSelectionLike }) => void> = []
  public appliedDecorationSets: Array<Array<{ range: MonacoRangeLike; options: Record<string, unknown> }>> = []

  public getPosition(): MonacoPositionLike {
    return this.position
  }

  public setCursorPosition(position: MonacoPositionLike): void {
    this.position = position
    for (const fn of [...this.cursorListeners]) {
      fn({ position })
    }
  }

  public getSelection(): MonacoSelectionLike {
    return this.selection
  }

  public setSelectionRange(selection: MonacoSelectionLike): void {
    this.selection = selection
    for (const fn of [...this.selectionListeners]) {
      fn({ selection })
    }
  }

  public onDidChangeCursorPosition(listener: (event: { position: MonacoPositionLike }) => void) {
    this.cursorListeners.push(listener)
    return {
      dispose: () => {
        this.cursorListeners = this.cursorListeners.filter((fn) => fn !== listener)
      },
    }
  }

  public onDidChangeCursorSelection(
    listener: (event: { selection: MonacoSelectionLike }) => void,
  ) {
    this.selectionListeners.push(listener)
    return {
      dispose: () => {
        this.selectionListeners = this.selectionListeners.filter((fn) => fn !== listener)
      },
    }
  }

  public createDecorationsCollection(
    initial: Array<{ range: MonacoRangeLike; options: Record<string, unknown> }> = [],
  ) {
    let current = [...initial]
    this.appliedDecorationSets.push(current)
    return {
      set: (next: Array<{ range: MonacoRangeLike; options: Record<string, unknown> }>) => {
        current = [...next]
        this.appliedDecorationSets.push(current)
        return []
      },
      clear: () => {
        current = []
        this.appliedDecorationSets.push([])
      },
      getCurrent: () => current,
    }
  }

  public getLatestDecorations() {
    return this.appliedDecorationSets[this.appliedDecorationSets.length - 1] ?? []
  }
}

interface SimulatedPeer {
  peerId: string
  userId: string
  displayName: string
  client: WebSocketClient
  hooks: StompTransportHooks
  subscriber: ((msg: { body: string }) => void) | null
  sentEnvelopes: WsEnvelope[]
  setConnected: (connected: boolean) => void
}

function createConnectedTestClient(peerId: string, userId: string, displayName: string): SimulatedPeer {
  let hooksRef: StompTransportHooks | null = null
  let isActive = false
  let isConnected = false
  let subscriber: ((msg: { body: string }) => void) | null = null
  const sentEnvelopes: WsEnvelope[] = []

  const client = new WebSocketClient({
    config: { maxReconnectAttempts: 2, reconnectBaseDelayMs: 50, reconnectJitterRatio: 0 },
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
        subscribe: (dest, callback) => {
          if (dest.startsWith('/user/')) {
            subscriber = callback
          }
          return {
            id: `sub-${peerId}-${dest}`,
            unsubscribe: () => {
              if (dest.startsWith('/user/')) {
                subscriber = null
              }
            },
          }
        },
        publish: ({ body }) => {
          const env = JSON.parse(body) as WsEnvelope
          sentEnvelopes.push(env)
          if (env.type === 'JOIN_ROOM' && env.roomId && subscriber) {
            subscriber({
              body: JSON.stringify({
                messageId: `ack-${sentEnvelopes.length}`,
                type: 'ROOM_JOINED',
                roomId: env.roomId,
                senderId: 'server',
                senderUsername: 'server',
                timestamp: new Date().toISOString(),
                payload: {
                  roomId: env.roomId,
                  connectionId: `conn-${peerId}`,
                  userId,
                  username: displayName,
                  participantCount: 1,
                  participantUserIds: [userId],
                },
              }),
            })
          }
        },
      }
      return adapter
    },
  })

  return {
    peerId,
    userId,
    displayName,
    client,
    get hooks() {
      return hooksRef!
    },
    get subscriber() {
      return subscriber
    },
    sentEnvelopes,
    setConnected: (connected: boolean) => {
      isConnected = connected
      isActive = connected
      if (connected) {
        hooksRef?.onConnect()
      } else {
        hooksRef?.onWebSocketClose()
      }
    },
  }
}

function deliverServerEvent(peer: SimulatedPeer, type: string, roomId: string, payload: unknown): void {
  peer.subscriber?.({
    body: JSON.stringify({
      messageId: `srv-${Math.random().toString(36).slice(2)}`,
      type,
      roomId,
      senderId: 'server',
      senderUsername: 'server',
      timestamp: new Date().toISOString(),
      payload,
    }),
  })
}

afterEach(() => {
  vi.useRealTimers()
})

describe('Phase 11 Presence, Collaborative Cursors & Selections', () => {
  it('manages room presence, multi-tab updates, document viewers, idle transitions, and reconnect rejoin', async () => {
    vi.useFakeTimers()
    const peer = createConnectedTestClient('p1', 'user-a', 'Alice')
    await peer.client.connect()
    const manager = new PresenceManager(peer.client, { idleTimeoutMs: 500 })

    manager.enterWorkspace('ws-1')
    const joinMsg = peer.sentEnvelopes.find((e) => e.type === 'PRESENCE_JOIN')
    expect(joinMsg).toBeDefined()
    expect(joinMsg?.roomId).toBe('ws-1')

    deliverServerEvent(peer, 'PRESENCE_SNAPSHOT', 'ws-1', {
      workspaceId: 'ws-1',
      collaborators: [
        {
          userId: 'user-a',
          displayName: 'Alice',
          cursorColor: '#38BDF8',
          status: 'ACTIVE',
          connectionCount: 1,
          activeDocumentIds: [],
          lastActivityAt: '2026-12-02T10:00:00Z',
        },
      ],
    })
    expect(manager.getSnapshot().collaborators).toHaveLength(1)

    deliverServerEvent(peer, 'USER_JOINED', 'ws-1', {
      workspaceId: 'ws-1',
      collaborator: {
        userId: 'user-b',
        displayName: 'Bob',
        cursorColor: '#F472B6',
        status: 'ACTIVE',
        connectionCount: 2,
        activeDocumentIds: ['doc-1'],
        lastActivityAt: '2026-12-02T10:00:01Z',
      },
      collaborators: [
        {
          userId: 'user-a',
          displayName: 'Alice',
          cursorColor: '#38BDF8',
          status: 'ACTIVE',
          connectionCount: 1,
          activeDocumentIds: [],
          lastActivityAt: '2026-12-02T10:00:00Z',
        },
        {
          userId: 'user-b',
          displayName: 'Bob',
          cursorColor: '#F472B6',
          status: 'ACTIVE',
          connectionCount: 2,
          activeDocumentIds: ['doc-1'],
          lastActivityAt: '2026-12-02T10:00:01Z',
        },
      ],
    })
    expect(manager.getSnapshot().collaborators).toHaveLength(2)

    // Partial multi-tab close keeps Bob online
    deliverServerEvent(peer, 'USER_LEFT', 'ws-1', {
      workspaceId: 'ws-1',
      userId: 'user-b',
      connectionId: 'conn-b-tab1',
      userFullyOfflineInRoom: false,
      collaborators: manager.getSnapshot().collaborators.map((c) =>
        c.userId === 'user-b' ? { ...c, connectionCount: 1 } : c,
      ),
    })
    expect(manager.getSnapshot().collaborators).toHaveLength(2)

    // Document view lifecycle
    manager.setActiveDocument('doc-1')
    expect(peer.sentEnvelopes.some((e) => e.type === 'DOCUMENT_VIEW_STARTED')).toBe(true)

    deliverServerEvent(peer, 'DOCUMENT_VIEWERS_UPDATED', 'ws-1', {
      workspaceId: 'ws-1',
      documentId: 'doc-1',
      viewers: [
        {
          userId: 'user-a',
          displayName: 'Alice',
          cursorColor: '#38BDF8',
          status: 'ACTIVE',
          connectionCount: 1,
        },
        {
          userId: 'user-b',
          displayName: 'Bob',
          cursorColor: '#F472B6',
          status: 'ACTIVE',
          connectionCount: 1,
        },
      ],
    })
    expect(manager.getSnapshot().documentViewers).toHaveLength(2)

    // Idle transition after 500ms, then active recovery
    vi.advanceTimersByTime(550)
    expect(manager.getSnapshot().selfStatus).toBe('IDLE')
    expect(
      peer.sentEnvelopes.some(
        (e) =>
          e.type === 'PRESENCE_ACTIVITY' &&
          (e.payload as { status?: string }).status === 'IDLE',
      ),
    ).toBe(true)

    manager.recordUserActivity()
    expect(manager.getSnapshot().selfStatus).toBe('ACTIVE')

    // Backend distributed communication degraded & recovered notices
    peer.subscriber?.({
      body: JSON.stringify({
        messageId: 'srv-dist-deg',
        type: 'SERVER_MESSAGE',
        roomId: null,
        senderId: 'server',
        senderUsername: 'server',
        timestamp: new Date().toISOString(),
        payload: { category: 'DISTRIBUTED_STATUS', status: 'DEGRADED' },
      }),
    })
    expect(manager.getSnapshot().distributedDegraded).toBe(true)

    peer.subscriber?.({
      body: JSON.stringify({
        messageId: 'srv-dist-up',
        type: 'SERVER_MESSAGE',
        roomId: null,
        senderId: 'server',
        senderUsername: 'server',
        timestamp: new Date().toISOString(),
        payload: { category: 'DISTRIBUTED_STATUS', status: 'UP' },
      }),
    })
    expect(manager.getSnapshot().distributedDegraded).toBe(false)

    // Disconnect clears doc viewers, reconnect automatically sends PRESENCE_JOIN with activeDocumentId
    const preCount = peer.sentEnvelopes.filter((e) => e.type === 'PRESENCE_JOIN').length
    peer.setConnected(false)
    expect(manager.getSnapshot().documentViewers).toHaveLength(0)

    await vi.advanceTimersByTimeAsync(100)
    const rejoined = peer.sentEnvelopes.filter((e) => e.type === 'PRESENCE_JOIN')
    expect(rejoined.length).toBeGreaterThan(preCount)
    expect(
      (rejoined[rejoined.length - 1].payload as { activeDocumentId?: string | null })
        .activeDocumentId,
    ).toBe('doc-1')

    manager.dispose()
    peer.client.disconnect()
  })

  it('throttles cursor updates, suppresses duplicates, renders peer cursors, and survives concurrent CRDT edits', async () => {
    vi.useFakeTimers()
    const peer = createConnectedTestClient('p1', 'user-a', 'Alice')
    await peer.client.connect()
    peer.client.joinRoom('ws-1')

    const session = CrdtDocumentSession.create('doc-1', 'p1')
    const initOps = session.insert(0, 'hello\nworld')
    const model = new TestModel('hello\nworld')
    const editor = new TestMonacoEditor()

    const cursorManager = new CursorManager({
      workspaceId: 'ws-1',
      documentId: 'doc-1',
      rgaDocument: session.document,
      model,
      editor,
      wsClient: peer.client,
      throttleMs: 45,
    })

    // Rapid burst -> leading immediate + trailing coalesced
    editor.setCursorPosition({ lineNumber: 1, column: 2 })
    editor.setCursorPosition({ lineNumber: 1, column: 3 })
    editor.setCursorPosition({ lineNumber: 1, column: 4 })
    expect(peer.sentEnvelopes.filter((e) => e.type === 'CURSOR_UPDATE')).toHaveLength(1)

    vi.advanceTimersByTime(50)
    const sentCursors = peer.sentEnvelopes.filter((e) => e.type === 'CURSOR_UPDATE')
    expect(sentCursors).toHaveLength(2)

    // Duplicate same-position move does not emit extra message
    editor.setCursorPosition({ lineNumber: 1, column: 4 })
    vi.advanceTimersByTime(50)
    expect(peer.sentEnvelopes.filter((e) => e.type === 'CURSOR_UPDATE')).toHaveLength(2)

    // Receive Bob's cursor anchored right after 'h' (index 1, column 2 on line 1)
    const bobAnchor = session.document.createAnchorAtOffset(1, 'AFTER_LEFT')
    deliverServerEvent(peer, 'CURSOR_BROADCAST', 'ws-1', {
      workspaceId: 'ws-1',
      documentId: 'doc-1',
      connectionId: 'conn-bob',
      userId: 'user-b',
      displayName: 'Bob',
      cursorColor: '#F472B6',
      anchor: bobAnchor,
      lineNumber: 1,
      column: 2,
      active: true,
      updatedAt: '2026-12-02T10:01:00Z',
    })

    expect(cursorManager.getRemoteCursorSnapshot()).toHaveLength(1)
    expect(cursorManager.getRemoteCursorSnapshot()[0].position).toEqual({
      lineNumber: 1,
      column: 2,
    })
    expect(editor.getLatestDecorations()).toHaveLength(1)

    // Concurrent remote insert of "XYZ" BEFORE Bob's anchor ("h" -> "XYZh") shifts Bob's cursor to col 5!
    const remotePeerSession = CrdtDocumentSession.create('doc-1', 'remote-r')
    remotePeerSession.applyOperations(initOps)
    const ops = remotePeerSession.insert(0, 'XYZ')
    session.applyOperations(ops)
    model.setValue(session.getVisibleText())
    cursorManager.refreshAfterDocumentMutation()

    expect(cursorManager.getRemoteCursorSnapshot()[0].position).toEqual({
      lineNumber: 1,
      column: 5,
    })

    // User leaves clears cursor & decorations
    deliverServerEvent(peer, 'USER_LEFT', 'ws-1', {
      workspaceId: 'ws-1',
      userId: 'user-b',
      connectionId: 'conn-bob',
      userFullyOfflineInRoom: true,
      collaborators: [],
    })
    expect(cursorManager.getRemoteCursorSnapshot()).toHaveLength(0)
    expect(editor.getLatestDecorations()).toHaveLength(0)

    cursorManager.dispose()
    peer.client.disconnect()
  })

  it('tracks forward, backward, multiline selections across remote edits and clears on collapse', async () => {
    vi.useFakeTimers()
    const peer = createConnectedTestClient('p1', 'user-a', 'Alice')
    await peer.client.connect()
    peer.client.joinRoom('ws-1')

    const session = CrdtDocumentSession.create('doc-1', 'p1')
    const initOps = session.insert(0, 'alpha\nbeta gamma')
    const model = new TestModel('alpha\nbeta gamma')
    const editor = new TestMonacoEditor()

    const selectionManager = new SelectionManager({
      workspaceId: 'ws-1',
      documentId: 'doc-1',
      rgaDocument: session.document,
      model,
      editor,
      wsClient: peer.client,
      throttleMs: 45,
    })

    // Backward selection spanning multiline (line 2 col 5 back to line 1 col 3)
    editor.setSelectionRange({
      selectionStartLineNumber: 2,
      selectionStartColumn: 5,
      positionLineNumber: 1,
      positionColumn: 3,
    })
    const sent = peer.sentEnvelopes.filter((e) => e.type === 'SELECTION_UPDATE')
    expect(sent).toHaveLength(1)
    expect((sent[0].payload as { empty: boolean }).empty).toBe(false)

    // Remote collaborator selects 'beta' on line 2 (offsets 6..10) using start=BEFORE_RIGHT, end=AFTER_LEFT
    const selStartAnchor = session.document.createAnchorAtOffset(6, 'BEFORE_RIGHT')
    const selEndAnchor = session.document.createAnchorAtOffset(10, 'AFTER_LEFT')

    deliverServerEvent(peer, 'SELECTION_BROADCAST', 'ws-1', {
      workspaceId: 'ws-1',
      documentId: 'doc-1',
      connectionId: 'conn-carol',
      userId: 'user-c',
      displayName: 'Carol',
      cursorColor: '#34D399',
      anchor: selStartAnchor,
      head: selEndAnchor,
      empty: false,
      active: true,
      updatedAt: '2026-12-02T10:02:00Z',
    })

    expect(selectionManager.getRemoteSelectionSnapshot()).toHaveLength(1)
    expect(selectionManager.getRemoteSelectionSnapshot()[0].range).toEqual({
      startLineNumber: 2,
      startColumn: 1,
      endLineNumber: 2,
      endColumn: 5,
    })

    // Remote insert of "super " before 'beta' shifts columns!
    const remoteSession = CrdtDocumentSession.create('doc-1', 'remote-r')
    remoteSession.applyOperations(initOps)
    session.applyOperations(remoteSession.insert(6, 'super '))
    model.setValue(session.getVisibleText())
    selectionManager.refreshAfterDocumentMutation()

    expect(selectionManager.getRemoteSelectionSnapshot()[0].range).toEqual({
      startLineNumber: 2,
      startColumn: 7,
      endLineNumber: 2,
      endColumn: 11,
    })

    // Collapsing selection removes decoration cleanly
    deliverServerEvent(peer, 'SELECTION_BROADCAST', 'ws-1', {
      workspaceId: 'ws-1',
      documentId: 'doc-1',
      connectionId: 'conn-carol',
      userId: 'user-c',
      displayName: 'Carol',
      cursorColor: '#34D399',
      anchor: selStartAnchor,
      head: selStartAnchor,
      empty: true,
      active: true,
      updatedAt: '2026-12-02T10:02:05Z',
    })
    expect(selectionManager.getRemoteSelectionSnapshot()).toHaveLength(0)

    selectionManager.dispose()
    peer.client.disconnect()
  })

  it('wires CursorManager and SelectionManager through CollaborationManager.bindMonacoModel and disposes on unbind', async () => {
    const peer = createConnectedTestClient('p1', 'user-a', 'Alice')
    await peer.client.connect()
    deliverServerEvent(peer, 'CONNECTION_ACK', 'ws-1', {
      connectionId: 'conn-p1',
      userId: 'user-a',
      username: 'Alice',
      heartbeatIntervalMs: 15000,
      heartbeatTimeoutMs: 45000,
    })
    const manager = new CollaborationManager(peer.client)
    manager.startWorkspaceSession('ws-1')

    const model = new TestModel('')
    const editor = new TestMonacoEditor()
    manager.openDocument('ws-1', 'doc-1')
    manager.bindMonacoModel('ws-1', 'doc-1', model, editor)

    // Hydrate from server snapshot & confirm active document view
    const serverSession = CrdtDocumentSession.create('doc-1', 'server')
    serverSession.insert(0, 'hello world')
    deliverServerEvent(peer, 'DOCUMENT_SYNC_RESPONSE', 'ws-1', {
      workspaceId: 'ws-1',
      documentId: 'doc-1',
      replicaId: 'conn-p1',
      serverSequence: 1,
      snapshotJson: exportDocumentJson(serverSession),
      note: 'hydrated',
    })
    deliverServerEvent(peer, 'DOCUMENT_VIEWERS_UPDATED', 'ws-1', {
      workspaceId: 'ws-1',
      documentId: 'doc-1',
      viewers: [
        {
          userId: 'user-a',
          displayName: 'Alice',
          cursorColor: '#38BDF8',
          status: 'ACTIVE',
          connectionCount: 1,
        },
      ],
    })
    expect(model.getValue()).toBe('hello world')

    // Local cursor move emits CURSOR_UPDATE
    editor.setCursorPosition({ lineNumber: 1, column: 4 })
    expect(peer.sentEnvelopes.some((e) => e.type === 'CURSOR_UPDATE')).toBe(true)

    // Unbind clears listeners & disposes cleanly
    manager.unbindMonacoModel('ws-1', 'doc-1')
    const beforeCount = peer.sentEnvelopes.filter((e) => e.type === 'CURSOR_UPDATE').length
    editor.setCursorPosition({ lineNumber: 1, column: 8 })
    expect(peer.sentEnvelopes.filter((e) => e.type === 'CURSOR_UPDATE')).toHaveLength(beforeCount)

    manager.dispose()
    peer.client.disconnect()
  })

  it('returns PENDING_ELEMENT instead of unsafe numeric fallback for missing Yjs relative anchors and resolves once Yjs syncs', () => {
    const docA = new Y.Doc()
    const textA = docA.getText('content')
    textA.insert(0, 'hello world')

    const docB = new Y.Doc()
    const textB = docB.getText('content')
    const modelB = new TestModel('')

    // Anchor created after remote text in A before B has received A's Yjs update
    const anchor = createCursorAnchor(
      { ydoc: docA, ytext: textA },
      new TestModel('hello world'),
      { lineNumber: 1, column: 6 },
    )

    const beforeSync = resolveCursorAnchor({ ydoc: docB, ytext: textB }, modelB, anchor)
    expect(beforeSync.status).toBe('PENDING_ELEMENT')

    Y.applyUpdate(docB, Y.encodeStateAsUpdate(docA), 'remote')
    modelB.setValue(textB.toString())
    const afterSync = resolveCursorAnchor({ ydoc: docB, ytext: textB }, modelB, anchor)
    expect(afterSync.status).toBe('RESOLVED')
    expect(afterSync.offset).toBe(5)

    docA.destroy()
    docB.destroy()
  })

  it('prunes stale CSS rules and removes injected style elements cleanly on clear', () => {
    const editor = new TestMonacoEditor()
    const cursorRenderer = new RemoteCursorRenderer(editor)
    const selectionRenderer = new RemoteSelectionRenderer(editor)

    cursorRenderer.render([
      {
        connectionId: 'c1',
        userId: 'u1',
        displayName: 'User One',
        cursorColor: '#38BDF8',
        position: { lineNumber: 1, column: 2 },
      },
    ])
    selectionRenderer.render([
      {
        connectionId: 'c1',
        userId: 'u1',
        displayName: 'User One',
        cursorColor: '#38BDF8',
        range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 },
      },
    ])

    const cursorStyleEl = document.getElementById('sync-engine-remote-cursor-styles')
    const selStyleEl = document.getElementById('sync-engine-remote-selection-styles')
    expect(cursorStyleEl?.textContent).toContain('u1_c1')
    expect(selStyleEl?.textContent).toContain('u1')

    // Prune peer c1 when removed from active render pass
    cursorRenderer.render([])
    selectionRenderer.render([])
    expect(document.getElementById('sync-engine-remote-cursor-styles')).toBeNull()
    expect(document.getElementById('sync-engine-remote-selection-styles')).toBeNull()

    cursorRenderer.clear()
    selectionRenderer.clear()
  })

  it('recreates PresenceManager cleanly and disposes old instance when usePresence clientOverride changes', () => {
    const peer1 = createConnectedTestClient('c1', 'u1', 'One')
    const peer2 = createConnectedTestClient('c2', 'u2', 'Two')
    const seenManagers: PresenceManager[] = []

    function Probe({ wsClient }: { wsClient: WebSocketClient }) {
      const p = usePresence('ws-switch', wsClient)
      seenManagers.push(p.presenceManager)
      return createElement('div', { 'data-testid': 'status' }, p.selfStatus)
    }

    const { rerender, unmount } = render(createElement(Probe, { wsClient: peer1.client }))
    expect(screen.getByTestId('status').textContent).toBe('ACTIVE')
    const firstMgr = seenManagers[0]
    const disposeSpy = vi.spyOn(firstMgr, 'dispose')

    rerender(createElement(Probe, { wsClient: peer2.client }))
    expect(disposeSpy).toHaveBeenCalledTimes(1)
    expect(seenManagers[seenManagers.length - 1]).not.toBe(firstMgr)

    unmount()
    peer1.client.disconnect()
    peer2.client.disconnect()
  })
})
