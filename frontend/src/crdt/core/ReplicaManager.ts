import type { ElementId, ReplicaStateSnapshot } from '../types/crdt'
import { MAX_REPLICA_ID_LENGTH } from './RgaDocument'

/**
 * Tracks a replica's Lamport logical counter, applied operation IDs, and causal version vector.
 */
export class ReplicaManager {
  public readonly documentId: string
  public readonly replicaId: string
  private localCounter: number
  private readonly appliedOperationIds: Set<string>
  private readonly versionVector: Map<string, number>

  constructor(
    documentId: string,
    replicaId: string,
    initialCounter = 0,
    appliedOperationIds: Iterable<string> = [],
    versionVector: Record<string, number> = {},
  ) {
    if (!documentId || documentId.trim().length === 0) {
      throw new Error('documentId must not be blank')
    }
    if (!replicaId || replicaId.trim().length === 0) {
      throw new Error('replicaId must not be blank')
    }
    if (replicaId.length > MAX_REPLICA_ID_LENGTH) {
      throw new Error(`replicaId exceeds max length of ${MAX_REPLICA_ID_LENGTH}`)
    }
    if (!Number.isInteger(initialCounter) || initialCounter < 0) {
      throw new Error('localCounter must be a non-negative integer')
    }

    this.documentId = documentId
    this.replicaId = replicaId
    this.localCounter = initialCounter
    this.appliedOperationIds = new Set(appliedOperationIds)
    this.versionVector = new Map(Object.entries(versionVector))
    if (!this.versionVector.has(replicaId)) {
      this.versionVector.set(replicaId, initialCounter)
    }
  }

  public getLocalCounter(): number {
    return this.localCounter
  }

  public nextElementId(dependencyFloorCounter: number): ElementId {
    this.localCounter = Math.max(this.localCounter, dependencyFloorCounter) + 1
    this.recordVersionVector(this.replicaId, this.localCounter)
    return { counter: this.localCounter, replicaId: this.replicaId }
  }

  public createOperationId(clockId: ElementId): string {
    return `${clockId.replicaId}:${clockId.counter}`
  }

  public isApplied(operationId: string): boolean {
    return this.appliedOperationIds.has(operationId)
  }

  public markApplied(operationId: string, opClockId: ElementId): void {
    this.appliedOperationIds.add(operationId)
    if (opClockId.counter > this.localCounter) {
      this.localCounter = opClockId.counter
    }
    this.recordVersionVector(opClockId.replicaId, opClockId.counter)
    this.recordVersionVector(this.replicaId, this.localCounter)
  }

  public getAppliedOperationIdsSnapshot(): string[] {
    return Array.from(this.appliedOperationIds)
  }

  public getVersionVectorSnapshot(): Record<string, number> {
    return Object.fromEntries(this.versionVector.entries())
  }

  public snapshot(): ReplicaStateSnapshot {
    return {
      documentId: this.documentId,
      replicaId: this.replicaId,
      localCounter: this.localCounter,
      versionVector: this.getVersionVectorSnapshot(),
      appliedOperationCount: this.appliedOperationIds.size,
    }
  }

  private recordVersionVector(sourceReplicaId: string, counter: number): void {
    const existing = this.versionVector.get(sourceReplicaId) ?? 0
    if (counter > existing) {
      this.versionVector.set(sourceReplicaId, counter)
    }
  }
}
