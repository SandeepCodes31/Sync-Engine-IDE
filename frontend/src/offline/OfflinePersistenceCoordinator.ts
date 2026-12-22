import * as Y from 'yjs'
import {
  CrdtDocumentSession,
  exportDocumentJson,
  importDocumentJson,
  type CrdtOperation,
} from '../crdt'
import { base64ToUint8Array, uint8ArrayToBase64 } from '../utils/base64'
import { IndexedDbOfflineStore, defaultOfflineStore } from './IndexedDbOfflineStore'
import {
  CURRENT_OFFLINE_SCHEMA_VERSION,
  OfflineStorageException,
  buildDocumentRecordKey,
  buildOperationRecordKey,
  buildUserScopedReplicaId,
  buildWorkspaceRecordKey,
  type CachedDocumentRecord,
  type CachedWorkspaceRecord,
  type OfflineDocumentRecoveryResult,
  type PendingOperationRecord,
  type SyncMetadataRecord,
} from './OfflineTypes'
import type { WorkspaceFileTreeNode } from '../types/editor'
import type { WorkspaceDetail } from '../types/workspace'

const SNAPSHOT_COMPACTION_INTERVAL = 25
const SNAPSHOT_CHECKPOINT_INTERVAL_MS = 15_000

function generateShortId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID().replace(/-/g, '').slice(0, 12)
  }
  return Math.random().toString(36).slice(2, 12)
}

/**
 * Coordinates CRDT operation queueing, throttled snapshot checkpointing, safe crash recovery,
 * and strict account/workspace isolation on top of {@link IndexedDbOfflineStore}.
 */
export class OfflinePersistenceCoordinator {
  private readonly store: IndexedDbOfflineStore
  private readonly seqCountersByDoc = new Map<string, number>()
  private readonly opsSinceSnapshotByDoc = new Map<string, number>()
  private readonly pendingCountsByDoc = new Map<string, number>()
  private readonly cachedDocRecordByDoc = new Map<string, CachedDocumentRecord>()
  private readonly lastSnapshotTimeByDoc = new Map<string, number>()
  private readonly docQueues = new Map<string, Promise<unknown>>()
  private readonly storageErrorListeners = new Set<(err: OfflineStorageException) => void>()

  constructor(store: IndexedDbOfflineStore = defaultOfflineStore) {
    this.store = store
  }

  private enqueueDocTask<T>(docKey: string, task: () => Promise<T>): Promise<T> {
    const previous = this.docQueues.get(docKey) ?? Promise.resolve()
    const next = previous.catch(() => undefined).then(task)
    const tail = next.then(
      () => undefined,
      () => undefined,
    )
    this.docQueues.set(docKey, tail)
    void tail.finally(() => {
      if (this.docQueues.get(docKey) === tail) {
        this.docQueues.delete(docKey)
      }
    })
    return next
  }

  public isStorageAvailable(): boolean {
    return this.store.isSupported()
  }

  public onStorageError(listener: (err: OfflineStorageException) => void): () => void {
    this.storageErrorListeners.add(listener)
    return () => {
      this.storageErrorListeners.delete(listener)
    }
  }

  private reportStorageError(err: unknown): OfflineStorageException {
    const translated =
      err instanceof OfflineStorageException
        ? err
        : new OfflineStorageException(
            'TRANSACTION_FAILED',
            err instanceof Error ? err.message : 'Offline storage operation failed',
          )
    for (const listener of this.storageErrorListeners) {
      listener(translated)
    }
    return translated
  }

  public async getOrAssignUserReplicaId(userId: string): Promise<string> {
    if (!this.store.isSupported()) {
      return buildUserScopedReplicaId(userId, generateShortId())
    }
    try {
      const existing = await this.store.getOfflineSession()
      if (existing && existing.user.id === userId && existing.deviceReplicaSuffix) {
        return buildUserScopedReplicaId(userId, existing.deviceReplicaSuffix)
      }
      const suffix = generateShortId()
      if (existing && existing.user.id === userId) {
        await this.store.saveOfflineSession({
          ...existing,
          deviceReplicaSuffix: suffix,
        })
      }
      return buildUserScopedReplicaId(userId, suffix)
    } catch {
      return buildUserScopedReplicaId(userId, generateShortId())
    }
  }

