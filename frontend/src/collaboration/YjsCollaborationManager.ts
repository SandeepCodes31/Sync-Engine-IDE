import type { MonacoTextModelLike } from '../crdt'
import { useAuthStore } from '../store/authStore'
import {
  defaultOfflineCoordinator,
  defaultReconnectionMonitor,
  OfflineStorageException,
  type OfflinePersistenceCoordinator,
  type OfflineReconnectionMonitor,
} from '../offline'
import { YjsDocumentManager } from '../services/yjsDocumentManager'
import type { CrdtProtocolMessage } from '../types/editor'
import type {
  DocumentViewersUpdatedPayload,
  UserLeftPresencePayload,
  WebSocketClient,
  WebSocketSnapshot,
} from '../websocket'
import type { CollaborativeEditorLike } from './CollaborationManager'
import type { DocumentDiagnosticsSnapshot, DocumentSyncStatus } from './CollaborationTypes'
import { YjsMonacoAdapter } from './adapters/YjsMonacoAdapter'
import { getOffsetAtSafe } from './cursor/CursorAnchorMapper'
import { CursorManager } from './cursor/CursorManager'
import { SelectionManager } from './selection/SelectionManager'
import { SyncPerfLogger, type DocumentSyncPerfSnapshot } from './SyncPerfLogger'

const RETRY_INTERVAL_MS = 1500
const MAX_RETRY_INTERVAL_MS = 12000
const MIN_RETRY_AGE_MS = 3000
const MAX_PERMANENT_REJECTIONS_PER_UPDATE = 2
const SNAPSHOT_INTERVAL_UPDATES = 25
const MAX_ACK_LATENCY_SAMPLES = 50
const AWARENESS_THROTTLE_MS = 45

export interface YjsOpenDocumentMetadata {
  name?: string
  path?: string
  language?: string | null
  revision?: number
  readOnly?: boolean
}

interface ActiveYjsDocEntry {
  key: string
  workspaceId: string
  fileId: string
  metadata: YjsOpenDocumentMetadata
  topicUnsubscribe: (() => void) | null
  adapter: YjsMonacoAdapter | null
  cursorManager: CursorManager | null
  selectionManager: SelectionManager | null
  awarenessSelectionUnsub: (() => void) | null
  awarenessThrottleTimer: ReturnType<typeof setTimeout> | null
  lastAwarenessUpdateMs: number
  offlineRecoveryPromise: Promise<void>
  syncedOnce: boolean
  joinSentForConnectionId: string | null
  receivedOperationCount: number
  appliedOperationCount: number
  remoteUpdatesSinceSnapshot: number
  lastError: string | null
  lastSyncNote: string | null
  lastSyncedAt: string | null
  localStorageError: string | null
  recoveryRequired: boolean
  lastAckLatencyMs: number | null
  ackLatencySamples: number[]
  sendTimeByUpdateId: Map<string, number>
  retryTimer: ReturnType<typeof setTimeout> | null
  retryAttempt: number
  rejectionCountByUpdateId: Map<string, number>
}

function generateClientSessionId(userId: string | null): string {
  const randomPart =
    typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
      ? crypto.randomUUID().slice(0, 12)
      : Math.random().toString(36).slice(2, 12)
  return `yjs-${userId ?? 'anon'}-${randomPart}`
}

function computeP95(samples: readonly number[]): number | null {
  if (samples.length === 0) return null
  const sorted = [...samples].sort((a, b) => a - b)
  const idx = Math.min(sorted.length - 1, Math.ceil(sorted.length * 0.95) - 1)
  return sorted[Math.max(0, idx)]
}

/**
 * Authoritative Phase 7 production collaboration manager powered by Yjs (`YjsDocumentManager`),
 * `y-monaco` (`YjsMonacoAdapter`), STOMP topic sync, MongoDB update/snapshot persistence,
 * and IndexedDB offline recovery over the shared authenticated `WebSocketClient`.
 */
export class YjsCollaborationManager {
  private readonly wsClient: WebSocketClient
  private readonly offlineCoordinator: OfflinePersistenceCoordinator
  private readonly reconnectionMonitor: OfflineReconnectionMonitor
  private readonly onDiagnosticsChange?: (snapshot: DocumentDiagnosticsSnapshot) => void
  private readonly isPresenceDocumentReady?: (fileId: string) => boolean
  private readonly yjsManager: YjsDocumentManager
  private readonly configuredUserId: string | null
  private readonly entries = new Map<string, ActiveYjsDocEntry>()
  private readonly docListeners = new Map<
    string,
    Set<(snapshot: DocumentDiagnosticsSnapshot) => void>
  >()
  private readonly activeListeners = new Set<
    (snapshot: DocumentDiagnosticsSnapshot | null) => void
  >()
  private readonly unsubscribers: Array<() => void> = []

  private clientSessionId: string
  private activeDocumentKey: string | null = null
  private lastWsSnapshot: WebSocketSnapshot
  private readonly perfLogger = new SyncPerfLogger()
  private disposed = false

