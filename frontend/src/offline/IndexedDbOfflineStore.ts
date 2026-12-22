import {
  CURRENT_OFFLINE_SCHEMA_VERSION,
  OFFLINE_DB_NAME,
  OFFLINE_DB_VERSION,
  OfflineStorageException,
  STORE_CACHED_DOCUMENTS,
  STORE_CACHED_WORKSPACES,
  STORE_OFFLINE_SESSION,
  STORE_PENDING_OPERATIONS,
  STORE_SYNC_METADATA,
  buildDocumentRecordKey,
  buildOperationRecordKey,
  buildWorkspaceRecordKey,
  type CachedDocumentRecord,
  type CachedWorkspaceRecord,
  type OfflineSessionRecord,
  type PendingOperationRecord,
  type PendingWorkSummary,
  type SyncMetadataRecord,
} from './OfflineTypes'

function translateIdbError(error: unknown, fallbackMessage: string): OfflineStorageException {
  if (error instanceof OfflineStorageException) {
    return error
  }
  const domErr = error as { name?: string; message?: string } | null
  const name = domErr?.name ?? ''
  const msg = domErr?.message ?? fallbackMessage
  if (name === 'QuotaExceededError' || name === 'NS_ERROR_DOM_QUOTA_REACHED') {
    return new OfflineStorageException(
      'QUOTA_EXCEEDED',
      'Browser offline storage quota exceeded. Free up space or sync existing changes.',
    )
  }
  return new OfflineStorageException('TRANSACTION_FAILED', msg || fallbackMessage)
}

function idbRequestToPromise<T>(request: IDBRequest<T>): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    request.onsuccess = () => resolve(request.result)
    request.onerror = () => reject(translateIdbError(request.error, 'IndexedDB request failed'))
  })
}

function txDone(tx: IDBTransaction): Promise<void> {
  return new Promise<void>((resolve, reject) => {
    tx.oncomplete = () => resolve()
    tx.onerror = () => reject(translateIdbError(tx.error, 'IndexedDB transaction failed'))
    tx.onabort = () => reject(translateIdbError(tx.error, 'IndexedDB transaction aborted'))
  })
}

function applySchemaMigration(db: IDBDatabase, oldVersion: number): void {
  if (oldVersion < 1) {
    if (!db.objectStoreNames.contains(STORE_CACHED_DOCUMENTS)) {
      const docStore = db.createObjectStore(STORE_CACHED_DOCUMENTS, { keyPath: 'recordKey' })
      docStore.createIndex('by_user_workspace', ['userId', 'workspaceId'], { unique: false })
      docStore.createIndex('by_document', ['userId', 'fileId'], { unique: false })
      docStore.createIndex('by_updated_at', 'localUpdatedAt', { unique: false })
    }
    if (!db.objectStoreNames.contains(STORE_PENDING_OPERATIONS)) {
      const opStore = db.createObjectStore(STORE_PENDING_OPERATIONS, { keyPath: 'recordKey' })
      opStore.createIndex('by_doc_order', ['userId', 'workspaceId', 'fileId', 'localSequence'], {
        unique: false,
      })
      opStore.createIndex('by_doc_op', ['userId', 'workspaceId', 'fileId', 'operationId'], {
        unique: true,
      })
      opStore.createIndex('by_user', 'userId', { unique: false })
    }
    if (!db.objectStoreNames.contains(STORE_SYNC_METADATA)) {
      const metaStore = db.createObjectStore(STORE_SYNC_METADATA, { keyPath: 'recordKey' })
      metaStore.createIndex('by_user', 'userId', { unique: false })
    }
    if (!db.objectStoreNames.contains(STORE_CACHED_WORKSPACES)) {
      const wsStore = db.createObjectStore(STORE_CACHED_WORKSPACES, { keyPath: 'recordKey' })
      wsStore.createIndex('by_user', 'userId', { unique: false })
    }
    if (!db.objectStoreNames.contains(STORE_OFFLINE_SESSION)) {
      db.createObjectStore(STORE_OFFLINE_SESSION, { keyPath: 'key' })
    }
  }
}