  public async cacheWorkspaceContext(
    userId: string,
    workspace: WorkspaceDetail,
    fileTree: WorkspaceFileTreeNode[],
  ): Promise<void> {
    if (!this.store.isSupported()) {
      return
    }
    try {
      const record: CachedWorkspaceRecord = {
        recordKey: buildWorkspaceRecordKey(userId, workspace.id),
        userId,
        workspaceId: workspace.id,
        workspace,
        fileTree,
        updatedAt: new Date().toISOString(),
        schemaVersion: CURRENT_OFFLINE_SCHEMA_VERSION,
      }
      await this.store.saveWorkspaceCache(record)
    } catch (err) {
      this.reportStorageError(err)
    }
  }

  public async loadCachedWorkspaceContext(
    userId: string,
    workspaceId: string,
  ): Promise<CachedWorkspaceRecord | null> {
    if (!this.store.isSupported()) {
      return null
    }
    try {
      return await this.store.getWorkspaceCache(userId, workspaceId)
    } catch (err) {
      this.reportStorageError(err)
      return null
    }
  }

  public async checkpointDocumentSnapshot(params: {
    userId: string
    workspaceId: string
    fileId: string
    name: string
    path: string
    language: string | null
    crdtSession: CrdtDocumentSession
    serverSequence: number
    fileRevision: number
    markSyncedNow?: boolean
  }): Promise<void> {
    if (!this.store.isSupported()) {
      return
    }
    const nowIso = new Date().toISOString()
    const key = buildDocumentRecordKey(params.userId, params.workspaceId, params.fileId)
    try {
      const existing = await this.store.getCachedDocument(
        params.userId,
        params.workspaceId,
        params.fileId,
      )
      const pending = await this.store.listPendingOperations(
        params.userId,
        params.workspaceId,
        params.fileId,
      )
      const seqFloor = Math.max(
        this.seqCountersByDoc.get(key) ?? 0,
        existing.document?.lastSnapshotOpSequence ?? 0,
      )

      const docRecord: CachedDocumentRecord = {
        recordKey: key,
        userId: params.userId,
        workspaceId: params.workspaceId,
        fileId: params.fileId,
        name: params.name,
        path: params.path,
        language: params.language,
        snapshotJson: exportDocumentJson(params.crdtSession),
        serverSequence: Math.max(existing.document?.serverSequence ?? 0, params.serverSequence),
        fileRevision: Math.max(existing.document?.fileRevision ?? 0, params.fileRevision),
        lastSnapshotOpSequence: seqFloor,
        lastSyncedAt: params.markSyncedNow
          ? nowIso
          : (existing.document?.lastSyncedAt ?? null),
        localUpdatedAt: nowIso,
        schemaVersion: CURRENT_OFFLINE_SCHEMA_VERSION,
      }

      const metaRecord: SyncMetadataRecord = {
        recordKey: key,
        userId: params.userId,
        workspaceId: params.workspaceId,
        fileId: params.fileId,
        lastServerSequence: Math.max(
          existing.syncMetadata?.lastServerSequence ?? 0,
          params.serverSequence,
        ),
        lastVersionVector: params.crdtSession.replicaManager.getVersionVectorSnapshot(),
        pendingCount: pending.length,
        lastSyncAttemptAt: params.markSyncedNow
          ? nowIso
          : (existing.syncMetadata?.lastSyncAttemptAt ?? null),
        lastSuccessfulSyncAt: params.markSyncedNow && pending.length === 0
          ? nowIso
          : (existing.syncMetadata?.lastSuccessfulSyncAt ?? null),
        recoveryStatus: pending.length > 0 ? 'PENDING' : 'CLEAN',
        lastError: pending.length === 0 ? null : (existing.syncMetadata?.lastError ?? null),
        schemaVersion: CURRENT_OFFLINE_SCHEMA_VERSION,
      }

      await this.store.putCachedDocumentAndMetadata(docRecord, metaRecord)
      this.opsSinceSnapshotByDoc.set(key, 0)
    } catch (err) {
      throw this.reportStorageError(err)
    }
  }

