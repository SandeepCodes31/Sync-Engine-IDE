import {
  CrdtDocumentSession,
  elementIdKey,
  importDocumentJson,
  type CrdtOperation,
  type OperationApplyResult,
  type VisibleTextDelta,
} from '../crdt'
import type { DocumentDiagnosticsSnapshot, DocumentSyncStatus } from './CollaborationTypes'
import { OperationTracker } from './OperationTracker'
import type { ConnectionState } from '../websocket'

export interface ReconcileSnapshotResult {
  isInitialHydration: boolean
  deltas: VisibleTextDelta[]
  retryOperations: CrdtOperation[]
  confirmedOperationIds: string[]
}

/**
 * Stateful collaborative session for one open file, pairing a Phase 8 custom RGA
 * {@link CrdtDocumentSession} with an outbound {@link OperationTracker} and sync telemetry.
 */
export class CollaborativeClientDocumentSession {
  public readonly documentKey: string
  public readonly workspaceId: string
  public readonly fileId: string
  public crdtSession: CrdtDocumentSession
  public readonly tracker = new OperationTracker()

  private readonly localOpsById = new Map<string, CrdtOperation>()
  private syncStatus: DocumentSyncStatus = 'idle'
  private connectionState: ConnectionState = 'DISCONNECTED'
  private receivedOperationCount = 0
  private appliedOperationCount = 0
  private lastServerSequence = 0
  private lastError: string | null = null
  private lastSyncNote: string | null = null
  private lastSyncedAt: string | null = null
  private localStorageError: string | null = null
  private recoveryRequired = false
  private hydratedOnce = false
  private fileName = ''
  private filePath = ''
  private fileLanguage: string | null = null
  private fileRevision = 0

  constructor(workspaceId: string, fileId: string, initialReplicaId: string) {
    this.workspaceId = workspaceId
    this.fileId = fileId
    this.documentKey = `${workspaceId}:${fileId}`
    this.crdtSession = CrdtDocumentSession.create(fileId, initialReplicaId)
  }

  public getReplicaId(): string {
    return this.crdtSession.replicaManager.replicaId
  }

  public setFileMetadata(meta: {
    name?: string
    path?: string
    language?: string | null
    revision?: number
  }): void {
    if (meta.name !== undefined) this.fileName = meta.name
    if (meta.path !== undefined) this.filePath = meta.path
    if (meta.language !== undefined) this.fileLanguage = meta.language
    if (meta.revision !== undefined) this.fileRevision = meta.revision
  }

  public getFileMetadata() {
    return {
      name: this.fileName || this.fileId,
      path: this.filePath || `/${this.fileId}`,
      language: this.fileLanguage,
      revision: this.fileRevision,
    }
  }

  public setLastSyncedAt(iso: string | null): void {
    this.lastSyncedAt = iso
  }

  public setLocalStorageError(error: string | null): void {
    this.localStorageError = error
  }

  public markRecoveryRequired(reason: string): void {
    this.recoveryRequired = true
    this.syncStatus = 'recovery_required'
    this.lastError = reason
  }

  public getPendingOperationIds(): string[] {
    return Array.from(this.localOpsById.keys())
  }

  public hydrateFromIndexedDb(
    snapshotJson: string | null,
    pendingOps: ReadonlyArray<{
      operation: CrdtOperation
      createdAt: string
      lastError: string | null
    }>,
    userReplicaId: string,
    lastServerSequence: number,
    lastSyncedAt: string | null,
  ): VisibleTextDelta[] {
    let baseSession: CrdtDocumentSession
    if (snapshotJson) {
      baseSession = importDocumentJson(snapshotJson)
    } else {
      baseSession = CrdtDocumentSession.create(this.fileId, userReplicaId)
    }

    let maxCounter = Math.max(
      baseSession.replicaManager.getLocalCounter(),
      baseSession.getDocumentState().reduce((m, el) => Math.max(m, el.id.counter), 0),
    )

    // Ensure session generates future IDs strictly scoped to this authenticated user's replica
    if (baseSession.replicaManager.replicaId !== userReplicaId) {
      const aligned = CrdtDocumentSession.create(this.fileId, userReplicaId)
      for (const el of baseSession.getDocumentState()) {
        aligned.applyOperation({
          operationId: `${el.id.replicaId}:${el.id.counter}`,
          documentId: this.fileId,
          type: 'INSERT',
          elementId: el.id,
          predecessorId: el.predecessorId,
          targetElementId: null,
          content: el.value,
        })
        if (el.deleted) {
          aligned.applyOperation({
            operationId: `boot-del-${elementIdKey(el.id)}`,
            documentId: this.fileId,
            type: 'DELETE',
            elementId: el.id,
            predecessorId: null,
            targetElementId: el.id,
            content: null,
          })
        }
      }
      baseSession = aligned
    }

    const deltas: VisibleTextDelta[] = []
    for (const pending of pendingOps) {
      const op = pending.operation
      if (op.elementId.counter > maxCounter) {
        maxCounter = op.elementId.counter
      }
      const outcome = baseSession.applyOperation(op)
      if (outcome.status === 'APPLIED') {
        deltas.push(...outcome.appliedDeltas)
      }
      this.localOpsById.set(op.operationId, op)
      this.tracker.recordRecoveredPending(
        op.operationId,
        this.fileId,
        pending.createdAt,
        pending.lastError,
      )
    }

    if (maxCounter > baseSession.replicaManager.getLocalCounter()) {
      baseSession.replicaManager.markApplied(`idb-floor-${maxCounter}`, {
        counter: maxCounter,
        replicaId: 'idb-floor',
      })
    }

    this.crdtSession = baseSession
    if (snapshotJson || pendingOps.length > 0) {
      this.hydratedOnce = true
    }
    this.recoveryRequired = false
    this.lastServerSequence = Math.max(this.lastServerSequence, lastServerSequence)
    this.lastSyncedAt = lastSyncedAt
    return deltas
  }