  constructor(
    wsClient: WebSocketClient,
    options: {
      userId?: string | null
      offlineCoordinator?: OfflinePersistenceCoordinator
      reconnectionMonitor?: OfflineReconnectionMonitor
      onDiagnosticsChange?: (snapshot: DocumentDiagnosticsSnapshot) => void
      isPresenceDocumentReady?: (fileId: string) => boolean
    } = {},
  ) {
    this.wsClient = wsClient
    this.configuredUserId = options.userId ?? null
    this.offlineCoordinator = options.offlineCoordinator ?? defaultOfflineCoordinator
    this.reconnectionMonitor = options.reconnectionMonitor ?? defaultReconnectionMonitor
    this.onDiagnosticsChange = options.onDiagnosticsChange
    this.isPresenceDocumentReady = options.isPresenceDocumentReady
    this.lastWsSnapshot = wsClient.getSnapshot()
    this.clientSessionId = generateClientSessionId(this.resolveUserId())

    this.yjsManager = new YjsDocumentManager({
      onBatchedUpdate: (fileId, updateId, updateBase64, workspaceId) => {
        if (!workspaceId) return
        void this.handleLocalBatchedUpdate(workspaceId, fileId, updateId, updateBase64)
      },
      onPendingCountChange: (fileId, _pendingCount, workspaceId) => {
        if (!workspaceId) return
        const entry = this.entries.get(YjsDocumentManager.buildDocumentId(workspaceId, fileId))
        if (entry) {
          this.emitDiagnostics(entry)
        }
      },
      onLocalAwarenessUpdate: (fileId, awarenessBase64, workspaceId) => {
        if (!workspaceId) return
        this.publishLocalAwareness(workspaceId, fileId, awarenessBase64)
      },
    })

    this.unsubscribers.push(
      wsClient.subscribeSnapshot((snap) => this.handleWsSnapshot(snap)),
      wsClient.subscribeMessageType('USER_LEFT', (env) => {
        const payload = env.payload as unknown as UserLeftPresencePayload | undefined
        if (!payload?.workspaceId || !payload.userId || !payload.userFullyOfflineInRoom) {
          return
        }
        for (const entry of this.entries.values()) {
          if (entry.workspaceId === payload.workspaceId) {
            this.yjsManager.removeRemoteAwarenessForUser(
              entry.workspaceId,
              entry.fileId,
              payload.userId,
            )
          }
        }
      }),
      wsClient.subscribeMessageType('DOCUMENT_VIEWERS_UPDATED', (env) => {
        const payload = env.payload as unknown as DocumentViewersUpdatedPayload | undefined
        if (!payload?.workspaceId || !payload.documentId) {
          return
        }
        const entry = this.entries.get(
          YjsDocumentManager.buildDocumentId(payload.workspaceId, payload.documentId),
        )
        const awareness = this.yjsManager.getAwareness(payload.documentId, payload.workspaceId)
        if (!entry || !awareness) {
          return
        }
        const activeUserIds = new Set((payload.viewers ?? []).map((v) => v.userId))
        for (const uid of Array.from(
          this.yjsManager.getDocument(payload.documentId, payload.workspaceId)
            ?.remoteAwarenessClientsByUser.keys() ?? [],
        )) {
          if (!activeUserIds.has(uid)) {
            this.yjsManager.removeRemoteAwarenessForUser(
              payload.workspaceId,
              payload.documentId,
              uid,
            )
          }
        }
      }),
      this.reconnectionMonitor.subscribe((conn) => {
        if (conn.browserOnline && conn.backendReachable && !this.disposed) {
          void this.retrySyncNow()
        } else {
          for (const entry of this.entries.values()) {
            this.emitDiagnostics(entry)
          }
        }
      }),
      this.offlineCoordinator.onStorageError((err) => {
        for (const entry of this.entries.values()) {
          entry.localStorageError = err.message
          this.emitDiagnostics(entry)
        }
      }),
    )

    if (typeof window !== 'undefined') {
      const handleUnload = () => {
        for (const entry of this.entries.values()) {
          this.broadcastAwarenessRemoval(entry.workspaceId, entry.fileId)
        }
      }
      window.addEventListener('beforeunload', handleUnload)
      this.unsubscribers.push(() => {
        window.removeEventListener('beforeunload', handleUnload)
      })
    }
  }

  public getClientSessionId(): string {
    return this.clientSessionId
  }

  public getYjsDocumentManager(): YjsDocumentManager {
    return this.yjsManager
  }

  public startWorkspaceSession(workspaceId: string): void {
    if (this.disposed || !workspaceId) return
    this.wsClient.connect()
    this.wsClient.joinRoom(workspaceId)
  }

  public subscribeActiveDiagnostics(
    listener: (snapshot: DocumentDiagnosticsSnapshot | null) => void,
  ): () => void {
    this.activeListeners.add(listener)
    const activeEntry = this.activeDocumentKey
      ? this.entries.get(this.activeDocumentKey)
      : undefined
    listener(activeEntry ? this.buildDiagnostics(activeEntry) : null)
    return () => {
      this.activeListeners.delete(listener)
    }
  }

  public openDocument(
    workspaceId: string,
    fileId: string,
    metadata: YjsOpenDocumentMetadata = {},
  ): void {
    if (this.disposed) return
    const key = YjsDocumentManager.buildDocumentId(workspaceId, fileId)
    let entry = this.entries.get(key)
    if (entry) {
      entry.metadata = { ...entry.metadata, ...metadata }
      this.yjsManager.setDocumentReadOnly(
        workspaceId,
        fileId,
        Boolean(entry.metadata.readOnly),
      )
      this.activeDocumentKey = key
      if (this.wsClient.getSnapshot().connectionState === 'CONNECTED') {
        void this.sendJoinForEntry(entry)
      }
      this.emitDiagnostics(entry)
      return
    }

    this.yjsManager.getOrCreateDocument(workspaceId, fileId, {
      readOnly: Boolean(metadata.readOnly),
    })

    entry = {
      key,
      workspaceId,
      fileId,
      metadata,
      topicUnsubscribe: null,
      adapter: null,
      cursorManager: null,
      selectionManager: null,
      awarenessSelectionUnsub: null,
      awarenessThrottleTimer: null,
      lastAwarenessUpdateMs: 0,
      offlineRecoveryPromise: Promise.resolve(),
      syncedOnce: false,
      joinSentForConnectionId: null,
      receivedOperationCount: 0,
      appliedOperationCount: 0,
      remoteUpdatesSinceSnapshot: 0,
      lastError: null,
      lastSyncNote: 'Initializing Yjs collaboration session',
      lastSyncedAt: null,
      localStorageError: null,
      recoveryRequired: false,
      lastAckLatencyMs: null,
      ackLatencySamples: [],
      sendTimeByUpdateId: new Map(),
      retryTimer: null,
      retryAttempt: 0,
      rejectionCountByUpdateId: new Map(),
    }

    const topic = `/topic/workspaces/${workspaceId}/docs/${fileId}`
    entry.topicUnsubscribe = this.wsClient.subscribeTopic(topic, (rawBody) => {
      this.handleTopicMessage(entry!, rawBody)
    })

    this.entries.set(key, entry)
    this.activeDocumentKey = key

    entry.offlineRecoveryPromise = this.hydrateFromOfflineStore(entry)
    void entry.offlineRecoveryPromise.finally(() => {
      if (!this.disposed && this.entries.has(key) && !entry!.recoveryRequired) {
        if (this.wsClient.getSnapshot().connectionState === 'CONNECTED') {
          void this.sendJoinForEntry(entry!)
        }
      }
    })

    this.emitDiagnostics(entry)
  }

