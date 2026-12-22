import type { ConnectionState } from '../websocket'

export type DocumentSyncStatus =
  | 'idle'
  | 'connecting'
  | 'synchronizing'
  | 'synchronized'
  | 'reconnecting'
  | 'disconnected'
  | 'offline'
  | 'recovery_required'
  | 'error'

export type OperationLifecycleState =
  | 'LOCAL_APPLIED'
  | 'SENT'
  | 'ACCEPTED_AND_ROUTED'
  | 'DUPLICATE_IGNORED'
  | 'PENDING_DEPENDENCY'
  | 'FAILED'

export interface TrackedOperation {
  operationId: string
  documentId: string
  state: OperationLifecycleState
  createdAt: string
  serverSequence: number | null
  errorReason: string | null
}

export interface DocumentDiagnosticsSnapshot {
  documentKey: string
  workspaceId: string
  fileId: string
  replicaId: string
  syncStatus: DocumentSyncStatus
  connectionState: ConnectionState
  pendingAckCount: number
  pendingDependencyCount: number
  receivedOperationCount: number
  appliedOperationCount: number
  visibleLength: number
  totalElementCount: number
  lastServerSequence: number
  lastError: string | null
  lastSyncNote: string | null
  lastSyncedAt: string | null
  localStorageError: string | null
  recoveryRequired: boolean
  lastAckLatencyMs?: number | null
  p95AckLatencyMs?: number | null
}
