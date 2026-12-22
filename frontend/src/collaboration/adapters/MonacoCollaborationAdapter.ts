import {
  MonacoCrdtAdapter,
  type CrdtOperation,
  type MonacoTextModelLike,
  type VisibleTextDelta,
} from '../../crdt'
import type { CollaborativeClientDocumentSession } from '../DocumentSession'

export interface MonacoCollaborationAdapterOptions {
  onLocalOperationsGenerated: (operations: CrdtOperation[]) => void
}

/**
 * Coordinates a bound Monaco {@link MonacoTextModelLike} instance with a Phase 10
 * {@link CollaborativeClientDocumentSession}, preserving cursors and suppressing echo loops.
 */
export class MonacoCollaborationAdapter {
  public readonly workspaceId: string
  public readonly fileId: string
  private readonly session: CollaborativeClientDocumentSession
  private readonly crdtAdapter: MonacoCrdtAdapter
  private disposed = false

  constructor(
    session: CollaborativeClientDocumentSession,
    model: MonacoTextModelLike,
    options: MonacoCollaborationAdapterOptions,
  ) {
    this.workspaceId = session.workspaceId
    this.fileId = session.fileId
    this.session = session

    this.crdtAdapter = new MonacoCrdtAdapter(session.crdtSession, model, {
      onLocalOperations: (operations) => {
        if (!this.disposed) {
          session.recordLocalOperations(operations)
          options.onLocalOperationsGenerated(operations)
        }
      },
    })

    // Sync initial model state immediately without emitting synthetic operations
    this.crdtAdapter.syncModelFromDocument()
  }

  public syncModelFromDocument(): void {
    if (!this.disposed) {
      this.crdtAdapter.setSession(this.session.crdtSession)
      this.crdtAdapter.syncModelFromDocument()
    }
  }

  public applyVisibleDeltas(deltas: readonly VisibleTextDelta[]): void {
    if (this.disposed || deltas.length === 0) {
      return
    }
    this.crdtAdapter.setSession(this.session.crdtSession)
    this.crdtAdapter.applyExternalDeltas(deltas)
  }

  public applyRemoteOperation(operation: CrdtOperation): void {
    if (this.disposed) {
      return
    }
    this.crdtAdapter.setSession(this.session.crdtSession)
    this.crdtAdapter.applyRemoteOperation(operation)
  }

  public isEchoGuardActive(): boolean {
    return this.crdtAdapter.isEchoGuardActive()
  }

  public dispose(): void {
    if (!this.disposed) {
      this.disposed = true
      this.crdtAdapter.dispose()
    }
  }
}