  public setActiveDocument(workspaceId: string, fileId: string | null): void {
    this.activeDocumentKey = fileId
      ? YjsDocumentManager.buildDocumentId(workspaceId, fileId)
      : null
    const activeEntry = this.activeDocumentKey
      ? this.entries.get(this.activeDocumentKey)
      : undefined
    const snap = activeEntry ? this.buildDiagnostics(activeEntry) : null
    for (const listener of this.activeListeners) {
      listener(snap)
    }
  }

  public bindMonacoModel(
    workspaceId: string,
    fileId: string,
    model: MonacoTextModelLike,
    editor?: CollaborativeEditorLike,
  ): { dispose: () => void } {
    const key = YjsDocumentManager.buildDocumentId(workspaceId, fileId)
    if (!this.entries.has(key)) {
      this.openDocument(workspaceId, fileId)
    }
    const entry = this.entries.get(key)!
    this.disposeBindingOnly(entry)

    const managed = this.yjsManager.getOrCreateDocument(workspaceId, fileId, {
      readOnly: Boolean(entry.metadata.readOnly),
    })

    entry.adapter = new YjsMonacoAdapter({
      ydoc: managed.ydoc,
      ytext: managed.ytext,
      model,
      editor: editor as never,
      readOnly: Boolean(entry.metadata.readOnly),
      onLocalTextChange: () => {
        entry.lastError = null
        this.emitDiagnostics(entry)
      },
      onRemoteTextChange: () => {
        entry.cursorManager?.reconcilePositions()
        entry.selectionManager?.reconcilePositions()
      },
    })

    const isViewReady = () =>
      this.activeDocumentKey === key &&
      (this.isPresenceDocumentReady ? this.isPresenceDocumentReady(fileId) : true)

    if (editor) {
      entry.cursorManager = new CursorManager({
        workspaceId,
        documentId: fileId,
        getDocument: () => ({ ydoc: managed.ydoc, ytext: managed.ytext }),
        model,
        editor,
        wsClient: this.wsClient,
        isDocumentViewReady: isViewReady,
      })
      entry.selectionManager = new SelectionManager({
        workspaceId,
        documentId: fileId,
        getDocument: () => ({ ydoc: managed.ydoc, ytext: managed.ytext }),
        model,
        editor,
        wsClient: this.wsClient,
        isDocumentViewReady: isViewReady,
      })

      const authUser = useAuthStore.getState().user
      const resolvedUid = this.resolveUserId()
      const resolvedName =
        this.wsClient.getSnapshot().username ?? authUser?.username ?? resolvedUid ?? 'Collaborator'
      if (resolvedUid) {
        this.yjsManager.setLocalAwarenessStateField(
          fileId,
          'user',
          { id: resolvedUid, name: resolvedName },
          workspaceId,
        )
      }

      if (typeof editor.onDidChangeCursorSelection === 'function') {
        const updateAwarenessSelection = () => {
          if (this.disposed || this.activeDocumentKey !== key) return
          const sel = typeof editor.getSelection === 'function' ? editor.getSelection() : null
          const pos = !sel && typeof editor.getPosition === 'function' ? editor.getPosition() : null
          if (sel) {
            const anchorOff = getOffsetAtSafe(model, {
              lineNumber: sel.selectionStartLineNumber,
              column: sel.selectionStartColumn,
            })
            const headOff = getOffsetAtSafe(model, {
              lineNumber: sel.positionLineNumber,
              column: sel.positionColumn,
            })
            this.yjsManager.updateLocalAwarenessCursorSelection(
              fileId,
              anchorOff,
              headOff,
              workspaceId,
            )
          } else if (pos) {
            const off = getOffsetAtSafe(model, pos)
            this.yjsManager.updateLocalAwarenessCursorSelection(fileId, off, off, workspaceId)
          }
        }

        const sub = editor.onDidChangeCursorSelection(() => {
          const now = Date.now()
          const elapsed = now - entry.lastAwarenessUpdateMs
          if (elapsed >= AWARENESS_THROTTLE_MS) {
            if (entry.awarenessThrottleTimer) {
              clearTimeout(entry.awarenessThrottleTimer)
              entry.awarenessThrottleTimer = null
            }
            entry.lastAwarenessUpdateMs = now
            updateAwarenessSelection()
            return
          }
          if (!entry.awarenessThrottleTimer) {
            entry.awarenessThrottleTimer = setTimeout(() => {
              entry.awarenessThrottleTimer = null
              entry.lastAwarenessUpdateMs = Date.now()
              updateAwarenessSelection()
            }, AWARENESS_THROTTLE_MS - elapsed)
          }
        })
        entry.awarenessSelectionUnsub = () => sub.dispose()
      }
    }

    this.emitDiagnostics(entry)
    return {
      dispose: () => {
        if (this.entries.get(key) === entry) {
          this.disposeBindingOnly(entry)
        }
      },
    }
  }

  public unbindMonacoModel(workspaceId: string, fileId: string): void {
    const entry = this.entries.get(YjsDocumentManager.buildDocumentId(workspaceId, fileId))
    if (entry) {
      this.disposeBindingOnly(entry)
    }
  }

