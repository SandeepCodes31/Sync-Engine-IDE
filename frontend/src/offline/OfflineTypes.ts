import type { CrdtOperation } from '../crdt'
import type { AuthUser } from '../types/auth'
import type { WorkspaceFileItem, WorkspaceFileTreeNode } from '../types/editor'
import type { WorkspaceDetail } from '../types/workspace'

export const OFFLINE_DB_NAME = 'sync_engine_offline_db'
export const OFFLINE_DB_VERSION = 1
export const CURRENT_OFFLINE_SCHEMA_VERSION = 1

export const STORE_CACHED_DOCUMENTS = 'cached_documents'
export const STORE_PENDING_OPERATIONS = 'pending_operations'
export const STORE_SYNC_METADATA = 'sync_metadata'
export const STORE_CACHED_WORKSPACES = 'cached_workspaces'
export const STORE_OFFLINE_SESSION = 'offline_session'

export type OfflineStorageErrorCode =
  | 'STORAGE_UNAVAILABLE'
  | 'QUOTA_EXCEEDED'
  | 'TRANSACTION_FAILED'
  | 'CORRUPTED_DATA'
  | 'UPGRADE_FAILED'

export class OfflineStorageException extends Error {
  public readonly code: OfflineStorageErrorCode

  constructor(code: OfflineStorageErrorCode, message: string) {
    super(message)
    this.name = 'OfflineStorageException'
    this.code = code
  }
}

export type OfflineSyncPhase =
  | 'online_synced'
  | 'offline'
  | 'reconnecting'
  | 'syncing'
  | 'sync_error'
  | 'recovery_required'

export type QueuedOperationStatus = 'PENDING' | 'SENT' | 'FAILED'

export interface CachedDocumentRecord {
  recordKey: string // `${userId}:${workspaceId}:${fileId}`
  userId: string
  workspaceId: string
  fileId: string
  name: string
  path: string
  language: string | null
  snapshotJson: string
  serverSequence: number
  fileRevision: number
  lastSnapshotOpSequence: number
  lastSyncedAt: string | null
  localUpdatedAt: string
  schemaVersion: number
}

export interface PendingOperationRecord {
  recordKey: string // `${userId}:${workspaceId}:${fileId}:${operationId}`
  userId: string
  workspaceId: string
  fileId: string
  operationId: string
  operation: CrdtOperation
  replicaId: string
  localSequence: number
  createdAt: string
  status: QueuedOperationStatus
  retryCount: number
  lastError: string | null
}

export interface SyncMetadataRecord {
  recordKey: string // `${userId}:${workspaceId}:${fileId}`
  userId: string
  workspaceId: string
  fileId: string
  lastServerSequence: number
  lastVersionVector: Record<string, number>
  pendingCount: number
  lastSyncAttemptAt: string | null
  lastSuccessfulSyncAt: string | null
  recoveryStatus: 'CLEAN' | 'PENDING' | 'ERROR' | 'RECOVERY_REQUIRED'
  lastError: string | null
  schemaVersion: number
}

export interface CachedWorkspaceRecord {
  recordKey: string // `${userId}:${workspaceId}`
  userId: string
  workspaceId: string
  workspace: WorkspaceDetail
  fileTree: WorkspaceFileTreeNode[]
  updatedAt: string
  schemaVersion: number
}

export interface OfflineSessionRecord {
  key: 'active_profile'
  user: AuthUser
  deviceReplicaSuffix: string
  offlineActive: boolean
  lastVerifiedAt: string
  schemaVersion: number
}

export interface OfflineDocumentRecoveryResult {
  status: 'NONE' | 'RECOVERED' | 'CORRUPTED'
  cachedDocument: CachedDocumentRecord | null
  pendingOperations: PendingOperationRecord[]
  syncMetadata: SyncMetadataRecord | null
  errorMessage: string | null
}

export interface PendingWorkSummary {
  totalPendingOperations: number
  documentCount: number
  workspaceIds: string[]
}

export function buildDocumentRecordKey(
  userId: string,
  workspaceId: string,
  fileId: string,
): string {
  return `${userId}:${workspaceId}:${fileId}`
}

export function buildOperationRecordKey(
  userId: string,
  workspaceId: string,
  fileId: string,
  operationId: string,
): string {
  return `${userId}:${workspaceId}:${fileId}:${operationId}`
}

export function buildWorkspaceRecordKey(userId: string, workspaceId: string): string {
  return `${userId}:${workspaceId}`
}

export function buildUserScopedReplicaId(userId: string, deviceSuffix: string): string {
  const safeUser = userId.replace(/[^a-zA-Z0-9_-]/g, '').slice(0, 32) || 'usr'
  const safeSuffix = deviceSuffix.replace(/[^a-zA-Z0-9_-]/g, '').slice(0, 24) || 'offline01'
  return `u-${safeUser}-${safeSuffix}`
}

export function toCachedWorkspaceFile(record: CachedDocumentRecord, visibleText: string): WorkspaceFileItem {
  return {
    id: record.fileId,
    workspaceId: record.workspaceId,
    parentId: null,
    name: record.name,
    path: record.path,
    type: 'FILE',
    language: record.language,
    content: visibleText,
    revision: record.fileRevision,
    createdBy: record.userId,
    lastModifiedBy: record.userId,
    createdAt: record.localUpdatedAt,
    updatedAt: record.localUpdatedAt,
  }
}
