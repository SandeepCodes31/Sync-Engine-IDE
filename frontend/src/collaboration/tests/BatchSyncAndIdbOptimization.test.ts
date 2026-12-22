import { describe, expect, it, vi } from 'vitest'
import { CollaborationManager } from '../CollaborationManager'
import { CrdtDocumentSession, exportDocumentJson } from '../../crdt'
import { OfflinePersistenceCoordinator } from '../../offline'
import type { OfflineDocumentRecoveryResult } from '../../offline'
import type { OfflineReconnectionMonitor } from '../../offline/OfflineReconnectionMonitor'
import type { ConnectionState, WebSocketClient, WebSocketSnapshot, WsEnvelope, WsMessageType } from '../../websocket'

class FakeBatchWebSocketClient {
  public readonly sent: WsEnvelope[] = []
  private readonly msgHandlers = new Map<WsMessageType, Set<(env: WsEnvelope) => void>>()
  private readonly snapListeners = new Set<(snap: WebSocketSnapshot) => void>()
  private snapshot: WebSocketSnapshot = {
    connectionState: 'CONNECTED',
    connectionId: 'conn-batch-test',
    userId: 'user-batch-1',
    username: 'batcher',
    joinedRooms: ['ws-perf'],
    intendedRooms: ['ws-perf'],
    lastError: null,
    reconnectAttempt: 0,
    lastHeartbeatAt: null,
  }

  public getSnapshot(): WebSocketSnapshot {
    return this.snapshot
  }

  public subscribeSnapshot(listener: (snap: WebSocketSnapshot) => void): () => void {
    this.snapListeners.add(listener)
    return () => this.snapListeners.delete(listener)
  }

  public subscribeMessageType(type: WsMessageType, handler: (env: WsEnvelope) => void): () => void {
    const set = this.msgHandlers.get(type) ?? new Set()
    set.add(handler)
    this.msgHandlers.set(type, set)
    return () => set.delete(handler)
  }

  public sendEnvelope(type: WsMessageType, roomId: string | null, payload: Record<string, unknown>): boolean {
    this.sent.push({
      protocolVersion: 1,
      messageId: `msg-${this.sent.length + 1}`,
      type,
      roomId,
      correlationId: null,
      timestamp: new Date().toISOString(),
      payload,
    })
    return true
  }

  public joinRoom(): boolean {
    return true
  }

  public connect(): void {
    // no-op
  }

  public emitServerMessage(type: WsMessageType, roomId: string | null, payload: Record<string, unknown>): void {
    const env: WsEnvelope = {
      protocolVersion: 1,
      messageId: `srv-${Date.now()}`,
      type,
      roomId,
      correlationId: null,
      timestamp: new Date().toISOString(),
      payload,
    }
    this.msgHandlers.get(type)?.forEach((h) => h(env))
  }

  public setState(state: ConnectionState): void {
    this.snapshot = { ...this.snapshot, connectionState: state }
    this.snapListeners.forEach((l) => l(this.snapshot))
  }
}

