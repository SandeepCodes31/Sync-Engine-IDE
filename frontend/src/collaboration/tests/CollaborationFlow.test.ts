import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  exportDocumentJson,
  CrdtDocumentSession,
  type CrdtOperation,
  type MonacoContentChangedEventLike,
  type MonacoPositionLike,
  type MonacoRangeLike,
  type MonacoTextModelLike,
} from '../../crdt'
import {
  WebSocketClient,
  type StompTransportAdapter,
  type StompTransportHooks,
  type WsEnvelope,
} from '../../websocket'
import { CollaborationManager } from '../index'

class SimulatedMonacoModel implements MonacoTextModelLike {
  private value = ''
  private listeners: Array<(event: MonacoContentChangedEventLike) => void> = []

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
    return offset + (pos.column - 1)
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

  public simulateType(rangeOffset: number, rangeLength: number, text: string): void {
    this.value =
      this.value.slice(0, rangeOffset) + text + this.value.slice(rangeOffset + rangeLength)
    this.emit([{ rangeOffset, rangeLength, text }])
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

/**
 * Simulates the Phase 10 authoritative server routing between multiple connected WebSocketClients
 * using an authoritative Phase 8 CrdtDocumentSession per fileId.
 */
class InMemoryServerBroker {
  private readonly serverDocs = new Map<string, CrdtDocumentSession>()
  private readonly peers = new Map<
    string,
    {
      client: WebSocketClient
      hooks: StompTransportHooks
      subscriber: ((msg: { body: string }) => void) | null
      joinedRooms: Set<string>
      openDocs: Set<string>
      seq: number
    }
  >()

  private readonly files: Record<string, string>

  constructor(files: Record<string, string>) {
    this.files = files
  }

  public attachClient(peerId: string): WebSocketClient {
    let hooksRef: StompTransportHooks | null = null
    let isActive = false
    let isConnected = false

    const client = new WebSocketClient({
      config: { maxReconnectAttempts: 3, reconnectBaseDelayMs: 50, reconnectJitterRatio: 0 },
      tokenProvider: async () => `jwt-${peerId}`,
      transportFactory: (_cfg, hooks) => {
        hooksRef = hooks
        const peerRecord = {
          client: client as WebSocketClient,
          hooks,
          subscriber: null as ((msg: { body: string }) => void) | null,
          joinedRooms: new Set<string>(),
          openDocs: new Set<string>(),
          seq: 0,
        }
        this.peers.set(peerId, peerRecord)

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
            peerRecord.joinedRooms.clear()
            peerRecord.openDocs.clear()
          },
          subscribe: (_dest, cb) => {
            peerRecord.subscriber = cb
            return {
              id: `sub-${peerId}`,
              unsubscribe: () => {
                peerRecord.subscriber = null
              },
            }
          },
          publish: ({ body }) => {
            this.handleInbound(peerId, JSON.parse(body) as WsEnvelope)
          },
        }
        return adapter
      },
    })

    // Expose drop helper on test harness via closure return
    void hooksRef
    return client
  }

  public dropConnection(peerId: string): void {
    const peer = this.peers.get(peerId)
    if (!peer) return
    peer.joinedRooms.clear()
    peer.openDocs.clear()
    peer.hooks.onWebSocketClose()
  }

  public getAuthoritativeText(fileId: string): string {
    return this.getOrCreateServerDoc(fileId).getVisibleText()
  }

  private getOrCreateServerDoc(fileId: string): CrdtDocumentSession {
    let doc = this.serverDocs.get(fileId)
    if (!doc) {
      doc = CrdtDocumentSession.create(fileId, `server-${fileId}`)
      const seed = this.files[fileId] ?? ''
      if (seed.length > 0) {
        doc.insert(0, seed)
      }
      this.serverDocs.set(fileId, doc)
    }
    return doc
  }

