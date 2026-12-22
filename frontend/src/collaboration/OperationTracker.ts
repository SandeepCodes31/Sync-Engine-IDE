import type { OperationLifecycleState, TrackedOperation } from './CollaborationTypes'

const MAX_ACKNOWLEDGED_HISTORY = 500

/**
 * Tracks outbound CRDT operation delivery lifecycle distinctly across local application,
 * WebSocket dispatch, server in-memory acceptance, duplicate filtering, and failures.
 */
export class OperationTracker {
  private readonly operations = new Map<string, TrackedOperation>()
  private readonly acknowledgedOrder: string[] = []

  public recordLocalApplied(operationId: string, documentId: string): void {
    this.operations.set(operationId, {
      operationId,
      documentId,
      state: 'LOCAL_APPLIED',
      createdAt: new Date().toISOString(),
      serverSequence: null,
      errorReason: null,
    })
  }

  public recordRecoveredPending(
    operationId: string,
    documentId: string,
    createdAt: string,
    lastError: string | null = null,
  ): void {
    this.operations.set(operationId, {
      operationId,
      documentId,
      state: 'LOCAL_APPLIED',
      createdAt,
      serverSequence: null,
      errorReason: lastError,
    })
  }

  public markSent(operationId: string): void {
    const existing = this.operations.get(operationId)
    if (existing && existing.state === 'LOCAL_APPLIED') {
      existing.state = 'SENT'
    }
  }

  public markSendFailed(operationId: string, reason: string): void {
    const existing = this.operations.get(operationId)
    if (existing) {
      existing.state = 'FAILED'
      existing.errorReason = reason
    }
  }

  public applyServerAck(
    operationId: string,
    status: string,
    serverSequence: number,
    persisted = true,
    note: string | null = null,
  ): void {
    const existing = this.operations.get(operationId)
    if (!existing) {
      return
    }
    const persistenceFailed =
      status === 'PERSISTENCE_FAILED' || persisted === false
    const mappedState: OperationLifecycleState =
      persistenceFailed || status === 'REJECTED'
        ? 'FAILED'
        : status === 'DUPLICATE_IGNORED'
          ? 'DUPLICATE_IGNORED'
          : status === 'PENDING_DEPENDENCY'
            ? 'PENDING_DEPENDENCY'
            : 'ACCEPTED_AND_ROUTED'

    existing.state = mappedState
    existing.serverSequence = serverSequence
    existing.errorReason =
      mappedState === 'FAILED'
        ? (note ?? 'MongoDB persistence failed')
        : null
    if (
      mappedState === 'ACCEPTED_AND_ROUTED' ||
      mappedState === 'DUPLICATE_IGNORED'
    ) {
      this.acknowledgedOrder.push(operationId)
      while (this.acknowledgedOrder.length > MAX_ACKNOWLEDGED_HISTORY) {
        const evicted = this.acknowledgedOrder.shift()
        if (evicted) {
          this.operations.delete(evicted)
        }
      }
    }
  }

  public getPendingCount(): number {
    let pending = 0
    for (const op of this.operations.values()) {
      if (
        op.state === 'LOCAL_APPLIED' ||
        op.state === 'SENT' ||
        op.state === 'PENDING_DEPENDENCY' ||
        op.state === 'FAILED'
      ) {
        pending += 1
      }
    }
    return pending
  }

  public getTrackedOperationsSnapshot(): TrackedOperation[] {
    return Array.from(this.operations.values())
  }

  public clear(): void {
    this.operations.clear()
    this.acknowledgedOrder.length = 0
  }
}