/**
 * Transaction-safe IndexedDB persistence store scoped by authenticated {@code userId},
 * {@code workspaceId}, and {@code fileId}. Handles unavailable storage, upgrades, quota errors,
 * and corrupted record detection gracefully without touching localStorage.
 */
export class IndexedDbOfflineStore {
  private readonly factoryProvider: () => IDBFactory | null
  private dbPromise: Promise<IDBDatabase> | null = null

  constructor(factoryProvider?: () => IDBFactory | null) {
    this.factoryProvider =
      factoryProvider ??
      (() => (typeof globalThis !== 'undefined' && 'indexedDB' in globalThis ? globalThis.indexedDB : null))
  }

  public isSupported(): boolean {
    try {
      return Boolean(this.factoryProvider())
    } catch {
      return false
    }
  }

  public async openDatabase(): Promise<IDBDatabase> {
    if (this.dbPromise) {
      return this.dbPromise
    }
    const idbFactory = this.factoryProvider()
    if (!idbFactory) {
      throw new OfflineStorageException(
        'STORAGE_UNAVAILABLE',
        'IndexedDB is unavailable in this browser environment; offline recovery is disabled.',
      )
    }

    this.dbPromise = new Promise<IDBDatabase>((resolve, reject) => {
      let request: IDBOpenDBRequest
      try {
        request = idbFactory.open(OFFLINE_DB_NAME, OFFLINE_DB_VERSION)
      } catch (err) {
        this.dbPromise = null
        reject(translateIdbError(err, 'Failed to initialize IndexedDB offline storage'))
        return
      }

      request.onupgradeneeded = (event) => {
        try {
          applySchemaMigration(request.result, event.oldVersion ?? 0)
        } catch (upgradeErr) {
          reject(
            new OfflineStorageException(
              'UPGRADE_FAILED',
              upgradeErr instanceof Error ? upgradeErr.message : 'IndexedDB schema upgrade failed',
            ),
          )
        }
      }

      request.onsuccess = () => {
        const db = request.result
        db.onversionchange = () => {
          db.close()
          this.dbPromise = null
        }
        resolve(db)
      }

      request.onerror = () => {
        this.dbPromise = null
        reject(translateIdbError(request.error, 'Unable to open IndexedDB offline database'))
      }

      request.onblocked = () => {
        this.dbPromise = null
        reject(
          new OfflineStorageException(
            'UPGRADE_FAILED',
            'Offline database upgrade is blocked by another open browser tab.',
          ),
        )
      }
    })

    return this.dbPromise
  }

  public async getOfflineSession(): Promise<OfflineSessionRecord | null> {
    const db = await this.openDatabase()
    const tx = db.transaction(STORE_OFFLINE_SESSION, 'readonly')
    const result = await idbRequestToPromise(
      tx.objectStore(STORE_OFFLINE_SESSION).get('active_profile') as IDBRequest<
        OfflineSessionRecord | undefined
      >,
    )
    await txDone(tx)
    return result ?? null
  }

  public async saveOfflineSession(record: OfflineSessionRecord): Promise<void> {
    const db = await this.openDatabase()
    const tx = db.transaction(STORE_OFFLINE_SESSION, 'readwrite')
    tx.objectStore(STORE_OFFLINE_SESSION).put({
      ...record,
      schemaVersion: CURRENT_OFFLINE_SCHEMA_VERSION,
    })
    await txDone(tx)
  }

  public async clearOfflineSession(): Promise<void> {
    const db = await this.openDatabase()
    const tx = db.transaction(STORE_OFFLINE_SESSION, 'readwrite')
    tx.objectStore(STORE_OFFLINE_SESSION).delete('active_profile')
    await txDone(tx)
  }

  public async saveWorkspaceCache(record: CachedWorkspaceRecord): Promise<void> {
    const db = await this.openDatabase()
    const tx = db.transaction(STORE_CACHED_WORKSPACES, 'readwrite')
    tx.objectStore(STORE_CACHED_WORKSPACES).put({
      ...record,
      schemaVersion: CURRENT_OFFLINE_SCHEMA_VERSION,
    })
    await txDone(tx)
  }

