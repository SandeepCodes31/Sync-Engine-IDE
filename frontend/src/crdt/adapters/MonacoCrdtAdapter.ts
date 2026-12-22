import { CrdtDocumentSession } from '../services/CrdtEngineService'
import type { CrdtOperation, OperationApplyResult, VisibleTextDelta } from '../types/crdt'

export interface MonacoPositionLike {
  lineNumber: number
  column: number
}

export interface MonacoRangeLike {
  startLineNumber: number
  startColumn: number
  endLineNumber: number
  endColumn: number
}

export interface MonacoContentChangeLike {
  rangeOffset: number
  rangeLength: number
  text: string
}

export interface MonacoContentChangedEventLike {
  changes: readonly MonacoContentChangeLike[]
}

export interface MonacoDisposableLike {
  dispose(): void
}

export interface MonacoTextModelLike {
  getValue(): string
  setValue(newValue: string): void
  getPositionAt(offset: number): MonacoPositionLike
  applyEdits(edits: Array<{ range: MonacoRangeLike; text: string }>): void
  onDidChangeContent(listener: (event: MonacoContentChangedEventLike) => void): MonacoDisposableLike
}

export interface MonacoCrdtAdapterOptions {
  onLocalOperations?: (operations: CrdtOperation[]) => void
}

/**
 * Decoupled adapter translating Monaco editor content changes into custom RGA CRDT
 * operations and applying remote CRDT operations back into Monaco incrementally without
 * replacing the entire document or triggering echo feedback loops.
 */
export class MonacoCrdtAdapter {
  private session: CrdtDocumentSession
  private readonly model: MonacoTextModelLike
  private readonly onLocalOperations?: (operations: CrdtOperation[]) => void
  private readonly subscription: MonacoDisposableLike
  private isApplyingRemote = false
  private disposed = false

  constructor(
    session: CrdtDocumentSession,
    model: MonacoTextModelLike,
    options: MonacoCrdtAdapterOptions = {},
  ) {
    this.session = session
    this.model = model
    this.onLocalOperations = options.onLocalOperations
    this.subscription = model.onDidChangeContent((event) => {
      this.handleLocalModelChange(event)
    })
  }

  public setSession(nextSession: CrdtDocumentSession): void {
    this.session = nextSession
  }

  /**
   * Aligns the Monaco text model with the current CRDT document text on initial bind
   * without emitting synthetic local CRDT operations.
   */
  public syncModelFromDocument(): void {
    const crdtText = this.session.getVisibleText()
    if (this.model.getValue() === crdtText) {
      return
    }
    this.runSuppressedRemoteEdit(() => {
      this.model.setValue(crdtText)
    })
  }

  /**
   * Processes a local Monaco content change event and returns the generated CRDT operations.
   */
  public handleLocalModelChange(event: MonacoContentChangedEventLike): CrdtOperation[] {
    if (this.disposed || this.isApplyingRemote || !event.changes || event.changes.length === 0) {
      return []
    }

    // Sort descending by offset so multi-cursor/multi-range edits apply cleanly against stable offsets
    const orderedChanges = [...event.changes].sort((a, b) => b.rangeOffset - a.rangeOffset)
    const generated: CrdtOperation[] = []

    for (const change of orderedChanges) {
      if (change.rangeLength > 0) {
        generated.push(...this.session.delete(change.rangeOffset, change.rangeLength))
      }
      if (change.text.length > 0) {
        generated.push(...this.session.insert(change.rangeOffset, change.text))
      }
    }

    if (generated.length > 0 && this.onLocalOperations) {
      this.onLocalOperations(generated)
    }
    return generated
  }

  /**
   * Applies remote operations through the CRDT processor and reflects resulting
   * deltas into the Monaco model via incremental range edits.
   */
  public applyRemoteOperation(operation: CrdtOperation): OperationApplyResult {
    if (this.disposed) {
      return {
        operationId: operation?.operationId ?? null,
        status: 'REJECTED',
        reason: 'MonacoCrdtAdapter is disposed',
        cascadedPendingApplied: 0,
        appliedDeltas: [],
      }
    }

    const result = this.session.applyOperation(operation)
    if (result.appliedDeltas.length > 0) {
      this.applyDeltasToMonaco(result.appliedDeltas)
    }
    return result
  }

  public applyRemoteOperations(operations: readonly CrdtOperation[]): OperationApplyResult[] {
    return operations.map((op) => this.applyRemoteOperation(op))
  }

  public applyExternalDeltas(deltas: readonly VisibleTextDelta[]): void {
    if (!this.disposed && deltas.length > 0) {
      this.applyDeltasToMonaco(deltas)
    }
  }

  public isEchoGuardActive(): boolean {
    return this.isApplyingRemote
  }

  public dispose(): void {
    if (!this.disposed) {
      this.disposed = true
      this.subscription.dispose()
    }
  }

  private applyDeltasToMonaco(deltas: readonly VisibleTextDelta[]): void {
    this.runSuppressedRemoteEdit(() => {
      for (const delta of deltas) {
        const startPos = this.model.getPositionAt(delta.visibleOffset)
        const endPos =
          delta.deleteLength > 0
            ? this.model.getPositionAt(delta.visibleOffset + delta.deleteLength)
            : startPos
        this.model.applyEdits([
          {
            range: {
              startLineNumber: startPos.lineNumber,
              startColumn: startPos.column,
              endLineNumber: endPos.lineNumber,
              endColumn: endPos.column,
            },
            text: delta.insertText,
          },
        ])
      }
    })
  }

  private runSuppressedRemoteEdit(fn: () => void): void {
    const previous = this.isApplyingRemote
    this.isApplyingRemote = true
    try {
      fn()
    } finally {
      this.isApplyingRemote = previous
    }
  }
}