  public getSyncStatus(): DocumentSyncStatus {
    return this.syncStatus
  }

  public setSyncStatus(
    syncStatus: DocumentSyncStatus,
    connectionState: ConnectionState,
    error: string | null = null,
    note: string | null = null,
  ): void {
    this.syncStatus = syncStatus
    this.connectionState = connectionState
    this.lastError = error
    if (note !== null) {
      this.lastSyncNote = note
    }
  }

  public recordLocalOperations(operations: readonly CrdtOperation[]): void {
    for (const op of operations) {
      this.localOpsById.set(op.operationId, op)
      this.tracker.recordLocalApplied(op.operationId, this.fileId)
      this.appliedOperationCount += 1
    }
  }

  public markOperationSent(operationId: string): void {
    this.tracker.markSent(operationId)
  }

  public markOperationSendFailed(operationId: string, reason: string): void {
    this.tracker.markSendFailed(operationId, reason)
    this.lastError = reason
  }

  public applyServerAck(
    operationId: string,
    status: string,
    serverSequence: number,
    note: string | null,
    persisted = true,
  ): void {
    this.applyServerAckBatch([operationId], status, serverSequence, note, persisted)
  }

  public applyServerAckBatch(
    operationIds: readonly string[],
    status: string,
    serverSequence: number,
    note: string | null,
    persisted = true,
  ): void {
    if (operationIds.length === 0) {
      return
    }
    for (const operationId of operationIds) {
      this.tracker.applyServerAck(
        operationId,
        status,
        serverSequence,
        persisted,
        note,
      )
    }
    this.lastServerSequence = Math.max(this.lastServerSequence, serverSequence)
    if (note) {
      this.lastSyncNote = note
    }
    if (status === 'PENDING_DEPENDENCY') {
      this.lastError = null
      if (this.connectionState === 'CONNECTED') {
        this.syncStatus = 'synchronizing'
      }
      return
    }
    const failed =
      status === 'PERSISTENCE_FAILED' ||
      status === 'REJECTED' ||
      persisted === false
    if (failed) {
      this.syncStatus = 'error'
      this.lastError = note ?? 'MongoDB persistence failed'
      return
    }
    if (status === 'ACCEPTED_AND_ROUTED' || status === 'DUPLICATE_IGNORED') {
      for (const operationId of operationIds) {
        this.localOpsById.delete(operationId)
      }
      if (this.tracker.getPendingCount() === 0) {
        this.lastSyncedAt = new Date().toISOString()
        if (this.connectionState === 'CONNECTED') {
          this.syncStatus = 'synchronized'
          this.lastError = null
        }
      }
    }
  }

  public applyRemoteOperation(
    operation: CrdtOperation,
    serverSequence?: number,
  ): OperationApplyResult {
    this.receivedOperationCount += 1
    if (typeof serverSequence === 'number') {
      this.lastServerSequence = Math.max(this.lastServerSequence, serverSequence)
    }
    const outcome = this.crdtSession.applyOperation(operation)
    if (outcome.status === 'APPLIED') {
      this.appliedOperationCount += 1 + outcome.cascadedPendingApplied
    }
    return outcome
  }