  public async getWorkspaceCache(
    userId: string,
    workspaceId: string,
  ): Promise<CachedWorkspaceRecord | null> {
    const db = await this.openDatabase()
    const tx = db.transaction(STORE_CACHED_WORKSPACES, 'readonly')
    const key = buildWorkspaceRecordKey(userId, workspaceId)
    const found = await idbRequestToPromise(
      tx.objectStore(STORE_CACHED_WORKSPACES).get(key) as IDBRequest<
        CachedWorkspaceRecord | undefined
      >,
    )
    await txDone(tx)
    if (found && found.userId !== userId) {
      return null
    }
    return found ?? null
  }

  public async listWorkspacesForUser(userId: string): Promise<CachedWorkspaceRecord[]> {
    const db = await this.openDatabase()
    const tx = db.transaction(STORE_CACHED_WORKSPACES, 'readonly')
    const idx = tx.objectStore(STORE_CACHED_WORKSPACES).index('by_user')
    const items = await idbRequestToPromise(
      idx.getAll(userId) as IDBRequest<CachedWorkspaceRecord[]>,
    )
    await txDone(tx)
    return (items ?? []).filter((item) => item.userId === userId)
  }

  public async getCachedDocument(
    userId: string,
    workspaceId: string,
    fileId: string,
  ): Promise<{ document: CachedDocumentRecord | null; syncMetadata: SyncMetadataRecord | null }> {
    const db = await this.openDatabase()
    const tx = db.transaction([STORE_CACHED_DOCUMENTS, STORE_SYNC_METADATA], 'readonly')
    const key = buildDocumentRecordKey(userId, workspaceId, fileId)
    const [doc, meta] = await Promise.all([
      idbRequestToPromise(
        tx.objectStore(STORE_CACHED_DOCUMENTS).get(key) as IDBRequest<
          CachedDocumentRecord | undefined
        >,
      ),
      idbRequestToPromise(
        tx.objectStore(STORE_SYNC_METADATA).get(key) as IDBRequest<
          SyncMetadataRecord | undefined
        >,
      ),
    ])
    await txDone(tx)
    if (doc && doc.userId !== userId) {
      return { document: null, syncMetadata: null }
    }
    return {
      document: doc ?? null,
      syncMetadata: meta && meta.userId === userId ? meta : null,
    }
  }

  public async putCachedDocumentAndMetadata(
    doc: CachedDocumentRecord,
    meta: SyncMetadataRecord,
  ): Promise<void> {
    const db = await this.openDatabase()
    const tx = db.transaction([STORE_CACHED_DOCUMENTS, STORE_SYNC_METADATA], 'readwrite')
    tx.objectStore(STORE_CACHED_DOCUMENTS).put(doc)
    tx.objectStore(STORE_SYNC_METADATA).put(meta)
    await txDone(tx)
  }

  private countPendingForDocInTx(
    opStore: IDBObjectStore,
    userId: string,
    workspaceId: string,
    fileId: string,
  ): Promise<number> {
    const idx = opStore.index('by_doc_order') as IDBIndex & {
      count?: (query?: IDBValidKey | IDBKeyRange) => IDBRequest<number>
    }
    if (typeof IDBKeyRange !== 'undefined' && typeof idx.count === 'function') {
      const range = IDBKeyRange.bound(
        [userId, workspaceId, fileId, -Infinity],
        [userId, workspaceId, fileId, Infinity],
      )
      return idbRequestToPromise(idx.count(range))
    }
    return idbRequestToPromise(
      (typeof IDBKeyRange !== 'undefined'
        ? idx.getAll(
            IDBKeyRange.bound(
              [userId, workspaceId, fileId, -Infinity],
              [userId, workspaceId, fileId, Infinity],
            ),
          )
        : opStore.getAll()) as IDBRequest<PendingOperationRecord[]>,
    ).then(
      (rawPendingOps) =>
        (rawPendingOps ?? []).filter(
          (r) => r.userId === userId && r.workspaceId === workspaceId && r.fileId === fileId,
        ).length,
    )
  }