  /**
   * Immediately persists newly generated local CRDT operations to IndexedDB before
   * returning, compacting full snapshot JSON periodically to avoid rewriting large docs on
   * every keystroke.
   */
  public async persistLocalOperations(params: {
    userId: string
    workspaceId: string
    fileId: string
    name: string
    path: string
    language: string | null
    operations: readonly CrdtOperation[]
    crdtSession: CrdtDocumentSession
    serverSequence: number
    fileRevision: number
  }): Promise<void> {
    if (params.operations.length === 0) {
      return
    }
    if (!this.store.isSupported()) {
      throw this.reportStorageError(
        new OfflineStorageException(
          'STORAGE_UNAVAILABLE',
          'Offline storage is unavailable; local edits cannot be recovered after reload.',
        ),
      )
    }

    const docKey = buildDocumentRecordKey(params.userId, params.workspaceId, params.fileId)
    try {
      const cachedSeq = this.seqCountersByDoc.get(docKey)
      let existingDoc = null
      let seq = cachedSeq ?? 0
      if (cachedSeq === undefined) {
        const existing = await this.store.getCachedDocument(
          params.userId,
          params.workspaceId,
          params.fileId,
        )
        existingDoc = existing.document
        const existingPending = await this.store.listPendingOperations(
          params.userId,
          params.workspaceId,
          params.fileId,
        )
        seq = existingPending.reduce((max, item) => Math.max(max, item.localSequence), 0)
      }
      const nowIso = new Date().toISOString()

      const records: PendingOperationRecord[] = params.operations.map((op) => {
        seq += 1
        return {
          recordKey: buildOperationRecordKey(
            params.userId,
            params.workspaceId,
            params.fileId,
            op.operationId,
          ),
          userId: params.userId,
          workspaceId: params.workspaceId,
          fileId: params.fileId,
          operationId: op.operationId,
          operation: op,
          replicaId: op.elementId.replicaId,
          localSequence: seq,
          createdAt: nowIso,
          status: 'PENDING',
          retryCount: 0,
          lastError: null,
        }
      })
      this.seqCountersByDoc.set(docKey, seq)

      const uncompacted = (this.opsSinceSnapshotByDoc.get(docKey) ?? 0) + records.length
      const shouldWriteSnapshot =
        (cachedSeq === undefined && !existingDoc) || uncompacted >= SNAPSHOT_COMPACTION_INTERVAL
      let docSnapshot: CachedDocumentRecord | null = null

      if (shouldWriteSnapshot) {
        docSnapshot = {
          recordKey: docKey,
          userId: params.userId,
          workspaceId: params.workspaceId,
          fileId: params.fileId,
          name: params.name,
          path: params.path,
          language: params.language,
          snapshotJson: exportDocumentJson(params.crdtSession),
          serverSequence: Math.max(existingDoc?.serverSequence ?? 0, params.serverSequence),
          fileRevision: Math.max(existingDoc?.fileRevision ?? 0, params.fileRevision),
          lastSnapshotOpSequence: seq,
          lastSyncedAt: existingDoc?.lastSyncedAt ?? null,
          localUpdatedAt: nowIso,
          schemaVersion: CURRENT_OFFLINE_SCHEMA_VERSION,
        }
        this.opsSinceSnapshotByDoc.set(docKey, 0)
      } else {
        this.opsSinceSnapshotByDoc.set(docKey, uncompacted)
      }

      await this.store.appendPendingOperations(records, docSnapshot, {
        userId: params.userId,
        workspaceId: params.workspaceId,
        fileId: params.fileId,
        lastServerSequence: params.serverSequence,
        lastVersionVector: params.crdtSession.replicaManager.getVersionVectorSnapshot(),
      })
    } catch (err) {
      throw this.reportStorageError(err)
    }
  }