  /**
   * Reconciles the local replica against an authoritative server RGA snapshot without
   * dropping locally unacknowledged operations or corrupting existing ElementIds.
   */
  public reconcileServerSnapshot(
    snapshotJson: string,
    boundReplicaId: string,
    serverSequence: number,
    note: string | null,
  ): ReconcileSnapshotResult {
    const imported = importDocumentJson(snapshotJson)
    const serverElements = imported.getDocumentState()
    const wasFirstHydration = !this.hydratedOnce && this.crdtSession.getTotalElementCount() === 0

    if (wasFirstHydration && this.crdtSession.replicaManager.replicaId !== boundReplicaId) {
      this.crdtSession = CrdtDocumentSession.create(this.fileId, boundReplicaId)
    }

    const deltas: VisibleTextDelta[] = []
    let maxCounter = Math.max(
      this.crdtSession.replicaManager.getLocalCounter(),
      imported.replicaManager.getLocalCounter(),
    )

    const currentSnapshot = new Map(
      this.crdtSession.getDocumentState().map((el) => [elementIdKey(el.id), el]),
    )

    const insertOps: CrdtOperation[] = []
    const deleteOps: CrdtOperation[] = []

    for (const el of serverElements) {
      if (el.id.counter > maxCounter) {
        maxCounter = el.id.counter
      }
      const key = elementIdKey(el.id)
      const localExisting = currentSnapshot.get(key)
      if (!localExisting) {
        insertOps.push({
          operationId: `${el.id.replicaId}:${el.id.counter}`,
          documentId: this.fileId,
          type: 'INSERT',
          elementId: el.id,
          predecessorId: el.predecessorId,
          targetElementId: null,
          content: el.value,
        })
      }
      if (el.deleted && (!localExisting || !localExisting.deleted)) {
        deleteOps.push({
          operationId: `sync-del-${key}`,
          documentId: this.fileId,
          type: 'DELETE',
          elementId: el.id,
          predecessorId: null,
          targetElementId: el.id,
          content: null,
        })
      }
    }

    for (const op of [...insertOps, ...deleteOps]) {
      const result = this.crdtSession.applyOperation(op)
      if (result.status === 'APPLIED') {
        deltas.push(...result.appliedDeltas)
        this.appliedOperationCount += 1 + result.cascadedPendingApplied
      }
    }

    // Ensure next local ElementId generated after snapshot strictly exceeds all server ElementIds
    if (maxCounter > this.crdtSession.replicaManager.getLocalCounter()) {
      this.crdtSession.replicaManager.markApplied(`sync-floor-${maxCounter}`, {
        counter: maxCounter,
        replicaId: 'server-floor',
      })
    }

    this.hydratedOnce = true
    this.lastServerSequence = Math.max(this.lastServerSequence, serverSequence)
    this.lastSyncNote = note

    // Collect any locally produced operations still awaiting server acceptance
    const retryOperations: CrdtOperation[] = []
    const confirmedOperationIds: string[] = []
    for (const tracked of this.tracker.getTrackedOperationsSnapshot()) {
      if (
        tracked.state === 'LOCAL_APPLIED' ||
        tracked.state === 'SENT' ||
        tracked.state === 'PENDING_DEPENDENCY' ||
        tracked.state === 'FAILED'
      ) {
        const op = this.localOpsById.get(tracked.operationId)
        if (op && !imported.replicaManager.isApplied(op.operationId)) {
          retryOperations.push(op)
        } else if (op && imported.replicaManager.isApplied(op.operationId)) {
          this.tracker.applyServerAck(op.operationId, 'ACCEPTED_AND_ROUTED', serverSequence)
          this.localOpsById.delete(op.operationId)
          confirmedOperationIds.push(op.operationId)
        }
      }
    }

    const hasPending = this.tracker.getPendingCount() > 0 || retryOperations.length > 0
    this.syncStatus = hasPending ? 'synchronizing' : 'synchronized'
    if (!hasPending) {
      this.lastSyncedAt = new Date().toISOString()
    }
    this.lastError = null

    return {
      isInitialHydration: wasFirstHydration,
      deltas,
      retryOperations,
      confirmedOperationIds,
    }
  }

  public getDiagnosticsSnapshot(): DocumentDiagnosticsSnapshot {
    return {
      documentKey: this.documentKey,
      workspaceId: this.workspaceId,
      fileId: this.fileId,
      replicaId: this.getReplicaId(),
      syncStatus: this.syncStatus,
      connectionState: this.connectionState,
      pendingAckCount: this.tracker.getPendingCount(),
      pendingDependencyCount: this.crdtSession.getPendingOperations().length,
      receivedOperationCount: this.receivedOperationCount,
      appliedOperationCount: this.appliedOperationCount,
      visibleLength: this.crdtSession.getVisibleLength(),
      totalElementCount: this.crdtSession.getTotalElementCount(),
      lastServerSequence: this.lastServerSequence,
      lastError: this.lastError,
      lastSyncNote: this.lastSyncNote,
      lastSyncedAt: this.lastSyncedAt,
      localStorageError: this.localStorageError,
      recoveryRequired: this.recoveryRequired,
    }
  }
}