  public async appendPendingOperations(
    records: PendingOperationRecord[],
    updatedDocSnapshot?: CachedDocumentRecord | null,
    metaUpdate?: Partial<SyncMetadataRecord> & {
      userId: string
      workspaceId: string
      fileId: string
    },
  ): Promise<void> {
    if (records.length === 0 && !updatedDocSnapshot) {
      return
    }
    const db = await this.openDatabase()
    const tx = db.transaction(
      [STORE_PENDING_OPERATIONS, STORE_CACHED_DOCUMENTS, STORE_SYNC_METADATA],
      'readwrite',
    )
    const txCompletion = txDone(tx)
    const opStore = tx.objectStore(STORE_PENDING_OPERATIONS)
    for (const record of records) {
      opStore.put(record)
    }

    if (updatedDocSnapshot) {
      tx.objectStore(STORE_CACHED_DOCUMENTS).put(updatedDocSnapshot)
    }

    if (metaUpdate) {
      const key = buildDocumentRecordKey(
        metaUpdate.userId,
        metaUpdate.workspaceId,
        metaUpdate.fileId,
      )
      const metaStore = tx.objectStore(STORE_SYNC_METADATA)
      const existing = await idbRequestToPromise(
        metaStore.get(key) as IDBRequest<SyncMetadataRecord | undefined>,
      )
      const pendingCount =
        typeof metaUpdate.pendingCount === 'number'
          ? metaUpdate.pendingCount
          : await this.countPendingForDocInTx(
              opStore,
              metaUpdate.userId,
              metaUpdate.workspaceId,
              metaUpdate.fileId,
            )

      const merged: SyncMetadataRecord = {
        recordKey: key,
        userId: metaUpdate.userId,
        workspaceId: metaUpdate.workspaceId,
        fileId: metaUpdate.fileId,
        lastServerSequence: metaUpdate.lastServerSequence ?? existing?.lastServerSequence ?? 0,
        lastVersionVector: metaUpdate.lastVersionVector ?? existing?.lastVersionVector ?? {},
        pendingCount,
        lastSyncAttemptAt: metaUpdate.lastSyncAttemptAt ?? existing?.lastSyncAttemptAt ?? null,
        lastSuccessfulSyncAt:
          metaUpdate.lastSuccessfulSyncAt ?? existing?.lastSuccessfulSyncAt ?? null,
        recoveryStatus: pendingCount > 0 ? 'PENDING' : (metaUpdate.recoveryStatus ?? 'CLEAN'),
        lastError: metaUpdate.lastError ?? existing?.lastError ?? null,
        schemaVersion: CURRENT_OFFLINE_SCHEMA_VERSION,
      }
      metaStore.put(merged)
    }

    await txCompletion
  }

  public async listPendingOperations(
    userId: string,
    workspaceId: string,
    fileId: string,
  ): Promise<PendingOperationRecord[]> {
    const db = await this.openDatabase()
    const tx = db.transaction(STORE_PENDING_OPERATIONS, 'readonly')
    const idx = tx.objectStore(STORE_PENDING_OPERATIONS).index('by_doc_order')
    const results = await idbRequestToPromise(
      (typeof IDBKeyRange !== 'undefined'
        ? idx.getAll(
            IDBKeyRange.bound(
              [userId, workspaceId, fileId, -Infinity],
              [userId, workspaceId, fileId, Infinity],
            ),
          )
        : idx.getAll()) as IDBRequest<PendingOperationRecord[]>,
    )
    await txDone(tx)
    return (results ?? [])
      .filter((r) => r.userId === userId && r.workspaceId === workspaceId && r.fileId === fileId)
      .sort((a, b) => a.localSequence - b.localSequence)
  }

  public async listCachedDocumentsForWorkspace(
    userId: string,
    workspaceId: string,
  ): Promise<CachedDocumentRecord[]> {
    const db = await this.openDatabase()
    const tx = db.transaction(STORE_CACHED_DOCUMENTS, 'readonly')
    const idx = tx.objectStore(STORE_CACHED_DOCUMENTS).index('by_user_workspace')
    const docs = await idbRequestToPromise(
      idx.getAll([userId, workspaceId]) as IDBRequest<CachedDocumentRecord[]>,
    )
    await txDone(tx)
    return (docs ?? [])
      .filter((doc) => doc.userId === userId && doc.workspaceId === workspaceId)
      .sort((a, b) => b.localUpdatedAt.localeCompare(a.localUpdatedAt))
  }