  public closeDocument(workspaceId: string, fileId: string): void {
    const key = YjsDocumentManager.buildDocumentId(workspaceId, fileId)
    const entry = this.entries.get(key)
    if (!entry) return

    this.yjsManager.flushBufferedUpdates(fileId, workspaceId)
    void this.checkpointEntryOffline(
      entry,
      entry.syncedOnce && !this.yjsManager.hasUnacknowledgedUpdates(fileId, workspaceId),
    )
    this.broadcastAwarenessRemoval(workspaceId, fileId)
    this.disposeBindingOnly(entry)
    if (entry.retryTimer) {
      clearTimeout(entry.retryTimer)
      entry.retryTimer = null
    }
    entry.topicUnsubscribe?.()
    entry.topicUnsubscribe = null
    this.entries.delete(key)
    this.yjsManager.disposeDocument(fileId, workspaceId)
    this.perfLogger.clearDocument(key)
    if (this.activeDocumentKey === key) {
      this.activeDocumentKey = null
    }
    this.docListeners.delete(key)
  }

  public applyRestoredContent(
    workspaceId: string,
    fileId: string,
    restoredContent: string,
  ): void {
    const key = YjsDocumentManager.buildDocumentId(workspaceId, fileId)
    const entry = this.entries.get(key)
    if (!entry || entry.metadata.readOnly) {
      return
    }
    this.yjsManager.replaceDocumentContent(
      workspaceId,
      fileId,
      restoredContent,
      'local-restore',
    )
    entry.syncedOnce = true
    this.emitDiagnostics(entry)
  }

  public getVisibleText(workspaceId: string, fileId: string): string | null {
    const key = YjsDocumentManager.buildDocumentId(workspaceId, fileId)
    if (!this.entries.has(key)) return null
    return this.yjsManager.getTextContent(fileId, workspaceId)
  }

  public getDiagnostics(
    workspaceId: string,
    fileId: string,
  ): DocumentDiagnosticsSnapshot | null {
    const entry = this.entries.get(YjsDocumentManager.buildDocumentId(workspaceId, fileId))
    return entry ? this.buildDiagnostics(entry) : null
  }

  public getPerfSnapshot(
    workspaceId: string,
    fileId: string,
  ): DocumentSyncPerfSnapshot {
    return this.perfLogger.getSnapshot(YjsDocumentManager.buildDocumentId(workspaceId, fileId))
  }

  public subscribeDocumentDiagnostics(
    workspaceId: string,
    fileId: string,
    listener: (snapshot: DocumentDiagnosticsSnapshot) => void,
  ): () => void {
    const key = YjsDocumentManager.buildDocumentId(workspaceId, fileId)
    const set = this.docListeners.get(key) ?? new Set()
    set.add(listener)
    this.docListeners.set(key, set)
    const entry = this.entries.get(key)
    if (entry) {
      listener(this.buildDiagnostics(entry))
    }
    return () => {
      set.delete(listener)
      if (set.size === 0) {
        this.docListeners.delete(key)
      }
    }
  }

  public async retrySyncNow(): Promise<void> {
    if (this.disposed) return
    const wsSnap = this.wsClient.getSnapshot()
    if (wsSnap.connectionState !== 'CONNECTED') {
      this.wsClient.connect()
      return
    }
    for (const entry of this.entries.values()) {
      entry.joinSentForConnectionId = null
      entry.retryAttempt = 0
      await this.sendJoinForEntry(entry)
      this.retryPendingUpdatesForEntry(entry, true)
    }
  }

  public dispose(): void {
    if (this.disposed) return
    this.disposed = true
    for (const key of Array.from(this.entries.keys())) {
      const entry = this.entries.get(key)!
      this.closeDocument(entry.workspaceId, entry.fileId)
    }
    this.yjsManager.disposeAll()
    while (this.unsubscribers.length > 0) {
      this.unsubscribers.pop()?.()
    }
    this.docListeners.clear()
    this.activeListeners.clear()
  }

  private resolveUserId(): string | null {
    return (
      this.configuredUserId ??
      this.wsClient.getSnapshot().userId ??
      useAuthStore.getState().user?.id ??
      null
    )
  }

  private disposeBindingOnly(entry: ActiveYjsDocEntry): void {
    if (entry.awarenessThrottleTimer) {
      clearTimeout(entry.awarenessThrottleTimer)
      entry.awarenessThrottleTimer = null
    }
    entry.awarenessSelectionUnsub?.()
    entry.awarenessSelectionUnsub = null
    entry.cursorManager?.dispose()
    entry.cursorManager = null
    entry.selectionManager?.dispose()
    entry.selectionManager = null
    entry.adapter?.dispose()
    entry.adapter = null
  }

  private async hydrateFromOfflineStore(entry: ActiveYjsDocEntry): Promise<void> {
    const userId = this.resolveUserId()
    if (!userId || !this.offlineCoordinator.isStorageAvailable()) {
      return
    }
    try {
      const recovered = await this.offlineCoordinator.recoverYjsDocument(
        userId,
        entry.workspaceId,
        entry.fileId,
      )
      if (recovered.status === 'CORRUPTED') {
        entry.recoveryRequired = true
        entry.lastError =
          recovered.errorMessage ?? 'Offline document cache is corrupted.'
        this.emitDiagnostics(entry)
        return
      }
      if (recovered.status === 'RECOVERED') {
        const managed = this.yjsManager.applyOfflineSnapshotAndUpdates(
          entry.workspaceId,
          entry.fileId,
          recovered.snapshotBase64,
          recovered.pendingUpdates,
          {
            readOnly: Boolean(entry.metadata.readOnly),
            latestSequence: recovered.latestSequence,
            latestSnapshotVersion: recovered.latestSnapshotVersion,
          },
        )
        if (
          recovered.legacySeedText &&
          managed.ytext.length === 0 &&
          !entry.metadata.readOnly
        ) {
          this.yjsManager.replaceDocumentContent(
            entry.workspaceId,
            entry.fileId,
            recovered.legacySeedText,
            'seed',
          )
        }
        entry.lastSyncNote =
          recovered.pendingUpdates.length > 0
            ? `Recovered ${recovered.pendingUpdates.length} offline edit(s) queued for sync`
            : 'Loaded local offline Yjs checkpoint'
        this.emitDiagnostics(entry)
      }
    } catch (err) {
      entry.localStorageError =
        err instanceof OfflineStorageException
          ? err.message
          : 'Failed to inspect offline document cache'
      this.emitDiagnostics(entry)
    }
  }