  public async markOperationSent(
    userId: string,
    workspaceId: string,
    fileId: string,
    operationId: string,
  ): Promise<void> {
    await this.markOperationsSent(userId, workspaceId, fileId, [operationId])
  }

  public async markOperationsSent(
    userId: string,
    workspaceId: string,
    fileId: string,
    operationIds: readonly string[],
  ): Promise<void> {
    if (!this.store.isSupported() || operationIds.length === 0) return
    const docKey = buildDocumentRecordKey(userId, workspaceId, fileId)
    await this.enqueueDocTask(docKey, async () => {
      try {
        await this.store.markOperationsStatus(userId, workspaceId, fileId, operationIds, 'SENT', null)
      } catch {
        // Non-fatal telemetry update
      }
    })
  }

  public async markOperationFailed(
    userId: string,
    workspaceId: string,
    fileId: string,
    operationId: string,
    reason: string,
  ): Promise<void> {
    await this.markOperationsFailed(userId, workspaceId, fileId, [operationId], reason)
  }

  public async markOperationsFailed(
    userId: string,
    workspaceId: string,
    fileId: string,
    operationIds: readonly string[],
    reason: string,
  ): Promise<void> {
    if (!this.store.isSupported() || operationIds.length === 0) return
    const docKey = buildDocumentRecordKey(userId, workspaceId, fileId)
    await this.enqueueDocTask(docKey, async () => {
      try {
        await this.store.markOperationsStatus(
          userId,
          workspaceId,
          fileId,
          operationIds,
          'FAILED',
          reason,
        )
      } catch (err) {
        this.reportStorageError(err)
      }
    })
  }

  public async confirmOperationSynced(
    userId: string,
    workspaceId: string,
    fileId: string,
    operationId: string,
    serverSequence: number,
    crdtSession?: CrdtDocumentSession,
  ): Promise<number | null> {
    return this.confirmOperationsSynced(
      userId,
      workspaceId,
      fileId,
      [operationId],
      serverSequence,
      crdtSession,
    )
  }

  public async confirmOperationsSynced(
    userId: string,
    workspaceId: string,
    fileId: string,
    operationIds: readonly string[],
    serverSequence: number,
    crdtSession?: CrdtDocumentSession,
  ): Promise<number | null> {
    if (!this.store.isSupported() || operationIds.length === 0) {
      return null
    }
    try {
      const snapshotJson = crdtSession ? exportDocumentJson(crdtSession) : undefined
      return await this.store.confirmOperationsSynced(
        userId,
        workspaceId,
        fileId,
        operationIds,
        serverSequence,
        snapshotJson,
      )
    } catch (err) {
      this.reportStorageError(err)
      return null
    }
  }

  public async recoverDocument(
    userId: string,
    workspaceId: string,
    fileId: string,
  ): Promise<OfflineDocumentRecoveryResult> {
    if (!this.store.isSupported()) {
      return {
        status: 'NONE',
        cachedDocument: null,
        pendingOperations: [],
        syncMetadata: null,
        errorMessage: null,
      }
    }

    const docKey = buildDocumentRecordKey(userId, workspaceId, fileId)
    return this.enqueueDocTask(docKey, async () => {
      try {
        const [{ document, syncMetadata }, pendingOperations] = await Promise.all([
          this.store.getCachedDocument(userId, workspaceId, fileId),
          this.store.listPendingOperations(userId, workspaceId, fileId),
        ])

        if (document) {
          this.cachedDocRecordByDoc.set(docKey, document)
        }
        this.pendingCountsByDoc.set(docKey, pendingOperations.length)
        const maxSeq = pendingOperations.reduce((max, item) => Math.max(max, item.localSequence), 0)
        this.seqCountersByDoc.set(
          docKey,
          Math.max(this.seqCountersByDoc.get(docKey) ?? 0, maxSeq),
        )

        if (!document && pendingOperations.length === 0) {
          return {
            status: 'NONE',
            cachedDocument: null,
            pendingOperations: [],
            syncMetadata,
            errorMessage: null,
          }
        }

        // Validate snapshot JSON integrity explicitly so corrupted storage never silently loses data
        if (document?.snapshotJson) {
          const trimmed = document.snapshotJson.trim()
          if (trimmed.includes('"yjs-v1"')) {
            const parsed = JSON.parse(trimmed) as {
              format?: string
              snapshotBase64?: string
            }
            if (parsed.format !== 'yjs-v1' || typeof parsed.snapshotBase64 !== 'string') {
              throw new Error('Corrupted Yjs offline snapshot envelope')
            }
            const checkDoc = new Y.Doc()
            Y.applyUpdate(checkDoc, base64ToUint8Array(parsed.snapshotBase64), 'sync')
            checkDoc.destroy()
          } else {
            importDocumentJson(document.snapshotJson)
          }
        }

        return {
          status: 'RECOVERED',
          cachedDocument: document,
          pendingOperations,
          syncMetadata,
          errorMessage: null,
        }
      } catch (err) {
        const msg =
          err instanceof Error
            ? err.message
            : 'Corrupted local IndexedDB document cache requires recovery'
        return {
          status: 'CORRUPTED',
          cachedDocument: null,
          pendingOperations: [],
          syncMetadata: null,
          errorMessage: msg,
        }
      }
    })
  }

