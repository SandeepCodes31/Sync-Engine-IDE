import { describe, expect, it } from 'vitest'
import { CollaborativeClientDocumentSession } from '../DocumentSession'

describe('Phase 13 MongoDB Persistence Ack Handling', () => {
  it('marks session synchronized and clears pending operations on durable ACCEPTED_AND_ROUTED ack', () => {
    const session = new CollaborativeClientDocumentSession('ws-1', 'file-1', 'conn-1')
    session.setSyncStatus('synchronized', 'CONNECTED')
    const [op] = session.crdtSession.insert(0, 'A')
    session.recordLocalOperations([op])
    session.markOperationSent(op.operationId)

    expect(session.getDiagnosticsSnapshot().pendingAckCount).toBe(1)

    session.applyServerAck(
      op.operationId,
      'ACCEPTED_AND_ROUTED',
      1,
      'CRDT operation persisted to MongoDB (snapshot v1)',
      true,
    )

    const diag = session.getDiagnosticsSnapshot()
    expect(diag.pendingAckCount).toBe(0)
    expect(diag.syncStatus).toBe('synchronized')
    expect(diag.lastError).toBeNull()
    expect(diag.lastServerSequence).toBe(1)
  })

  it('retains unpersisted operation and enters error state on PERSISTENCE_FAILED ack', () => {
    const session = new CollaborativeClientDocumentSession('ws-1', 'file-1', 'conn-1')
    session.setSyncStatus('synchronized', 'CONNECTED')
    const [op] = session.crdtSession.insert(0, 'B')
    session.recordLocalOperations([op])
    session.markOperationSent(op.operationId)

    session.applyServerAck(
      op.operationId,
      'PERSISTENCE_FAILED',
      2,
      'MongoDB write failure',
      false,
    )

    const diag = session.getDiagnosticsSnapshot()
    expect(diag.pendingAckCount).toBe(1)
    expect(diag.syncStatus).toBe('error')
    expect(diag.lastError).toBe('MongoDB write failure')

    // Reconcile against stale server snapshot that lacks op -> op must be queued for retry
    const reconcile = session.reconcileServerSnapshot(
      JSON.stringify({
        schemaVersion: 1,
        documentId: 'file-1',
        replicaId: 'server-file-1',
        localCounter: 0,
        versionVector: {},
        appliedOperationIds: [],
        elements: [],
        pendingOperations: [],
      }),
      'conn-1',
      0,
      'Recovered snapshot',
    )
    expect(reconcile.retryOperations.map((r) => r.operationId)).toContain(op.operationId)
  })

  it('keeps synchronizing cleanly without error on transient PENDING_DEPENDENCY ack until cascaded ACK arrives', () => {
    const session = new CollaborativeClientDocumentSession('ws-1', 'file-1', 'conn-1')
    session.setSyncStatus('synchronized', 'CONNECTED')
    const [op] = session.crdtSession.insert(0, 'C')
    session.recordLocalOperations([op])
    session.markOperationSent(op.operationId)

    session.applyServerAck(
      op.operationId,
      'PENDING_DEPENDENCY',
      2,
      'Buffered awaiting causal predecessor resolution',
      false,
    )

    const duringBuffer = session.getDiagnosticsSnapshot()
    expect(duringBuffer.syncStatus).toBe('synchronizing')
    expect(duringBuffer.lastError).toBeNull()
    expect(duringBuffer.pendingAckCount).toBe(1)

    session.applyServerAck(
      op.operationId,
      'ACCEPTED_AND_ROUTED',
      3,
      'Pending operation persisted & cascaded after causal dependency resolved',
      true,
    )

    const afterCascade = session.getDiagnosticsSnapshot()
    expect(afterCascade.syncStatus).toBe('synchronized')
    expect(afterCascade.lastError).toBeNull()
    expect(afterCascade.pendingAckCount).toBe(0)
  })
})