  private handleLocalBatchedUpdate(
    workspaceId: string,
    fileId: string,
    updateId: string,
    updateBase64: string,
  ): void {
    const key = YjsDocumentManager.buildDocumentId(workspaceId, fileId)
    const entry = this.entries.get(key)
    const managed = this.yjsManager.getDocument(fileId, workspaceId)
    if (!entry || !managed || this.disposed) return

    entry.appliedOperationCount += 1
    entry.lastError = null
    entry.retryAttempt = 0
    this.perfLogger.recordBatchFlushed(entry.key, updateId, updateBase64.length)

    // Transmit immediately on STOMP without blocking on IndexedDB; durability queue runs asynchronously in parallel
    this.transmitUpdate(entry, updateId, updateBase64)

    const userId = this.resolveUserId()
    if (userId && this.offlineCoordinator.isStorageAvailable()) {
      const idbStartMs = this.perfLogger.nowMs()
      void this.offlineCoordinator
        .persistYjsUpdate({
          userId,
          workspaceId,
          fileId,
          name: entry.metadata.name ?? fileId,
          path: entry.metadata.path ?? fileId,
          language: entry.metadata.language ?? null,
          updateId,
          updateBase64,
          ydoc: managed.ydoc,
          serverSequence: managed.latestSequence,
          snapshotVersion: managed.latestSnapshotVersion,
          fileRevision: entry.metadata.revision ?? 0,
        })
        .then(() => {
          this.perfLogger.recordIndexedDbPersist(
            entry.key,
            updateId,
            this.perfLogger.nowMs() - idbStartMs,
          )
        })
        .catch((err) => {
          if (err instanceof OfflineStorageException) {
            entry.localStorageError = err.message
            this.emitDiagnostics(entry)
          }
        })
    }
  }

  private transmitUpdate(
    entry: ActiveYjsDocEntry,
    updateId: string,
    updateBase64: string,
  ): void {
    const wsSnap = this.wsClient.getSnapshot()
    const conn = this.reconnectionMonitor.getSnapshot()
    if (
      wsSnap.connectionState !== 'CONNECTED' ||
      !conn.browserOnline ||
      !conn.backendReachable
    ) {
      this.scheduleRetryWatchdog(entry)
      this.emitDiagnostics(entry)
      return
    }

    const destination = `/app/workspaces/${entry.workspaceId}/crdt/${entry.fileId}/update`
    const payload = JSON.stringify({
      updatePayloadBase64: updateBase64,
      updateId,
      clientSessionId: this.clientSessionId,
    })

    const publishStartMs = this.perfLogger.markStompPublishStart(entry.key, updateId)
    entry.sendTimeByUpdateId.set(updateId, Date.now())
    const sent = this.wsClient.publishToDestination(destination, payload)
    if (sent) {
      this.perfLogger.recordStompPublishComplete(entry.key, updateId, publishStartMs)
      const userId = this.resolveUserId()
      if (userId && this.offlineCoordinator.isStorageAvailable()) {
        void this.offlineCoordinator.markOperationSent(
          userId,
          entry.workspaceId,
          entry.fileId,
          updateId,
        )
      }
    } else {
      entry.sendTimeByUpdateId.delete(updateId)
    }
    this.scheduleRetryWatchdog(entry)
    this.emitDiagnostics(entry)
  }

  private scheduleRetryWatchdog(entry: ActiveYjsDocEntry): void {
    if (entry.retryTimer || this.disposed) return
    const backoffMs = Math.min(
      MAX_RETRY_INTERVAL_MS,
      RETRY_INTERVAL_MS * Math.pow(2, Math.min(entry.retryAttempt, 3)),
    )
    entry.retryTimer = setTimeout(() => {
      entry.retryTimer = null
      if (this.disposed || !this.entries.has(entry.key)) return
      const pending = this.yjsManager.getPendingRetries(entry.fileId, entry.workspaceId)
      if (pending.length === 0) {
        entry.retryAttempt = 0
        return
      }
      const wsSnap = this.wsClient.getSnapshot()
      const conn = this.reconnectionMonitor.getSnapshot()
      if (
        wsSnap.connectionState === 'CONNECTED' &&
        conn.browserOnline &&
        conn.backendReachable
      ) {
        const retriedAny = this.retryPendingUpdatesForEntry(entry, false)
        if (retriedAny) {
          entry.retryAttempt += 1
        }
        if (this.yjsManager.getPendingRetries(entry.fileId, entry.workspaceId).length > 0) {
          this.scheduleRetryWatchdog(entry)
        }
      } else {
        entry.retryAttempt += 1
        this.scheduleRetryWatchdog(entry)
      }
    }, backoffMs)
  }

  private retryPendingUpdatesForEntry(
    entry: ActiveYjsDocEntry,
    forceImmediate = false,
  ): boolean {
    const pending = this.yjsManager.getPendingRetries(entry.fileId, entry.workspaceId)
    const now = Date.now()
    let retriedAny = false
    for (const item of pending) {
      const lastSentAt = entry.sendTimeByUpdateId.get(item.updateId)
      if (!forceImmediate && lastSentAt !== undefined && now - lastSentAt < MIN_RETRY_AGE_MS) {
        continue
      }
      retriedAny = true
      this.transmitUpdate(entry, item.updateId, item.updateBase64)
    }
    return retriedAny
  }

  private async sendJoinForEntry(entry: ActiveYjsDocEntry): Promise<void> {
    await entry.offlineRecoveryPromise
    if (this.disposed || !this.entries.has(entry.key)) return

    const wsSnap = this.wsClient.getSnapshot()
    if (wsSnap.connectionState !== 'CONNECTED') return
    const connMarker = wsSnap.connectionId ?? 'connected'
    if (entry.joinSentForConnectionId === connMarker) {
      return
    }
    entry.joinSentForConnectionId = connMarker

    const stateVectorBase64 = this.yjsManager.encodeStateVectorBase64(
      entry.fileId,
      entry.workspaceId,
    )
    const destination = `/app/workspaces/${entry.workspaceId}/crdt/${entry.fileId}/join`
    this.wsClient.publishToDestination(
      destination,
      JSON.stringify({
        clientSessionId: this.clientSessionId,
        stateVectorBase64,
      }),
    )
  }