  public async listPendingOperations(
    userId: string,
    workspaceId: string,
    fileId: string,
  ): Promise<PendingOperationRecord[]> {
    if (!this.store.isSupported()) return []
    try {
      return await this.store.listPendingOperations(userId, workspaceId, fileId)
    } catch (err) {
      this.reportStorageError(err)
      return []
    }
  }

  public async summarizePendingWork(userId: string): Promise<{
    totalPendingOperations: number
    documentCount: number
    workspaceIds: string[]
  }> {
    if (!this.store.isSupported()) {
      return { totalPendingOperations: 0, documentCount: 0, workspaceIds: [] }
    }
    try {
      return await this.store.summarizePendingWorkForUser(userId)
    } catch {
      return {
        totalPendingOperations: 0,
        documentCount: 0,
        workspaceIds: [],
      }
    }
  }

  public async listCachedDocumentsForWorkspace(
    userId: string,
    workspaceId: string,
  ): Promise<CachedDocumentRecord[]> {
    if (!this.store.isSupported()) return []
    try {
      return await this.store.listCachedDocumentsForWorkspace(userId, workspaceId)
    } catch {
      return []
    }
  }

  public async checkpointYjsSnapshot(params: {
    userId: string
    workspaceId: string
    fileId: string
    name: string
    path: string
    language: string | null
    ydoc: Y.Doc
    serverSequence: number
    snapshotVersion: number
    fileRevision: number
    markSyncedNow?: boolean
  }): Promise<void> {
    if (!this.store.isSupported()) {
      return
    }
    const nowIso = new Date().toISOString()
    const key = buildDocumentRecordKey(params.userId, params.workspaceId, params.fileId)
    // Capture snapshot bytes synchronously before entering async queue in case Y.Doc is disposed on tab close
    const snapshotJson = encodeYjsSnapshotJson(
      params.ydoc,
      params.snapshotVersion,
    )

    await this.enqueueDocTask(key, async () => {
      try {
        const existing = await this.store.getCachedDocument(
          params.userId,
          params.workspaceId,
          params.fileId,
        )
        const pending = await this.store.listPendingOperations(
          params.userId,
          params.workspaceId,
          params.fileId,
        )
        const seqFloor = Math.max(
          this.seqCountersByDoc.get(key) ?? 0,
          existing.document?.lastSnapshotOpSequence ?? 0,
        )

        const docRecord: CachedDocumentRecord = {
          recordKey: key,
          userId: params.userId,
          workspaceId: params.workspaceId,
          fileId: params.fileId,
          name: params.name,
          path: params.path,
          language: params.language,
          snapshotJson,
          serverSequence: Math.max(existing.document?.serverSequence ?? 0, params.serverSequence),
          fileRevision: Math.max(existing.document?.fileRevision ?? 0, params.fileRevision),
          lastSnapshotOpSequence: seqFloor,
          lastSyncedAt: params.markSyncedNow
            ? nowIso
            : (existing.document?.lastSyncedAt ?? null),
          localUpdatedAt: nowIso,
          schemaVersion: CURRENT_OFFLINE_SCHEMA_VERSION,
        }

        const metaRecord: SyncMetadataRecord = {
          recordKey: key,
          userId: params.userId,
          workspaceId: params.workspaceId,
          fileId: params.fileId,
          lastServerSequence: Math.max(
            existing.syncMetadata?.lastServerSequence ?? 0,
            params.serverSequence,
          ),
          lastVersionVector: existing.syncMetadata?.lastVersionVector ?? {},
          pendingCount: pending.length,
          lastSyncAttemptAt: params.markSyncedNow
            ? nowIso
            : (existing.syncMetadata?.lastSyncAttemptAt ?? null),
          lastSuccessfulSyncAt:
            params.markSyncedNow && pending.length === 0
              ? nowIso
              : (existing.syncMetadata?.lastSuccessfulSyncAt ?? null),
          recoveryStatus: pending.length > 0 ? 'PENDING' : 'CLEAN',
          lastError: pending.length === 0 ? null : (existing.syncMetadata?.lastError ?? null),
          schemaVersion: CURRENT_OFFLINE_SCHEMA_VERSION,
        }

        await this.store.putCachedDocumentAndMetadata(docRecord, metaRecord)
        this.cachedDocRecordByDoc.set(key, docRecord)
        this.pendingCountsByDoc.set(key, pending.length)
        this.opsSinceSnapshotByDoc.set(key, 0)
        this.lastSnapshotTimeByDoc.set(key, Date.now())
      } catch (err) {
        throw this.reportStorageError(err)
      }
    })
  }

