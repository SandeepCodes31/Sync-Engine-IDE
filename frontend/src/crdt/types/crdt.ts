export interface ElementId {
  counter: number
  replicaId: string
}

export interface CrdtElement {
  id: ElementId
  predecessorId: ElementId | null
  value: string
  deleted: boolean
}

export type CrdtOperationType = 'INSERT' | 'DELETE'

export interface CrdtOperation {
  operationId: string
  documentId: string
  type: CrdtOperationType
  elementId: ElementId
  predecessorId: ElementId | null
  targetElementId: ElementId | null
  content: string | null
}

export type OperationStatus =
  | 'APPLIED'
  | 'DUPLICATE_IGNORED'
  | 'PENDING_DEPENDENCY'
  | 'REJECTED'

export interface OperationApplyResult {
  operationId: string | null
  status: OperationStatus
  reason: string | null
  cascadedPendingApplied: number
  /** Concrete visible text deltas applied during this call (in application order). */
  appliedDeltas: VisibleTextDelta[]
}

export interface VisibleTextDelta {
  visibleOffset: number
  deleteLength: number
  insertText: string
}

export type AnchorBias = 'AFTER_LEFT' | 'BEFORE_RIGHT'

export interface CrdtAnchor {
  leftElementId: ElementId | null
  rightElementId: ElementId | null
  bias: AnchorBias
}

export interface ResolvedAnchorResult {
  status: 'RESOLVED' | 'PENDING_ELEMENT'
  offset: number
}

export interface ReplicaStateSnapshot {
  documentId: string
  replicaId: string
  localCounter: number
  versionVector: Record<string, number>
  appliedOperationCount: number
}

export interface SerializedCrdtDocument {
  schemaVersion: number
  documentId: string
  replicaId: string
  localCounter: number
  versionVector: Record<string, number>
  appliedOperationIds: string[]
  elements: CrdtElement[]
  pendingOperations: CrdtOperation[]
}