  private handleWsSnapshot(snap: WebSocketSnapshot): void {
    if (snap.userId && snap.userId !== this.lastWsSnapshot.userId) {
      this.clientSessionId = generateClientSessionId(snap.userId)
    }
    const prevConn = this.lastWsSnapshot.connectionState
    const prevAck = this.lastWsSnapshot.connectionId
    this.lastWsSnapshot = snap

    if (snap.connectionState === 'CONNECTED') {
      // Transition from initial CONNECTED (connectionId=null) to CONNECTION_ACK (connectionId!=null)
      // on the same socket should not re-issue duplicate /join requests for entries already joined.
      const isAckIdFillOnSameConnection =
        prevConn === 'CONNECTED' &&
        prevAck === null &&
        snap.connectionId !== null
      if (isAckIdFillOnSameConnection) {
        for (const entry of this.entries.values()) {
          if (entry.joinSentForConnectionId === 'connected') {
            entry.joinSentForConnectionId = snap.connectionId
          }
        }
      } else if (
        prevConn !== 'CONNECTED' ||
        (prevAck !== null && snap.connectionId !== prevAck)
      ) {
        for (const entry of this.entries.values()) {
          entry.joinSentForConnectionId = null
          entry.retryAttempt = 0
          void this.sendJoinForEntry(entry).then(() => {
            if (this.yjsManager.getPendingRetries(entry.fileId, entry.workspaceId).length > 0) {
              this.retryPendingUpdatesForEntry(entry, true)
              this.scheduleRetryWatchdog(entry)
            }
          })
        }
      }
    } else {
      for (const entry of this.entries.values()) {
        entry.joinSentForConnectionId = null
        this.emitDiagnostics(entry)
      }
    }
  }