  public async listPendingWorkspacesForUser(userId: string): Promise<string[]> {
    const summary = await this.summarizePendingWorkForUser(userId)
    return summary.workspaceIds
  }

  public async markOperationStatus(
    userId: string,
    workspaceId: string,
    fileId: string,
    operationId: string,
    status: PendingOperationRecord['status'],
    lastError: string | null = null,
  ): Promise<void> {
    await this.markOperationsStatus(userId, workspaceId, fileId, [operationId], status, lastError)
  }

  public async markOperationsStatus(
    userId: string,
    workspaceId: string,
    fileId: string,
    operationIds: readonly string[],
    status: PendingOperationRecord['status'],
    lastError: string | null = null,
  ): Promise<void> {
    if (operationIds.length === 0) {
      return
    }
    const db = await this.openDatabase()
    const tx = db.transaction([STORE_PENDING_OPERATIONS, STORE_SYNC_METADATA], 'readwrite')
    const txCompletion = txDone(tx)
    const opStore = tx.objectStore(STORE_PENDING_OPERATIONS)
    for (const operationId of operationIds) {
      const key = buildOperationRecordKey(userId, workspaceId, fileId, operationId)
      const existing = await idbRequestToPromise(
        opStore.get(key) as IDBRequest<PendingOperationRecord | undefined>,
      )
      if (existing && existing.userId === userId) {
        opStore.put({
          ...existing,
          status,
          retryCount: status === 'FAILED' ? existing.retryCount + 1 : existing.retryCount,
          lastError,
        })
      }
    }
    if (status === 'FAILED') {
      const metaKey = buildDocumentRecordKey(userId, workspaceId, fileId)
      const metaStore = tx.objectStore(STORE_SYNC_METADATA)
      const existingMeta = await idbRequestToPromise(
        metaStore.get(metaKey) as IDBRequest<SyncMetadataRecord | undefined>,
      )
      if (existingMeta) {
        metaStore.put({
          ...existingMeta,
          recoveryStatus: 'ERROR',
          lastError,
        })
      }
    }
    await txCompletion
  }

  /**
   * Removes a pending operation strictly after server acceptance + Phase 13 persistence ACK.
   * Never removes operations still awaiting confirmation.
   */
  public async confirmOperationSynced(
    userId: string,
    workspaceId: string,
    fileId: string,
    operationId: string,
    serverSequence: number,
    updatedSnapshotJson?: string,
  ): Promise<number> {
    return this.confirmOperationsSynced(
      userId,
      workspaceId,
      fileId,
      [operationId],
      serverSequence,
      updatedSnapshotJson,
    )
  }