describe('Batch WS transport & IndexedDB batching regression suite', () => {
  it('batches 348-char edit burst into <=4 DOCUMENT_OPERATION_BATCH frames and clears pendingAckCount on batch ack', async () => {
    const ws = new FakeBatchWebSocketClient()
    const persistLocalOperations = vi.fn().mockResolvedValue(undefined)
    const markOperationsSent = vi.fn().mockResolvedValue(undefined)
    const confirmOperationsSynced = vi.fn().mockResolvedValue(0)
    const checkpointDocumentSnapshot = vi.fn().mockResolvedValue(undefined)

    const offlineStub = {
      isStorageAvailable: () => true,
      onStorageError: () => () => undefined,
      getOrAssignUserReplicaId: vi.fn().mockResolvedValue('u-user-batch-1-abc1'),
      recoverDocument: vi.fn().mockResolvedValue({
        status: 'NONE',
        cachedDocument: null,
        pendingOperations: [],
        syncMetadata: null,
        errorMessage: null,
      } satisfies OfflineDocumentRecoveryResult),
      persistLocalOperations,
      markOperationsSent,
      markOperationSent: markOperationsSent,
      markOperationsFailed: vi.fn().mockResolvedValue(undefined),
      markOperationFailed: vi.fn().mockResolvedValue(undefined),
      confirmOperationsSynced,
      confirmOperationSynced: confirmOperationsSynced,
      checkpointDocumentSnapshot,
    } as unknown as OfflinePersistenceCoordinator

    const reconnectStub = {
      getSnapshot: () => ({
        browserOnline: true,
        backendReachable: true,
        lastError: null,
        lastProbeAt: null,
      }),
      subscribe: () => () => undefined,
      markBackendReachable: vi.fn(),
      markBackendUnreachable: vi.fn(),
    } as unknown as OfflineReconnectionMonitor

    const manager = new CollaborationManager(ws as unknown as WebSocketClient, {
      offlineCoordinator: offlineStub,
      reconnectionMonitor: reconnectStub,
      userIdProvider: () => 'user-batch-1',
    })

    const session = await manager.openDocument('ws-perf', 'file-1', {
      name: 'Main.ts',
      path: '/Main.ts',
      language: 'typescript',
      revision: 1,
    })

    const emptyServer = CrdtDocumentSession.create('file-1', 'server-file-1')
    ws.emitServerMessage('DOCUMENT_SYNC_RESPONSE', 'ws-perf', {
      documentId: 'file-1',
      workspaceId: 'ws-perf',
      replicaId: 'u-user-batch-1-abc1',
      snapshotJson: exportDocumentJson(emptyServer),
      serverSequence: 0,
      fileRevision: 1,
      participantCount: 1,
      accepted: true,
      note: 'Synced',
    })

    // Generate a 348-character paste
    const ops = session.crdtSession.insert(0, 'x'.repeat(348))
    expect(ops).toHaveLength(348)
    session.recordLocalOperations(ops)
    const sendFn = (manager as unknown as {
      sendOperations: (s: unknown, o: unknown) => void
    }).sendOperations.bind(manager)
    sendFn(session, ops)

    await vi.waitFor(() => {
      const batchFrames = ws.sent.filter((m) => m.type === 'DOCUMENT_OPERATION_BATCH')
      expect(batchFrames.length).toBeGreaterThanOrEqual(4)
    })

    const batchFrames = ws.sent.filter((m) => m.type === 'DOCUMENT_OPERATION_BATCH')
    const singleFrames = ws.sent.filter((m) => m.type === 'DOCUMENT_OPERATION')
    expect(batchFrames).toHaveLength(4) // 100 + 100 + 100 + 48
    expect(singleFrames).toHaveLength(0)

    // Verify IndexedDB batch status mark called once per 100-op chunk (4 calls total, NOT 348 calls!)
    await Promise.resolve()
    await Promise.resolve()
    expect(markOperationsSent).toHaveBeenCalledTimes(4)
    expect(session.getDiagnosticsSnapshot().pendingAckCount).toBe(348)
    expect(session.getDiagnosticsSnapshot().syncStatus).toBe('synchronizing')

    // Deliver batch acks from backend -> pendingAckCount drops cleanly to 0
    for (const frame of batchFrames) {
      const payload = frame.payload as { operations: Array<{ operationId: string }> }
      ws.emitServerMessage('DOCUMENT_OPERATION_BATCH_ACK', 'ws-perf', {
        documentId: 'file-1',
        operationIds: payload.operations.map((o) => o.operationId),
        status: 'ACCEPTED_AND_ROUTED',
        serverSequence: 348,
        routedCount: 0,
        cascadedCount: 0,
        note: 'Persisted batch',
        persisted: true,
      })
    }

    const diag = session.getDiagnosticsSnapshot()
    expect(diag.pendingAckCount).toBe(0)
    expect(diag.syncStatus).toBe('synchronized')
    await vi.waitFor(() => {
      expect(confirmOperationsSynced).toHaveBeenCalledTimes(4)
    })

    manager.dispose()
  })
})
