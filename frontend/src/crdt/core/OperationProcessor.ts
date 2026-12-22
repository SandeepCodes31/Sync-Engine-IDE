import type {
  CrdtOperation,
  OperationApplyResult,
  VisibleTextDelta,
} from '../types/crdt'
import { ReplicaManager } from './ReplicaManager'
import { assertValidElementId, elementIdKey, RgaDocument } from './RgaDocument'

export const MAX_PENDING_OPERATIONS = 10_000
export const MAX_OPERATION_ID_LENGTH = 160

/**
 * Validates incoming operations, rejects duplicates idempotently, buffers causally
 * unready operations, and cascades ready pending operations when predecessors arrive.
 */
export class OperationProcessor {
  private readonly document: RgaDocument
  private readonly replicaManager: ReplicaManager
  private readonly pendingOperations = new Map<string, CrdtOperation>()

  constructor(document: RgaDocument, replicaManager: ReplicaManager) {
    if (document.documentId !== replicaManager.documentId) {
      throw new Error('Document and ReplicaManager documentId mismatch')
    }
    this.document = document
    this.replicaManager = replicaManager
  }

  public process(operation: CrdtOperation): OperationApplyResult {
    const validationError = this.validateOperationShape(operation)
    if (validationError) {
      return {
        operationId: operation?.operationId ?? null,
        status: 'REJECTED',
        reason: validationError,
        cascadedPendingApplied: 0,
        appliedDeltas: [],
      }
    }

    if (operation.documentId !== this.document.documentId) {
      return {
        operationId: operation.operationId,
        status: 'REJECTED',
        reason: `Document ID mismatch: expected ${this.document.documentId}, got ${operation.documentId}`,
        cascadedPendingApplied: 0,
        appliedDeltas: [],
      }
    }

    if (this.replicaManager.isApplied(operation.operationId)) {
      return {
        operationId: operation.operationId,
        status: 'DUPLICATE_IGNORED',
        reason: 'Operation already applied',
        cascadedPendingApplied: 0,
        appliedDeltas: [],
      }
    }

    if (this.pendingOperations.has(operation.operationId)) {
      return {
        operationId: operation.operationId,
        status: 'PENDING_DEPENDENCY',
        reason: `Waiting for causal dependency: ${this.describeMissingDependency(operation)}`,
        cascadedPendingApplied: 0,
        appliedDeltas: [],
      }
    }

    const deltas: VisibleTextDelta[] = []
    const immediate = this.tryExecute(operation, deltas)
    if (immediate.status === 'PENDING_DEPENDENCY') {
      if (this.pendingOperations.size >= MAX_PENDING_OPERATIONS) {
        return {
          operationId: operation.operationId,
          status: 'REJECTED',
          reason: `Pending operation buffer exceeded limit of ${MAX_PENDING_OPERATIONS}`,
          cascadedPendingApplied: 0,
          appliedDeltas: [],
        }
      }
      this.pendingOperations.set(operation.operationId, operation)
      return immediate
    }

    if (immediate.status === 'APPLIED' && operation.type === 'INSERT') {
      const cascaded = this.drainPendingOperations(deltas)
      return {
        operationId: operation.operationId,
        status: 'APPLIED',
        reason: null,
        cascadedPendingApplied: cascaded,
        appliedDeltas: deltas,
      }
    }

    return {
      ...immediate,
      appliedDeltas: deltas,
    }
  }

  public processAll(operations: readonly CrdtOperation[]): OperationApplyResult[] {
    return operations.map((op) => this.process(op))
  }

  public getPendingOperationsSnapshot(): CrdtOperation[] {
    return Array.from(this.pendingOperations.values())
  }

  private tryExecute(
    operation: CrdtOperation,
    deltasOut: VisibleTextDelta[],
  ): OperationApplyResult {
    if (operation.type === 'INSERT') {
      return this.tryExecuteInsert(operation, deltasOut)
    }
    return this.tryExecuteDelete(operation, deltasOut)
  }