  public async persistYjsUpdate(params: {
    userId: string
    workspaceId: string
    fileId: string
    name: string
    path: string
    language: string | null
    updateId: string
    updateBase64: string
    ydoc: Y.Doc
    serverSequence: number
    snapshotVersion: number
    fileRevision: number
  }): Promise<void> {
    if (!this.store.isSupported()) {
      throw this.reportStorageError(
        new OfflineStorageException(
          'STORAGE_UNAVAILABLE',
          'Offline storage is unavailable; local edits cannot be recovered after reload.',
        ),
      )
    }

    const docKey = buildDocumentRecordKey(params.userId, params.workspaceId, params.fileId)
    await this.enqueueDocTask(docKey, async () => {
      try {
        const cachedSeq = this.seqCountersByDoc.get(docKey)
        let existingDoc = this.cachedDocRecordByDoc.get(docKey) ?? null
        let seq = cachedSeq ?? 0
        let basePending = this.pendingCountsByDoc.get(docKey)
        if (cachedSeq === undefined || basePending === undefined || !existingDoc) {
          const [existing, existingPending] = await Promise.all([
            this.store.getCachedDocument(
              params.userId,
              params.workspaceId,
              params.fileId,
            ),
            this.store.listPendingOperations(
              params.userId,
              params.workspaceId,
              params.fileId,
            ),
          ])
          if (existing.document) {
            existingDoc = existing.document
            this.cachedDocRecordByDoc.set(docKey, existing.document)
          }
          if (cachedSeq === undefined) {
            seq = existingPending.reduce((max, item) => Math.max(max, item.localSequence), 0)
          }
          if (basePending === undefined) {
            basePending = existingPending.length
          }
        }

        seq += 1
        this.seqCountersByDoc.set(docKey, seq)
        const nextPending = (basePending ?? 0) + 1
        this.pendingCountsByDoc.set(docKey, nextPending)
        const nowMs = Date.now()
        const nowIso = new Date(nowMs).toISOString()

        const opsSinceSnap = (this.opsSinceSnapshotByDoc.get(docKey) ?? 0) + 1
        const lastSnapMs = this.lastSnapshotTimeByDoc.get(docKey) ?? 0
        const needsSnapshot =
          !existingDoc ||
          opsSinceSnap >= SNAPSHOT_COMPACTION_INTERVAL ||
          nowMs - lastSnapMs >= SNAPSHOT_CHECKPOINT_INTERVAL_MS

        const yjsOpWrapper = {
          operationId: params.updateId,
          documentId: `${params.workspaceId}:${params.fileId}`,
          type: 'INSERT',
          elementId: { counter: seq, replicaId: `yjs-${params.userId}` },
          yjsFormat: 'yjs-v1',
          updateBase64: params.updateBase64,
        } as unknown as CrdtOperation

        const record: PendingOperationRecord = {
          recordKey: buildOperationRecordKey(
            params.userId,
            params.workspaceId,
            params.fileId,
            params.updateId,
          ),
          userId: params.userId,
          workspaceId: params.workspaceId,
          fileId: params.fileId,
          operationId: params.updateId,
          operation: yjsOpWrapper,
          replicaId: `yjs-${params.userId}`,
          localSequence: seq,
          createdAt: nowIso,
          status: 'PENDING',
          retryCount: 0,
          lastError: null,
        }

        let docSnapshot: CachedDocumentRecord | null = null
        if (needsSnapshot) {
          docSnapshot = {
            recordKey: docKey,
            userId: params.userId,
            workspaceId: params.workspaceId,
            fileId: params.fileId,
            name: params.name,
            path: params.path,
            language: params.language,
            snapshotJson: encodeYjsSnapshotJson(params.ydoc, params.snapshotVersion),
            serverSequence: Math.max(existingDoc?.serverSequence ?? 0, params.serverSequence),
            fileRevision: Math.max(existingDoc?.fileRevision ?? 0, params.fileRevision),
            lastSnapshotOpSequence: seq,
            lastSyncedAt: existingDoc?.lastSyncedAt ?? null,
            localUpdatedAt: nowIso,
            schemaVersion: CURRENT_OFFLINE_SCHEMA_VERSION,
          }
          this.cachedDocRecordByDoc.set(docKey, docSnapshot)
          this.opsSinceSnapshotByDoc.set(docKey, 0)
          this.lastSnapshotTimeByDoc.set(docKey, nowMs)
        } else {
          this.opsSinceSnapshotByDoc.set(docKey, opsSinceSnap)
        }

        await this.store.appendPendingOperations([record], docSnapshot, {
          userId: params.userId,
          workspaceId: params.workspaceId,
          fileId: params.fileId,
          lastServerSequence: params.serverSequence,
          lastVersionVector: {},
          pendingCount: nextPending,
        })
      } catch (err) {
        throw this.reportStorageError(err)
      }
    })
  }