  private handleInbound(senderId: string, env: WsEnvelope): void {
    const sender = this.peers.get(senderId)
    if (!sender) return

    if (env.type === 'CONNECTED') {
      this.deliver(senderId, {
        protocolVersion: 1,
        messageId: `ack-${senderId}`,
        type: 'CONNECTION_ACK',
        roomId: null,
        correlationId: env.messageId,
        timestamp: new Date().toISOString(),
        payload: {
          connectionId: senderId,
          userId: `user-${senderId}`,
          username: senderId,
          heartbeatIntervalMs: 15000,
          heartbeatTimeoutMs: 45000,
        },
      })
      return
    }

    if (env.type === 'JOIN_ROOM' && env.roomId) {
      sender.joinedRooms.add(env.roomId)
      this.deliver(senderId, {
        protocolVersion: 1,
        messageId: `joined-${senderId}-${env.roomId}`,
        type: 'ROOM_JOINED',
        roomId: env.roomId,
        correlationId: env.messageId,
        timestamp: new Date().toISOString(),
        payload: {
          roomId: env.roomId,
          connectionId: senderId,
          userId: `user-${senderId}`,
          username: senderId,
          participantCount: 1,
          participantUserIds: [`user-${senderId}`],
        },
      })
      return
    }

    if (env.type === 'DOCUMENT_SYNC_REQUEST' && env.roomId) {
      const payload = env.payload as { documentId: string }
      const docKey = `${env.roomId}:${payload.documentId}`
      sender.openDocs.add(docKey)
      const doc = this.getOrCreateServerDoc(payload.documentId)
      this.deliver(senderId, {
        protocolVersion: 1,
        messageId: `sync-${senderId}-${Date.now()}`,
        type: 'DOCUMENT_SYNC_RESPONSE',
        roomId: env.roomId,
        correlationId: env.messageId,
        timestamp: new Date().toISOString(),
        payload: {
          documentId: payload.documentId,
          workspaceId: env.roomId,
          replicaId: senderId,
          snapshotJson: exportDocumentJson(doc),
          serverSequence: doc.getTotalElementCount(),
          fileRevision: 1,
          participantCount: 2,
          accepted: true,
          note: 'Synchronized',
        },
      })
      return
    }

    if (env.type === 'DOCUMENT_LEAVE' && env.roomId) {
      const payload = env.payload as { documentId: string }
      sender.openDocs.delete(`${env.roomId}:${payload.documentId}`)
      return
    }

    if (env.type === 'DOCUMENT_OPERATION' && env.roomId) {
      const payload = env.payload as { documentId: string; operation: CrdtOperation }
      const docKey = `${env.roomId}:${payload.documentId}`
      const serverDoc = this.getOrCreateServerDoc(payload.documentId)
      const res = serverDoc.applyOperation(payload.operation)

      if (res.status === 'APPLIED') {
        sender.seq += 1
        for (const [peerId, peer] of this.peers.entries()) {
          if (peerId !== senderId && peer.openDocs.has(docKey)) {
            this.deliver(peerId, {
              protocolVersion: 1,
              messageId: `fwd-${peerId}-${payload.operation.operationId}`,
              type: 'DOCUMENT_OPERATION',
              roomId: env.roomId,
              correlationId: env.messageId,
              timestamp: new Date().toISOString(),
              payload: {
                documentId: payload.documentId,
                operationId: payload.operation.operationId,
                operationType: payload.operation.type,
                operation: payload.operation,
                senderConnectionId: senderId,
                serverSequence: sender.seq,
              },
            })
          }
        }
      }

      this.deliver(senderId, {
        protocolVersion: 1,
        messageId: `opack-${payload.operation.operationId}`,
        type: 'DOCUMENT_OPERATION_ACK',
        roomId: env.roomId,
        correlationId: env.messageId,
        timestamp: new Date().toISOString(),
        payload: {
          documentId: payload.documentId,
          operationId: payload.operation.operationId,
          status: res.status === 'DUPLICATE_IGNORED' ? 'DUPLICATE_IGNORED' : 'ACCEPTED_AND_ROUTED',
          serverSequence: serverDoc.getTotalElementCount(),
          routedCount: 1,
          cascadedCount: res.cascadedPendingApplied,
          note: 'Accepted',
        },
      })
    }
  }

  private deliver(peerId: string, env: WsEnvelope): void {
    const peer = this.peers.get(peerId)
    peer?.subscriber?.({ body: JSON.stringify(env) })
  }
}

