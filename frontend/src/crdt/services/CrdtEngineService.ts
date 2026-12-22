import { OperationProcessor } from '../core/OperationProcessor'
import { ReplicaManager } from '../core/ReplicaManager'
import { RgaDocument } from '../core/RgaDocument'
import type {
  CrdtElement,
  CrdtOperation,
  OperationApplyResult,
  ReplicaStateSnapshot,
  SerializedCrdtDocument,
} from '../types/crdt'
import { exportDocumentJson, importDocumentJson } from '../serializer/DocumentSerializer'

/**
 * Pairs an {@link RgaDocument}, {@link ReplicaManager}, and {@link OperationProcessor}
 * into a cohesive stateful editing session for a single collaborative document.
 */
export class CrdtDocumentSession {
  public readonly document: RgaDocument
  public readonly replicaManager: ReplicaManager
  public readonly processor: OperationProcessor

  constructor(
    document: RgaDocument,
    replicaManager: ReplicaManager,
    processor: OperationProcessor,
  ) {
    this.document = document
    this.replicaManager = replicaManager
    this.processor = processor
  }

  public static create(documentId: string, replicaId: string): CrdtDocumentSession {
    const document = new RgaDocument(documentId)
    const replica = new ReplicaManager(documentId, replicaId)
    const processor = new OperationProcessor(document, replica)
    return new CrdtDocumentSession(document, replica, processor)
  }

  public insert(visibleIndex: number, text: string): CrdtOperation[] {
    if (text.length === 0) {
      return []
    }
    let predecessorId = this.document.findPredecessorIdAtVisibleIndex(visibleIndex)
    const generated: CrdtOperation[] = []

    for (let i = 0; i < text.length; i += 1) {
      const unit = text.charAt(i)
      const predCounter = predecessorId ? predecessorId.counter : 0
      const elementId = this.replicaManager.nextElementId(predCounter)
      const operationId = this.replicaManager.createOperationId(elementId)
      const op: CrdtOperation = {
        operationId,
        documentId: this.document.documentId,
        type: 'INSERT',
        elementId,
        predecessorId,
        targetElementId: null,
        content: unit,
      }
      this.processor.process(op)
      generated.push(op)
      predecessorId = elementId
    }

    return generated
  }

  public delete(visibleIndex: number, length: number): CrdtOperation[] {
    if (!Number.isInteger(length) || length < 0) {
      throw new RangeError(`Delete length must be a non-negative integer, got: ${length}`)
    }
    if (length === 0) {
      return []
    }

    const targets = this.document.findVisibleElementIds(visibleIndex, length)
    const generated: CrdtOperation[] = []
    for (const targetId of targets) {
      const clockId = this.replicaManager.nextElementId(targetId.counter)
      const operationId = this.replicaManager.createOperationId(clockId)
      const op: CrdtOperation = {
        operationId,
        documentId: this.document.documentId,
        type: 'DELETE',
        elementId: clockId,
        predecessorId: null,
        targetElementId: targetId,
        content: null,
      }
      this.processor.process(op)
      generated.push(op)
    }
    return generated
  }

  public applyOperation(operation: CrdtOperation): OperationApplyResult {
    return this.processor.process(operation)
  }

  public applyOperations(operations: readonly CrdtOperation[]): OperationApplyResult[] {
    return this.processor.processAll(operations)
  }

  public getVisibleText(): string {
    return this.document.getVisibleText()
  }

  public getVisibleLength(): number {
    return this.document.getVisibleLength()
  }

  public getTotalElementCount(): number {
    return this.document.getTotalElementCount()
  }

  public getDocumentState(): CrdtElement[] {
    return this.document.getElementsSnapshot()
  }

  public getPendingOperations(): CrdtOperation[] {
    return this.processor.getPendingOperationsSnapshot()
  }

  public getReplicaState(): ReplicaStateSnapshot {
    return this.replicaManager.snapshot()
  }
}

/**
 * Multi-document facade managing isolated {@link CrdtDocumentSession} instances on the client.
 */
export class CrdtEngineService {
  private readonly documents = new Map<string, CrdtDocumentSession>()

  public createDocument(documentId: string, replicaId: string): CrdtDocumentSession {
    if (this.documents.has(documentId)) {
      throw new Error(`CRDT document already exists: ${documentId}`)
    }
    const session = CrdtDocumentSession.create(documentId, replicaId)
    this.documents.set(documentId, session)
    return session
  }

  public getOrCreateDocument(documentId: string, replicaId: string): CrdtDocumentSession {
    const existing = this.documents.get(documentId)
    if (existing) {
      return existing
    }
    return this.createDocument(documentId, replicaId)
  }

  public hasDocument(documentId: string): boolean {
    return this.documents.has(documentId)
  }

  public removeDocument(documentId: string): void {
    this.documents.delete(documentId)
  }

  public insert(documentId: string, visibleIndex: number, text: string): CrdtOperation[] {
    return this.requireSession(documentId).insert(visibleIndex, text)
  }

  public delete(documentId: string, visibleIndex: number, length: number): CrdtOperation[] {
    return this.requireSession(documentId).delete(visibleIndex, length)
  }

  public applyOperation(operation: CrdtOperation): OperationApplyResult {
    return this.requireSession(operation.documentId).applyOperation(operation)
  }

  public applyOperations(operations: readonly CrdtOperation[]): OperationApplyResult[] {
    return operations.map((op) => {
      const session = this.documents.get(op?.documentId)
      if (!session) {
        return {
          operationId: op?.operationId ?? null,
          status: 'REJECTED',
          reason: `Unknown CRDT document: ${String(op?.documentId)}`,
          cascadedPendingApplied: 0,
          appliedDeltas: [],
        }
      }
      return session.applyOperation(op)
    })
  }

  public getVisibleText(documentId: string): string {
    return this.requireSession(documentId).getVisibleText()
  }

  public getDocumentState(documentId: string): CrdtElement[] {
    return this.requireSession(documentId).getDocumentState()
  }

  public getPendingOperations(documentId: string): CrdtOperation[] {
    return this.requireSession(documentId).getPendingOperations()
  }

  public getReplicaState(documentId: string): ReplicaStateSnapshot {
    return this.requireSession(documentId).getReplicaState()
  }

  public exportDocument(documentId: string): string {
    return exportDocumentJson(this.requireSession(documentId))
  }

  public importDocument(serializedJson: string): CrdtDocumentSession {
    const restored = importDocumentJson(serializedJson)
    this.documents.set(restored.document.documentId, restored)
    return restored
  }

  public exportSnapshotObject(documentId: string): SerializedCrdtDocument {
    return JSON.parse(this.exportDocument(documentId)) as SerializedCrdtDocument
  }

  private requireSession(documentId: string): CrdtDocumentSession {
    const session = this.documents.get(documentId)
    if (!session) {
      throw new Error(`CRDT document not found: ${documentId}`)
    }
    return session
  }
}