  private tryExecuteInsert(
    operation: CrdtOperation,
    deltasOut: VisibleTextDelta[],
  ): OperationApplyResult {
    if (this.document.containsElement(operation.elementId)) {
      return {
        operationId: operation.operationId,
        status: 'REJECTED',
        reason: `Duplicate elementId from distinct operation: ${elementIdKey(operation.elementId)}`,
        cascadedPendingApplied: 0,
        appliedDeltas: [],
      }
    }

    const predId = operation.predecessorId
    if (predId && !this.document.containsElement(predId)) {
      return {
        operationId: operation.operationId,
        status: 'PENDING_DEPENDENCY',
        reason: `Waiting for causal dependency: predecessor ${elementIdKey(predId)}`,
        cascadedPendingApplied: 0,
        appliedDeltas: [],
      }
    }

    if (predId && operation.elementId.counter <= predId.counter) {
      return {
        operationId: operation.operationId,
        status: 'REJECTED',
        reason: `Invalid causal clock: element counter ${operation.elementId.counter} must exceed predecessor counter ${predId.counter}`,
        cascadedPendingApplied: 0,
        appliedDeltas: [],
      }
    }

    const visibleOffset = this.document.insertElement(
      operation.elementId,
      predId,
      operation.content!,
    )
    this.replicaManager.markApplied(operation.operationId, operation.elementId)
    deltasOut.push({
      visibleOffset,
      deleteLength: 0,
      insertText: operation.content!,
    })

    return {
      operationId: operation.operationId,
      status: 'APPLIED',
      reason: null,
      cascadedPendingApplied: 0,
      appliedDeltas: deltasOut,
    }
  }

  private tryExecuteDelete(
    operation: CrdtOperation,
    deltasOut: VisibleTextDelta[],
  ): OperationApplyResult {
    const targetId = operation.targetElementId!
    if (!this.document.containsElement(targetId)) {
      return {
        operationId: operation.operationId,
        status: 'PENDING_DEPENDENCY',
        reason: `Waiting for causal dependency: target element ${elementIdKey(targetId)}`,
        cascadedPendingApplied: 0,
        appliedDeltas: [],
      }
    }

    const deletedOffset = this.document.tombstoneElement(targetId)
    this.replicaManager.markApplied(operation.operationId, operation.elementId)
    if (deletedOffset !== null) {
      deltasOut.push({
        visibleOffset: deletedOffset,
        deleteLength: 1,
        insertText: '',
      })
    }

    return {
      operationId: operation.operationId,
      status: 'APPLIED',
      reason: null,
      cascadedPendingApplied: 0,
      appliedDeltas: deltasOut,
    }
  }

  private drainPendingOperations(deltasOut: VisibleTextDelta[]): number {
    let appliedCount = 0
    let progressed = true
    while (progressed && this.pendingOperations.size > 0) {
      progressed = false
      for (const [opId, pendingOp] of Array.from(this.pendingOperations.entries())) {
        if (this.replicaManager.isApplied(opId)) {
          this.pendingOperations.delete(opId)
          continue
        }
        const outcome = this.tryExecute(pendingOp, deltasOut)
        if (outcome.status === 'APPLIED') {
          this.pendingOperations.delete(opId)
          appliedCount += 1
          progressed = true
        } else if (outcome.status === 'REJECTED') {
          this.pendingOperations.delete(opId)
        }
      }
    }
    return appliedCount
  }

  private validateOperationShape(op: CrdtOperation): string | null {
    if (!op) {
      return 'Operation must not be null'
    }
    if (!op.operationId || op.operationId.trim().length === 0 || op.operationId.length > MAX_OPERATION_ID_LENGTH) {
      return `operationId must be non-blank and <= ${MAX_OPERATION_ID_LENGTH} chars`
    }
    if (!op.documentId || op.documentId.trim().length === 0 || op.documentId.length > MAX_OPERATION_ID_LENGTH) {
      return `documentId must be non-blank and <= ${MAX_OPERATION_ID_LENGTH} chars`
    }
    try {
      assertValidElementId(op.elementId)
      if (op.predecessorId) {
        assertValidElementId(op.predecessorId)
      }
      if (op.targetElementId) {
        assertValidElementId(op.targetElementId)
      }
    } catch (error) {
      return error instanceof Error ? error.message : 'Invalid ElementId'
    }

    if (op.type === 'INSERT') {
      if (op.content === null || op.content.length !== 1) {
        return 'INSERT operation requires single-unit content'
      }
      if (op.targetElementId !== null) {
        return 'INSERT operation must not set targetElementId'
      }
      return null
    }
    if (op.type === 'DELETE') {
      if (!op.targetElementId) {
        return 'DELETE operation requires targetElementId'
      }
      if (op.predecessorId !== null || op.content !== null) {
        return 'DELETE operation must not set predecessorId or content'
      }
      return null
    }
    return `Unsupported operation type: ${String(op.type)}`
  }

  private describeMissingDependency(op: CrdtOperation): string {
    if (op.type === 'INSERT') {
      return op.predecessorId ? `predecessor ${elementIdKey(op.predecessorId)}` : 'predecessor'
    }
    return op.targetElementId ? `target element ${elementIdKey(op.targetElementId)}` : 'target'
  }
}