  public async confirmYjsUpdateSynced(
    userId: string,
    workspaceId: string,
    fileId: string,
    updateId: string,
    serverSequence: number,
    snapshotVersion: number,
    ydoc?: Y.Doc,
  ): Promise<number | null> {
    if (!this.store.isSupported()) {
      return null
    }
    const docKey = buildDocumentRecordKey(userId, workspaceId, fileId)
    return this.enqueueDocTask(docKey, async () => {
      try {
        const currentPending = this.pendingCountsByDoc.get(docKey)
        const knownRemaining =
          typeof currentPending === 'number' ? Math.max(0, currentPending - 1) : undefined

        const opsSinceSnap = this.opsSinceSnapshotByDoc.get(docKey) ?? 0
        const nowMs = Date.now()
        const lastSnapMs = this.lastSnapshotTimeByDoc.get(docKey) ?? 0
        const shouldCheckpoint =
          Boolean(ydoc) &&
          (!this.cachedDocRecordByDoc.has(docKey) ||
            opsSinceSnap >= SNAPSHOT_COMPACTION_INTERVAL ||
            nowMs - lastSnapMs >= SNAPSHOT_CHECKPOINT_INTERVAL_MS)

        const snapshotJson =
          shouldCheckpoint && ydoc
            ? encodeYjsSnapshotJson(ydoc, snapshotVersion)
            : undefined

        const remaining = await this.store.confirmOperationsSynced(
          userId,
          workspaceId,
          fileId,
          [updateId],
          serverSequence,
          snapshotJson,
          knownRemaining,
        )
        this.pendingCountsByDoc.set(docKey, remaining)
        if (snapshotJson !== undefined) {
          this.opsSinceSnapshotByDoc.set(docKey, 0)
          this.lastSnapshotTimeByDoc.set(docKey, nowMs)
        }
        return remaining
      } catch (err) {
        this.reportStorageError(err)
        return null
      }
    })
  }