  private handleTopicMessage(entry: ActiveYjsDocEntry, rawBody: string): void {
    if (this.disposed || !this.entries.has(entry.key)) return
    let msg: CrdtProtocolMessage
    try {
      msg = JSON.parse(rawBody) as CrdtProtocolMessage
    } catch {
      return
    }

    switch (msg.messageType) {
      case 'DOCUMENT_SYNC_RESPONSE': {
        if (
          msg.targetClientSessionId &&
          msg.targetClientSessionId !== this.clientSessionId
        ) {
          return
        }
        const synced = this.yjsManager.applyRecoverySync(msg, {
          readOnly: Boolean(entry.metadata.readOnly),
        })
        entry.syncedOnce = true
        entry.lastError = null
        entry.retryAttempt = 0
        entry.lastSyncedAt = new Date().toISOString()
        entry.lastSyncNote =
          synced.latestSequence > 0
            ? `Recovered Yjs state at seq #${synced.latestSequence}`
            : 'Synchronized with Yjs server'
        entry.cursorManager?.reconcilePositions()
        entry.selectionManager?.reconcilePositions()
        void this.checkpointEntryOffline(entry, true)
        this.retryPendingUpdatesForEntry(entry, false)
        const localAwareness = this.yjsManager.encodeLocalAwarenessBase64(
          entry.fileId,
          entry.workspaceId,
        )
        if (localAwareness) {
          this.publishLocalAwareness(entry.workspaceId, entry.fileId, localAwareness)
        }
        this.emitDiagnostics(entry)
        break
      }

      case 'DOCUMENT_SYNC_REQUEST': {
        if (
          !msg.stateVectorBase64 ||
          msg.clientSessionId === this.clientSessionId ||
          entry.metadata.readOnly
        ) {
          const awarenessSnapshot = this.yjsManager.encodeLocalAwarenessBase64(
            entry.fileId,
            entry.workspaceId,
          )
          if (awarenessSnapshot && msg.clientSessionId && msg.clientSessionId !== this.clientSessionId) {
            this.publishLocalAwareness(
              entry.workspaceId,
              entry.fileId,
              awarenessSnapshot,
              msg.clientSessionId,
            )
          }
          return
        }
        const awarenessSnapshot = this.yjsManager.encodeLocalAwarenessBase64(
          entry.fileId,
          entry.workspaceId,
        )
        if (awarenessSnapshot && msg.clientSessionId) {
          this.publishLocalAwareness(
            entry.workspaceId,
            entry.fileId,
            awarenessSnapshot,
            msg.clientSessionId,
          )
        }
        const diffUpdateBase64 = this.yjsManager.encodeDiffForStateVectorBase64(
          entry.fileId,
          msg.stateVectorBase64,
          entry.workspaceId,
        )
        if (!diffUpdateBase64) return
        const destination = `/app/workspaces/${entry.workspaceId}/crdt/${entry.fileId}/sync-response`
        this.wsClient.publishToDestination(
          destination,
          JSON.stringify({
            clientSessionId: this.clientSessionId,
            targetClientSessionId: msg.clientSessionId ?? '',
            diffUpdateBase64,
          }),
        )
        break
      }

      case 'AWARENESS_UPDATE': {
        if (msg.clientSessionId === this.clientSessionId) {
          return
        }
        if (
          msg.targetClientSessionId &&
          msg.targetClientSessionId !== this.clientSessionId
        ) {
          return
        }
        if (!msg.updatePayloadBase64) {
          return
        }
        this.yjsManager.applyRemoteAwarenessBase64(
          entry.workspaceId,
          entry.fileId,
          msg.updatePayloadBase64,
          {
            senderId: msg.senderId,
            senderUsername: msg.senderUsername,
            clientSessionId: msg.clientSessionId,
            cursorColor: msg.message,
          },
        )
        break
      }

      case 'DOCUMENT_UPDATE': {
        if (msg.clientSessionId === this.clientSessionId) {
          return
        }
        if (
          msg.targetClientSessionId &&
          msg.targetClientSessionId !== this.clientSessionId
        ) {
          return
        }
        if (!msg.updatePayloadBase64) return

        const applyStartMs = this.perfLogger.nowMs()
        const applied = this.yjsManager.applyRemoteUpdateBase64(
          entry.workspaceId,
          entry.fileId,
          msg.updatePayloadBase64,
          msg.sequence,
          msg.updateId,
        )
        if (applied) {
          this.perfLogger.recordRemoteApply(
            entry.key,
            msg.updateId,
            this.perfLogger.nowMs() - applyStartMs,
          )
          entry.receivedOperationCount += 1
          entry.remoteUpdatesSinceSnapshot += 1
          entry.syncedOnce = true
          entry.lastSyncedAt = new Date().toISOString()
          entry.cursorManager?.reconcilePositions()
          entry.selectionManager?.reconcilePositions()
          if (entry.remoteUpdatesSinceSnapshot >= SNAPSHOT_INTERVAL_UPDATES) {
            entry.remoteUpdatesSinceSnapshot = 0
            void this.checkpointEntryOffline(entry, true)
          }
          this.emitDiagnostics(entry)
        }
        break
      }

      case 'DOCUMENT_SYNC_COMPLETE': {
        if (
          msg.targetClientSessionId &&
          msg.targetClientSessionId !== this.clientSessionId
        ) {
          return
        }
        if (!msg.updateId) return

        const sentAt = entry.sendTimeByUpdateId.get(msg.updateId)
        entry.sendTimeByUpdateId.delete(msg.updateId)
        entry.rejectionCountByUpdateId.delete(msg.updateId)
        this.perfLogger.recordServerAck(entry.key, msg.updateId, msg.sequence ?? 0)
        if (typeof sentAt === 'number') {
          const rtt = Math.max(0, Date.now() - sentAt)
          entry.lastAckLatencyMs = rtt
          entry.ackLatencySamples.push(rtt)
          if (entry.ackLatencySamples.length > MAX_ACK_LATENCY_SAMPLES) {
            entry.ackLatencySamples.shift()
          }
        }

        const seq = msg.sequence ?? 0
        const snapVer = msg.snapshotVersion ?? 0
        const remaining = this.yjsManager.markUpdateAcknowledged(
          entry.fileId,
          msg.updateId,
          seq,
          snapVer,
          entry.workspaceId,
        )
        entry.syncedOnce = true
        entry.lastError = null
        entry.retryAttempt = 0
        entry.lastSyncedAt = new Date().toISOString()
        entry.lastSyncNote =
          remaining === 0
            ? `Persisted in MongoDB (seq #${seq})`
            : `${remaining} Yjs batch(es) awaiting acknowledgement`

        const userId = this.resolveUserId()
        const managed = this.yjsManager.getDocument(entry.fileId, entry.workspaceId)
        if (userId && this.offlineCoordinator.isStorageAvailable()) {
          void this.offlineCoordinator.confirmYjsUpdateSynced(
            userId,
            entry.workspaceId,
            entry.fileId,
            msg.updateId,
            seq,
            snapVer,
            remaining === 0 ? managed?.ydoc : undefined,
          )
        }

        if (msg.snapshotRecommended && !entry.metadata.readOnly) {
          const snap = this.yjsManager.encodeFullSnapshot(
            entry.fileId,
            entry.workspaceId,
          )
          if (snap) {
            this.wsClient.publishToDestination(
              `/app/workspaces/${entry.workspaceId}/crdt/${entry.fileId}/snapshot`,
              JSON.stringify({
                clientSessionId: this.clientSessionId,
                snapshotPayloadBase64: snap.snapshotPayloadBase64,
                stateVectorBase64: snap.stateVectorBase64,
                baseSequence: snap.baseSequence,
              }),
            )
          }
        }

        this.emitDiagnostics(entry)
        break
      }

      case 'SNAPSHOT_SAVED': {
        const managed = this.yjsManager.getDocument(entry.fileId, entry.workspaceId)
        if (managed) {
          if (typeof msg.snapshotVersion === 'number') {
            managed.latestSnapshotVersion = Math.max(
              managed.latestSnapshotVersion,
              msg.snapshotVersion,
            )
          }
          if (typeof msg.sequence === 'number') {
            managed.latestSequence = Math.max(managed.latestSequence, msg.sequence)
          }
        }
        entry.lastSyncNote = `Snapshot v${msg.snapshotVersion ?? 0} compacted`
        this.emitDiagnostics(entry)
        break
      }

      case 'DOCUMENT_RESTORED': {
        // Re-sync if remote content differs (e.g. restored when another peer had closed or empty state)
        const expected = msg.requiresSeedFromContent
        const current = this.yjsManager.getTextContent(entry.fileId, entry.workspaceId)
        if (
          typeof expected === 'string' &&
          expected !== current &&
          !this.yjsManager.hasUnacknowledgedUpdates(entry.fileId, entry.workspaceId)
        ) {
          entry.joinSentForConnectionId = null
          void this.sendJoinForEntry(entry)
        }
        break
      }

      case 'ERROR': {
        if (
          msg.targetClientSessionId &&
          msg.targetClientSessionId !== this.clientSessionId
        ) {
          return
        }
        entry.lastError = msg.message ?? 'Synchronization failed'
        const userId = this.resolveUserId()
        if (msg.errorCode === 'FORBIDDEN' && msg.updateId) {
          this.yjsManager.discardPendingUpdate(entry.fileId, msg.updateId, entry.workspaceId)
          if (userId && this.offlineCoordinator.isStorageAvailable()) {
            void this.offlineCoordinator.confirmYjsUpdateSynced(
              userId,
              entry.workspaceId,
              entry.fileId,
              msg.updateId,
              this.yjsManager.getDocument(entry.fileId, entry.workspaceId)?.latestSequence ?? 0,
              this.yjsManager.getDocument(entry.fileId, entry.workspaceId)?.latestSnapshotVersion ?? 0,
            )
          }
        } else if (msg.updateId) {
          entry.sendTimeByUpdateId.delete(msg.updateId)
          const rejections = (entry.rejectionCountByUpdateId.get(msg.updateId) ?? 0) + 1
          entry.rejectionCountByUpdateId.set(msg.updateId, rejections)
          if (
            msg.errorCode === 'INVALID_MESSAGE' &&
            rejections >= MAX_PERMANENT_REJECTIONS_PER_UPDATE
          ) {
            // Quarantine permanently malformed queued batch so valid edits aren't blocked forever
            entry.rejectionCountByUpdateId.delete(msg.updateId)
            this.yjsManager.discardPendingUpdate(entry.fileId, msg.updateId, entry.workspaceId)
            if (userId && this.offlineCoordinator.isStorageAvailable()) {
              void this.offlineCoordinator.markOperationFailed(
                userId,
                entry.workspaceId,
                entry.fileId,
                msg.updateId,
                entry.lastError,
              )
              void this.offlineCoordinator.confirmYjsUpdateSynced(
                userId,
                entry.workspaceId,
                entry.fileId,
                msg.updateId,
                this.yjsManager.getDocument(entry.fileId, entry.workspaceId)?.latestSequence ?? 0,
                this.yjsManager.getDocument(entry.fileId, entry.workspaceId)?.latestSnapshotVersion ?? 0,
              )
            }
          } else {
            if (userId && this.offlineCoordinator.isStorageAvailable()) {
              void this.offlineCoordinator.markOperationFailed(
                userId,
                entry.workspaceId,
                entry.fileId,
                msg.updateId,
                entry.lastError,
              )
            }
            this.scheduleRetryWatchdog(entry)
          }
        }
        this.emitDiagnostics(entry)
        break
      }

      default:
        break
    }
  }