  public async confirmOperationsSynced(
    userId: string,
    workspaceId: string,
    fileId: string,
    operationIds: readonly string[],
    serverSequence: number,
    updatedSnapshotJson?: string,
    knownRemainingCount?: number,
  ): Promise<number> {
    const db = await this.openDatabase()
    const tx = db.transaction(
      [STORE_PENDING_OPERATIONS, STORE_CACHED_DOCUMENTS, STORE_SYNC_METADATA],
      'readwrite',
    )
    const txCompletion = txDone(tx)
    const opStore = tx.objectStore(STORE_PENDING_OPERATIONS)
    for (const operationId of operationIds) {
      opStore.delete(buildOperationRecordKey(userId, workspaceId, fileId, operationId))
    }

    const remainingCount =
      typeof knownRemainingCount === 'number'
        ? Math.max(0, knownRemainingCount)
        : await this.countPendingForDocInTx(opStore, userId, workspaceId, fileId)

    const docKey = buildDocumentRecordKey(userId, workspaceId, fileId)
    const nowIso = new Date().toISOString()

    if (updatedSnapshotJson !== undefined) {
      const docStore = tx.objectStore(STORE_CACHED_DOCUMENTS)
      const existingDoc = await idbRequestToPromise(
        docStore.get(docKey) as IDBRequest<CachedDocumentRecord | undefined>,
      )
      if (existingDoc) {
        docStore.put({
          ...existingDoc,
          snapshotJson: updatedSnapshotJson,
          serverSequence: Math.max(existingDoc.serverSequence, serverSequence),
          lastSyncedAt: remainingCount === 0 ? nowIso : existingDoc.lastSyncedAt,
          localUpdatedAt: nowIso,
        })
      }
    }

    const metaStore = tx.objectStore(STORE_SYNC_METADATA)
    const existingMeta = await idbRequestToPromise(
      metaStore.get(docKey) as IDBRequest<SyncMetadataRecord | undefined>,
    )
    metaStore.put({
      recordKey: docKey,
      userId,
      workspaceId,
      fileId,
      lastServerSequence: Math.max(existingMeta?.lastServerSequence ?? 0, serverSequence),
      lastVersionVector: existingMeta?.lastVersionVector ?? {},
      pendingCount: remainingCount,
      lastSyncAttemptAt: nowIso,
      lastSuccessfulSyncAt: remainingCount === 0 ? nowIso : (existingMeta?.lastSuccessfulSyncAt ?? null),
      recoveryStatus: remainingCount === 0 ? 'CLEAN' : 'PENDING',
      lastError: remainingCount === 0 ? null : (existingMeta?.lastError ?? null),
      schemaVersion: CURRENT_OFFLINE_SCHEMA_VERSION,
    })

    await txCompletion
    return remainingCount
  }

  public async summarizePendingWorkForUser(userId: string): Promise<PendingWorkSummary> {
    const db = await this.openDatabase()
    const tx = db.transaction(STORE_PENDING_OPERATIONS, 'readonly')
    const idx = tx.objectStore(STORE_PENDING_OPERATIONS).index('by_user')
    const ops = await idbRequestToPromise(idx.getAll(userId) as IDBRequest<PendingOperationRecord[]>)
    await txDone(tx)

    const docs = new Set<string>()
    const workspaces = new Set<string>()
    for (const op of ops) {
      docs.add(`${op.workspaceId}:${op.fileId}`)
      workspaces.add(op.workspaceId)
    }
    return {
      totalPendingOperations: ops.length,
      documentCount: docs.size,
      workspaceIds: Array.from(workspaces),
    }
  }

  public async clearAllDataForUser(userId: string, clearPendingOps: boolean): Promise<void> {
    const db = await this.openDatabase()
    const stores = clearPendingOps
      ? [
          STORE_CACHED_DOCUMENTS,
          STORE_PENDING_OPERATIONS,
          STORE_SYNC_METADATA,
          STORE_CACHED_WORKSPACES,
          STORE_OFFLINE_SESSION,
        ]
      : [STORE_OFFLINE_SESSION]

    const tx = db.transaction(stores, 'readwrite')
    tx.objectStore(STORE_OFFLINE_SESSION).delete('active_profile')

    if (clearPendingOps) {
      const clearByUserIndex = async (storeName: string, indexName: string) => {
        const store = tx.objectStore(storeName)
        const keys = await idbRequestToPromise(store.index(indexName).getAllKeys(userId))
        for (const key of keys) {
          store.delete(key)
        }
      }
      await clearByUserIndex(STORE_PENDING_OPERATIONS, 'by_user')
      await clearByUserIndex(STORE_SYNC_METADATA, 'by_user')
      await clearByUserIndex(STORE_CACHED_WORKSPACES, 'by_user')

      const docStore = tx.objectStore(STORE_CACHED_DOCUMENTS)
      const allDocs = await idbRequestToPromise(
        docStore.getAll() as IDBRequest<CachedDocumentRecord[]>,
      )
      for (const doc of allDocs) {
        if (doc.userId === userId) {
          docStore.delete(doc.recordKey)
        }
      }
    }

    await txDone(tx)
  }
}

export const defaultOfflineStore = new IndexedDbOfflineStore()