  public async recoverYjsDocument(
    userId: string,
    workspaceId: string,
    fileId: string,
  ): Promise<{
    status: 'NONE' | 'RECOVERED' | 'CORRUPTED'
    snapshotBase64: string | null
    pendingUpdates: Array<{ updateId: string; updateBase64: string }>
    legacySeedText: string | null
    latestSequence: number
    latestSnapshotVersion: number
    fileRevision: number
    errorMessage: string | null
  }> {
    const recovered = await this.recoverDocument(userId, workspaceId, fileId)
    if (recovered.status === 'NONE') {
      return {
        status: 'NONE',
        snapshotBase64: null,
        pendingUpdates: [],
        legacySeedText: null,
        latestSequence: 0,
        latestSnapshotVersion: 0,
        fileRevision: 0,
        errorMessage: null,
      }
    }
    if (recovered.status === 'CORRUPTED') {
      return {
        status: 'CORRUPTED',
        snapshotBase64: null,
        pendingUpdates: [],
        legacySeedText: null,
        latestSequence: 0,
        latestSnapshotVersion: 0,
        fileRevision: 0,
        errorMessage: recovered.errorMessage,
      }
    }

    let snapshotBase64: string | null = null
    let latestSnapshotVersion = 0
    let legacySeedText: string | null = null

    if (recovered.cachedDocument?.snapshotJson) {
      const raw = recovered.cachedDocument.snapshotJson.trim()
      if (raw.includes('"yjs-v1"')) {
        const parsed = JSON.parse(raw) as {
          snapshotBase64: string
          latestSnapshotVersion?: number
        }
        snapshotBase64 = parsed.snapshotBase64
        latestSnapshotVersion = parsed.latestSnapshotVersion ?? 0
      } else {
        // Safe migration path for pre-Phase 7 RGA cached snapshots
        const legacySession = importDocumentJson(raw)
        for (const pending of recovered.pendingOperations) {
          legacySession.processor.process(pending.operation)
        }
        legacySeedText = legacySession.getVisibleText()
      }
    }

    const pendingUpdates: Array<{ updateId: string; updateBase64: string }> = []
    for (const pending of recovered.pendingOperations) {
      const op = pending.operation as unknown as {
        yjsFormat?: string
        updateBase64?: string
      }
      if (op?.yjsFormat === 'yjs-v1' && typeof op.updateBase64 === 'string') {
        pendingUpdates.push({
          updateId: pending.operationId,
          updateBase64: op.updateBase64,
        })
      }
    }

    return {
      status: 'RECOVERED',
      snapshotBase64,
      pendingUpdates,
      legacySeedText,
      latestSequence: Math.max(
        recovered.cachedDocument?.serverSequence ?? 0,
        recovered.syncMetadata?.lastServerSequence ?? 0,
      ),
      latestSnapshotVersion,
      fileRevision: recovered.cachedDocument?.fileRevision ?? 0,
      errorMessage: null,
    }
  }
}

function encodeYjsSnapshotJson(ydoc: Y.Doc, latestSnapshotVersion: number): string {
  const snapshotBase64 = uint8ArrayToBase64(Y.encodeStateAsUpdate(ydoc))
  const stateVectorBase64 = uint8ArrayToBase64(Y.encodeStateVector(ydoc))
  return JSON.stringify({
    format: 'yjs-v1',
    snapshotBase64,
    stateVectorBase64,
    latestSnapshotVersion,
  })
}

export const defaultOfflineCoordinator = new OfflinePersistenceCoordinator(defaultOfflineStore)