  private publishLocalAwareness(
    workspaceId: string,
    fileId: string,
    awarenessPayloadBase64: string,
    targetClientSessionId?: string,
    removing = false,
  ): void {
    if (this.disposed || !awarenessPayloadBase64) return
    if (this.wsClient.getSnapshot().connectionState !== 'CONNECTED') return
    this.wsClient.publishToDestination(
      `/app/workspaces/${workspaceId}/crdt/${fileId}/awareness`,
      JSON.stringify({
        awarenessPayloadBase64,
        clientSessionId: this.clientSessionId,
        ...(targetClientSessionId ? { targetClientSessionId } : {}),
        ...(removing ? { removing: true } : {}),
      }),
    )
  }

  private broadcastAwarenessRemoval(workspaceId: string, fileId: string): void {
    const removalBase64 = this.yjsManager.clearLocalAwarenessAndEncodeRemoval(
      fileId,
      workspaceId,
    )
    if (removalBase64) {
      this.publishLocalAwareness(workspaceId, fileId, removalBase64, undefined, true)
    }
  }

  private async checkpointEntryOffline(
    entry: ActiveYjsDocEntry,
    markSyncedNow: boolean,
  ): Promise<void> {
    const userId = this.resolveUserId()
    const managed = this.yjsManager.getDocument(entry.fileId, entry.workspaceId)
    if (!userId || !managed || !this.offlineCoordinator.isStorageAvailable()) {
      return
    }
    try {
      await this.offlineCoordinator.checkpointYjsSnapshot({
        userId,
        workspaceId: entry.workspaceId,
        fileId: entry.fileId,
        name: entry.metadata.name ?? entry.fileId,
        path: entry.metadata.path ?? entry.fileId,
        language: entry.metadata.language ?? null,
        ydoc: managed.ydoc,
        serverSequence: managed.latestSequence,
        snapshotVersion: managed.latestSnapshotVersion,
        fileRevision: entry.metadata.revision ?? 0,
        markSyncedNow,
      })
    } catch (err) {
      if (err instanceof OfflineStorageException) {
        entry.localStorageError = err.message
      }
    }
  }

  private buildDiagnostics(entry: ActiveYjsDocEntry): DocumentDiagnosticsSnapshot {
    const managed = this.yjsManager.getDocument(entry.fileId, entry.workspaceId)
    const wsSnap = this.wsClient.getSnapshot()
    const conn = this.reconnectionMonitor.getSnapshot()

    const pendingAckCount = managed
      ? managed.pendingAckUpdates.size + (managed.bufferedUpdates.length > 0 ? 1 : 0)
      : 0

    let syncStatus: DocumentSyncStatus = 'synchronized'
    if (entry.recoveryRequired) {
      syncStatus = 'recovery_required'
    } else if (!conn.browserOnline || !conn.backendReachable) {
      syncStatus = 'offline'
    } else if (entry.lastError) {
      syncStatus = 'error'
    } else if (wsSnap.connectionState === 'RECONNECTING') {
      syncStatus = 'reconnecting'
    } else if (wsSnap.connectionState === 'CONNECTING') {
      syncStatus = 'connecting'
    } else if (wsSnap.connectionState !== 'CONNECTED') {
      syncStatus = 'disconnected'
    } else if (pendingAckCount > 0 || !entry.syncedOnce) {
      syncStatus = 'synchronizing'
    }

    return {
      documentKey: entry.key,
      workspaceId: entry.workspaceId,
      fileId: entry.fileId,
      replicaId: this.clientSessionId,
      syncStatus,
      connectionState: wsSnap.connectionState,
      pendingAckCount,
      pendingDependencyCount: 0,
      receivedOperationCount: entry.receivedOperationCount,
      appliedOperationCount: entry.appliedOperationCount,
      visibleLength: managed?.ytext.length ?? 0,
      totalElementCount: managed?.ytext.length ?? 0,
      lastServerSequence: managed?.latestSequence ?? 0,
      lastError: entry.lastError,
      lastSyncNote: entry.lastSyncNote,
      lastSyncedAt: entry.lastSyncedAt,
      localStorageError: entry.localStorageError,
      recoveryRequired: entry.recoveryRequired,
      lastAckLatencyMs: entry.lastAckLatencyMs,
      p95AckLatencyMs: computeP95(entry.ackLatencySamples),
    }
  }

  private emitDiagnostics(entry: ActiveYjsDocEntry): void {
    const snap = this.buildDiagnostics(entry)
    this.onDiagnosticsChange?.(snap)
    const listeners = this.docListeners.get(entry.key)
    if (listeners) {
      for (const listener of listeners) {
        listener(snap)
      }
    }
    if (entry.key === this.activeDocumentKey) {
      for (const listener of this.activeListeners) {
        listener(snap)
      }
    }
  }
}