describe('Phase 10 Frontend CollaborationManager & Monaco Convergence', () => {
  afterEach(() => {
    vi.useRealTimers()
  })

  it('converges Monaco models across three concurrent clients, prevents echo loops, and isolates file switching', () => {
    const workspaceId = '675000000000000000000010'
    const fileA = '675000000000000000000020'
    const fileB = '675000000000000000000021'

    const broker = new InMemoryServerBroker({
      [fileA]: 'ABC',
      [fileB]: 'FILE_B',
    })

    const wsA = broker.attachClient('peer-a')
    const wsB = broker.attachClient('peer-b')
    const wsC = broker.attachClient('peer-c')

    const mgrA = new CollaborationManager(wsA)
    const mgrB = new CollaborationManager(wsB)
    const mgrC = new CollaborationManager(wsC)

    mgrA.startWorkspaceSession(workspaceId)
    mgrB.startWorkspaceSession(workspaceId)
    mgrC.startWorkspaceSession(workspaceId)

    const modelA = new SimulatedMonacoModel()
    const modelB = new SimulatedMonacoModel()
    const modelC = new SimulatedMonacoModel()

    mgrA.openDocument(workspaceId, fileA)
    mgrB.openDocument(workspaceId, fileA)
    mgrC.openDocument(workspaceId, fileA)

    mgrA.bindMonacoModel(workspaceId, fileA, modelA)
    mgrB.bindMonacoModel(workspaceId, fileA, modelB)
    mgrC.bindMonacoModel(workspaceId, fileA, modelC)

    expect(modelA.getValue()).toBe('ABC')
    expect(modelB.getValue()).toBe('ABC')
    expect(modelC.getValue()).toBe('ABC')

    // Track local emission counts to prove remote updates trigger ZERO echo loops
    const sentSpyA = vi.spyOn(wsA, 'sendEnvelope')
    const sentSpyB = vi.spyOn(wsB, 'sendEnvelope')

    // Peer A inserts '!' at start; Peer B inserts '12' at end; Peer C deletes 'B' at index 1
    modelA.simulateType(0, 0, '!')
    modelB.simulateType(modelB.getValue().length, 0, '12')
    modelC.simulateType(1, 1, '')

    expect(modelA.getValue()).toBe(modelB.getValue())
    expect(modelB.getValue()).toBe(modelC.getValue())
    expect(modelA.getValue()).toBe(broker.getAuthoritativeText(fileA))
    expect(mgrA.getDiagnostics(workspaceId, fileA)?.syncStatus).toBe('synchronized')
    expect(mgrA.getDiagnostics(workspaceId, fileA)?.pendingAckCount).toBe(0)

    // File switching on A to fileB keeps fileA untouched by fileB edits
    const callsBeforeSwitch = sentSpyA.mock.calls.length
    mgrA.unbindMonacoModel(workspaceId, fileA)
    const modelAFileB = new SimulatedMonacoModel()
    mgrA.openDocument(workspaceId, fileB)
    mgrA.bindMonacoModel(workspaceId, fileB, modelAFileB)
    expect(modelAFileB.getValue()).toBe('FILE_B')

    modelAFileB.simulateType(6, 0, '_EDIT')
    expect(modelAFileB.getValue()).toBe('FILE_B_EDIT')
    expect(modelB.getValue()).not.toContain('FILE_B')
    expect(sentSpyA.mock.calls.length).toBeGreaterThan(callsBeforeSwitch)

    // Receiving remote FILE_A edit on Peer B fires zero additional outbound DOCUMENT_OPERATION from B
    const bOpsBefore = sentSpyB.mock.calls.filter((c) => c[0] === 'DOCUMENT_OPERATION').length
    modelC.simulateType(0, 0, '#')
    expect(modelB.getValue()).toBe(modelC.getValue())
    const bOpsAfter = sentSpyB.mock.calls.filter((c) => c[0] === 'DOCUMENT_OPERATION').length
    expect(bOpsAfter).toBe(bOpsBefore)

    mgrA.dispose()
    mgrB.dispose()
    mgrC.dispose()
  })

  it('re-synchronizes open documents cleanly after temporary WebSocket disconnection', async () => {
    vi.useFakeTimers()
    const workspaceId = '675000000000000000000010'
    const fileA = '675000000000000000000020'

    const broker = new InMemoryServerBroker({ [fileA]: 'const v = 1;' })
    const wsA = broker.attachClient('peer-a')
    const wsB = broker.attachClient('peer-b')

    const mgrA = new CollaborationManager(wsA)
    const mgrB = new CollaborationManager(wsB)

    mgrA.startWorkspaceSession(workspaceId)
    mgrB.startWorkspaceSession(workspaceId)

    const modelA = new SimulatedMonacoModel()
    const modelB = new SimulatedMonacoModel()

    mgrA.openDocument(workspaceId, fileA)
    mgrB.openDocument(workspaceId, fileA)
    mgrA.bindMonacoModel(workspaceId, fileA, modelA)
    mgrB.bindMonacoModel(workspaceId, fileA, modelB)

    // Drop Peer B's connection; Peer A keeps editing
    broker.dropConnection('peer-b')
    expect(mgrB.getDiagnostics(workspaceId, fileA)?.syncStatus).toBe('reconnecting')

    modelA.simulateType(modelA.getValue().length, 0, ' // synced')

    // Advance timer so Peer B reconnects cleanly & re-syncs open document
    await vi.advanceTimersByTimeAsync(100)

    expect(mgrB.getDiagnostics(workspaceId, fileA)?.syncStatus).toBe('synchronized')
    expect(modelB.getValue()).toBe('const v = 1; // synced')
    expect(modelA.getValue()).toBe(modelB.getValue())

    mgrA.dispose()
    mgrB.dispose()
  })
})
