import type { CrdtOperation, MonacoTextModelLike } from '../crdt'
import {
  defaultOfflineCoordinator,
  defaultReconnectionMonitor,
  OfflineStorageException,
  type OfflinePersistenceCoordinator,
  type OfflineReconnectionMonitor,
} from '../offline'
import { refreshAccessTokenSingleFlight } from '../services/apiClient'
import { useAuthStore } from '../store/authStore'
import type {
  ConnectionState,
  CursorBroadcastPayload,
  DocumentOperationAckPayload,
  DocumentOperationBatchAckPayload,
  DocumentOperationBatchPayload,
  DocumentOperationPayload,
  DocumentSyncResponsePayload,
  DocumentViewersUpdatedPayload,
  RoomEventPayload,
  SelectionBroadcastPayload,
  UserLeftPresencePayload,
  WebSocketClient,
  WsErrorPayload,
} from '../websocket'
import { CollaborationEventHub, type ActiveDocumentListener, type DiagnosticsListener } from './CollaborationEvents'
import type { DocumentDiagnosticsSnapshot } from './CollaborationTypes'
import { CollaborativeClientDocumentSession } from './DocumentSession'
import { DocumentSyncService } from './DocumentSyncService'
import { MonacoCollaborationAdapter } from './adapters/MonacoCollaborationAdapter'
import { CursorManager, type CursorCapableEditor } from './cursor/CursorManager'
import { SelectionManager, type SelectionCapableEditor } from './selection/SelectionManager'

export type CollaborativeEditorLike = CursorCapableEditor & SelectionCapableEditor

export interface OpenDocumentMetadata {
  name?: string
  path?: string
  language?: string | null
  revision?: number
}

export interface CollaborationManagerOptions {
  offlineCoordinator?: OfflinePersistenceCoordinator
  reconnectionMonitor?: OfflineReconnectionMonitor
  userIdProvider?: () => string | null
  ensureOnlineAuth?: () => Promise<boolean>
}

const REPLAY_BATCH_SIZE = 100
const BATCH_WIRE_THRESHOLD = 16
const MAX_LATENCY_SAMPLES = 256
const IDB_ACK_SNAPSHOT_INTERVAL = 25

async function defaultEnsureOnlineAuth(): Promise<boolean> {
  const auth = useAuthStore.getState()
  if (!auth.isOfflineSession && auth.status === 'authenticated') {
    return true
  }
  if (auth.isOfflineSession && !auth.accessToken) {
    const refreshed = await refreshAccessTokenSingleFlight()
    return Boolean(refreshed)
  }
  return auth.status === 'authenticated' && Boolean(auth.accessToken)
}

/**
 * Coordinates open collaborative document sessions, room joins/rejoins,
 * remote CRDT routing, file switching isolation, IndexedDB offline persistence,
 * and Monaco adapter bindings.
 */
export class CollaborationManager {
  private readonly wsClient: WebSocketClient
  private readonly syncService: DocumentSyncService
  private readonly hub = new CollaborationEventHub()
  private readonly offlineCoordinator: OfflinePersistenceCoordinator
  private readonly reconnectionMonitor: OfflineReconnectionMonitor
  private readonly userIdProvider: () => string | null
  private readonly ensureOnlineAuth: () => Promise<boolean>

  private readonly sessions = new Map<string, CollaborativeClientDocumentSession>()
  private readonly boundAdapters = new Map<string, MonacoCollaborationAdapter>()
  private readonly cursorManagers = new Map<string, CursorManager>()
  private readonly selectionManagers = new Map<string, SelectionManager>()
  private readonly syncedOnCurrentConnection = new Set<string>()
  private readonly selfViewingDocs = new Set<string>()
  private readonly bufferedCursorsByDoc = new Map<string, Map<string, CursorBroadcastPayload>>()
  private readonly bufferedSelectionsByDoc = new Map<string, Map<string, SelectionBroadcastPayload>>()
  private readonly idbQueueByDoc = new Map<string, Promise<void>>()
  private readonly hydratePromiseByDoc = new Map<string, Promise<void>>()
  private readonly resolvedReplicaIdByUser = new Map<string, string>()

  private readonly hydratedCacheCheckDocs = new Set<string>()
  private readonly opSentAtMsByOpId = new Map<string, number>()
  private readonly ackLatencySamplesMs: number[] = []
  private lastAckLatencyMs: number | null = null
  private ackedSinceSnapshotCount = 0

  private activeDocumentKey: string | null = null
  private currentWorkspaceId: string | null = null
  private previousConnectionState: ConnectionState = 'DISCONNECTED'
  private previousBackendReachable = true
  private recoveryInFlight: Promise<void> | null = null
  private readonly clientUnsubs: Array<() => void> = []
  private disposed = false

  constructor(wsClient: WebSocketClient, options: CollaborationManagerOptions = {}) {
    this.wsClient = wsClient
    this.offlineCoordinator = options.offlineCoordinator ?? defaultOfflineCoordinator
    this.reconnectionMonitor = options.reconnectionMonitor ?? defaultReconnectionMonitor
    this.userIdProvider =
      options.userIdProvider ??
      (() => this.wsClient.getSnapshot().userId ?? useAuthStore.getState().user?.id ?? null)
    this.ensureOnlineAuth = options.ensureOnlineAuth ?? defaultEnsureOnlineAuth
    this.syncService = new DocumentSyncService(wsClient, {
      onSyncResponse: (payload) => this.handleSyncResponse(payload),
      onRemoteOperation: (payload) => this.handleRemoteOperation(payload),
      onRemoteOperationBatch: (payload) => this.handleRemoteOperationBatch(payload),
      onOperationAck: (payload) => this.handleOperationAck(payload),
      onOperationBatchAck: (payload) => this.handleOperationBatchAck(payload),
      onDocumentError: (roomId, error) => this.handleProtocolError(roomId, error),
    })

    const initialSnapshot = wsClient.getSnapshot()
    this.previousConnectionState = initialSnapshot.connectionState
    const initialConnectivity = this.reconnectionMonitor.getSnapshot()
    this.previousBackendReachable =
      initialConnectivity.browserOnline && initialConnectivity.backendReachable

    this.clientUnsubs.push(
      this.offlineCoordinator.onStorageError((err) => {
        for (const session of this.sessions.values()) {
          session.setLocalStorageError(err.message)
          this.emitDiagnostics(session)
        }
      }),
      this.reconnectionMonitor.subscribe((conn) => {
        this.handleConnectivityMonitorChange(conn.browserOnline, conn.backendReachable, conn.lastError)
      }),
      wsClient.subscribeSnapshot((snapshot) => {
        this.handleWebSocketStateChange(snapshot.connectionState, snapshot.lastError?.message ?? null)
      }),
      wsClient.subscribeMessageType('ROOM_JOINED', (env) => {
        const roomPayload = env.payload as unknown as RoomEventPayload | undefined
        const joinedRoomId = roomPayload?.roomId ?? env.roomId
        if (joinedRoomId) {
          this.syncSessionsForRoom(joinedRoomId)
        }
      }),
      wsClient.subscribeMessageType('DOCUMENT_VIEWERS_UPDATED', (env) => {
        const payload = env.payload as unknown as DocumentViewersUpdatedPayload | undefined
        if (!payload?.workspaceId || !payload?.documentId) return
        const docKey = `${payload.workspaceId}:${payload.documentId}`
        const activeUserIds = new Set((payload.viewers ?? []).map((v) => v.userId))
        const selfUserId = this.wsClient.getSnapshot().userId ?? this.userIdProvider()
        if (selfUserId && activeUserIds.has(selfUserId)) {
          this.selfViewingDocs.add(docKey)
        } else {
          this.selfViewingDocs.delete(docKey)
        }
        const curMap = this.bufferedCursorsByDoc.get(docKey)
        if (curMap) {
          for (const [connId, c] of curMap.entries()) {
            if (!activeUserIds.has(c.userId)) curMap.delete(connId)
          }
        }
        const selMap = this.bufferedSelectionsByDoc.get(docKey)
        if (selMap) {
          for (const [connId, s] of selMap.entries()) {
            if (!activeUserIds.has(s.userId)) selMap.delete(connId)
          }
        }
      }),
      wsClient.subscribeMessageType('CURSOR_BROADCAST', (env) => {
        const payload = env.payload as unknown as CursorBroadcastPayload | undefined
        if (!payload?.workspaceId || !payload?.documentId || !payload?.connectionId) return
        const docKey = `${payload.workspaceId}:${payload.documentId}`
        let map = this.bufferedCursorsByDoc.get(docKey)
        if (!payload.active) {
          map?.delete(payload.connectionId)
          return
        }
        if (!map) {
          map = new Map()
          this.bufferedCursorsByDoc.set(docKey, map)
        }
        map.set(payload.connectionId, payload)
      }),
      wsClient.subscribeMessageType('SELECTION_BROADCAST', (env) => {
        const payload = env.payload as unknown as SelectionBroadcastPayload | undefined
        if (!payload?.workspaceId || !payload?.documentId || !payload?.connectionId) return
        const docKey = `${payload.workspaceId}:${payload.documentId}`
        let map = this.bufferedSelectionsByDoc.get(docKey)
        if (!payload.active || payload.empty) {
          map?.delete(payload.connectionId)
          return
        }
        if (!map) {
          map = new Map()
          this.bufferedSelectionsByDoc.set(docKey, map)
        }
        map.set(payload.connectionId, payload)
      }),
      wsClient.subscribeMessageType('USER_LEFT', (env) => {
        const payload = env.payload as unknown as UserLeftPresencePayload | undefined
        if (!payload?.workspaceId || !payload?.connectionId) return
        const prefix = `${payload.workspaceId}:`
        for (const [docKey, map] of this.bufferedCursorsByDoc.entries()) {
          if (docKey.startsWith(prefix)) map.delete(payload.connectionId)
        }
        for (const [docKey, map] of this.bufferedSelectionsByDoc.entries()) {
          if (docKey.startsWith(prefix)) map.delete(payload.connectionId)
        }
      }),
      wsClient.subscribeMessageType('PRESENCE_ERROR', (env) => {
        const err = env.payload as unknown as WsErrorPayload | undefined
        if (err?.code === 'NOT_VIEWING_DOCUMENT' || err?.code === 'NOT_IN_ROOM_PRESENCE') {
          if (env.roomId) {
            const prefix = `${env.roomId}:`
            for (const docKey of Array.from(this.selfViewingDocs)) {
              if (docKey.startsWith(prefix)) {
                this.selfViewingDocs.delete(docKey)
              }
            }
          } else {
            this.selfViewingDocs.clear()
          }
        }
      }),
    )
  }

  public startWorkspaceSession(workspaceId: string): void {
    this.currentWorkspaceId = workspaceId
    this.reconnectionMonitor.start()
    const userId = this.userIdProvider()
    if (userId && this.offlineCoordinator.isStorageAvailable()) {
      void this.getOrResolveUserReplicaId(userId)
    }

    const connectivity = this.reconnectionMonitor.getSnapshot()
    if (!connectivity.browserOnline || !connectivity.backendReachable) {
      this.wsClient.joinRoom(workspaceId)
      return
    }

    this.wsClient.connect()
    this.wsClient.joinRoom(workspaceId)
  }

  public openDocument(
    workspaceId: string,
    fileId: string,
    fileMeta?: OpenDocumentMetadata,
  ): CollaborativeClientDocumentSession {
    const key = `${workspaceId}:${fileId}`
    let session = this.sessions.get(key)
    const connState = this.wsClient.getSnapshot().connectionState
    const connectivity = this.reconnectionMonitor.getSnapshot()
    const isOffline = !connectivity.browserOnline || !connectivity.backendReachable
    const userId = this.userIdProvider()
    const cachedUserReplica = userId ? this.resolvedReplicaIdByUser.get(userId) : undefined
    const defaultReplicaId =
      cachedUserReplica ?? this.wsClient.getSnapshot().connectionId ?? `pending-${fileId}`

    const isNewlyCreated = !session
    if (!session) {
      session = new CollaborativeClientDocumentSession(workspaceId, fileId, defaultReplicaId)
      this.sessions.set(key, session)
    }
    if (fileMeta) {
      session.setFileMetadata(fileMeta)
    }

    this.activeDocumentKey = key
    if (session.getSyncStatus() !== 'recovery_required') {
      session.setSyncStatus(
        isOffline
          ? 'offline'
          : connState === 'CONNECTED'
            ? 'synchronizing'
            : connState === 'RECONNECTING'
              ? 'reconnecting'
              : 'connecting',
        connState,
        null,
        isOffline
          ? 'Offline — working from local browser storage'
          : 'Waiting for initial document snapshot',
      )
    }
    this.emitDiagnostics(session)

    if (isNewlyCreated && userId && this.offlineCoordinator.isStorageAvailable()) {
      const hydrateTask = this.hydrateFromOfflineStore(session, userId)
      this.hydratePromiseByDoc.set(key, hydrateTask)
    }

    if (connState === 'CONNECTED' && !isOffline) {
      const snap = this.wsClient.getSnapshot()
      if (!snap.joinedRooms.includes(workspaceId) && !snap.intendedRooms.includes(workspaceId)) {
        this.wsClient.joinRoom(workspaceId)
      }
      if (this.wsClient.getSnapshot().joinedRooms.includes(workspaceId)) {
        this.requestDocumentSync(session)
      }
    }

    return session
  }

  public async retrySyncNow(): Promise<void> {
    if (this.disposed) return
    const reachable = await this.reconnectionMonitor.verifyBackendNow()
    if (!reachable || this.disposed) {
      return
    }
    await this.recoverConnectivity()
    if (this.disposed || this.wsClient.getSnapshot().connectionState !== 'CONNECTED') {
      return
    }
    for (const session of this.sessions.values()) {
      if (session.tracker.getPendingCount() > 0 || !this.syncedOnCurrentConnection.has(session.documentKey)) {
        this.requestDocumentSync(session)
      }
    }
  }

  public setActiveDocument(workspaceId: string, fileId: string | null): void {
    this.activeDocumentKey = fileId ? `${workspaceId}:${fileId}` : null
    if (!this.activeDocumentKey) {
      this.hub.emitActive(null)
      return
    }
    const session = this.sessions.get(this.activeDocumentKey)
    this.hub.emitActive(session ? session.getDiagnosticsSnapshot() : null)
  }

  public bindMonacoModel(
    workspaceId: string,
    fileId: string,
    model: MonacoTextModelLike,
    editor?: CollaborativeEditorLike,
  ): MonacoCollaborationAdapter {
    const key = `${workspaceId}:${fileId}`
    this.unbindMonacoModel(workspaceId, fileId)

    const session =
      this.sessions.get(key) ?? this.openDocument(workspaceId, fileId)

    const adapter = new MonacoCollaborationAdapter(session, model, {
      onLocalOperationsGenerated: (operations) => {
        this.sendOperations(session, operations)
      },
    })
    this.boundAdapters.set(key, adapter)

    if (editor) {
      const cursorManager = new CursorManager({
        workspaceId,
        documentId: fileId,
        getDocument: () => session.crdtSession.document,
        model,
        editor,
        wsClient: this.wsClient,
        isDocumentViewReady: () => this.selfViewingDocs.has(key),
      })
      const selectionManager = new SelectionManager({
        workspaceId,
        documentId: fileId,
        getDocument: () => session.crdtSession.document,
        model,
        editor,
        wsClient: this.wsClient,
        isDocumentViewReady: () => this.selfViewingDocs.has(key),
      })
      this.cursorManagers.set(key, cursorManager)
      this.selectionManagers.set(key, selectionManager)

      // Hydrate any peer cursors/selections that arrived while Monaco was still mounting
      const bufferedCursors = this.bufferedCursorsByDoc.get(key)
      if (bufferedCursors) {
        for (const payload of bufferedCursors.values()) {
          cursorManager.applyBufferedCursor(payload)
        }
      }
      const bufferedSelections = this.bufferedSelectionsByDoc.get(key)
      if (bufferedSelections) {
        for (const payload of bufferedSelections.values()) {
          selectionManager.applyBufferedSelection(payload)
        }
      }
      if (this.selfViewingDocs.has(key)) {
        cursorManager.publishCurrentCursor(true)
        selectionManager.publishCurrentSelection(true)
      }
    }

    this.emitDiagnostics(session)
    return adapter
  }

  public unbindMonacoModel(workspaceId: string, fileId: string): void {
    const key = `${workspaceId}:${fileId}`
    const cursorManager = this.cursorManagers.get(key)
    if (cursorManager) {
      cursorManager.dispose()
      this.cursorManagers.delete(key)
    }
    const selectionManager = this.selectionManagers.get(key)
    if (selectionManager) {
      selectionManager.dispose()
      this.selectionManagers.delete(key)
    }
    const adapter = this.boundAdapters.get(key)
    if (adapter) {
      adapter.dispose()
      this.boundAdapters.delete(key)
    }
  }

  public closeDocument(workspaceId: string, fileId: string): void {
    const key = `${workspaceId}:${fileId}`
    this.unbindMonacoModel(workspaceId, fileId)
    this.sessions.delete(key)
    if (this.wsClient.getSnapshot().connectionState === 'CONNECTED') {
      this.syncService.leaveDocument(workspaceId, fileId)
    }
    if (this.activeDocumentKey === key) {
      this.activeDocumentKey = null
      this.hub.emitActive(null)
    }
  }

  public getVisibleText(workspaceId: string, fileId: string): string | null {
    const session = this.sessions.get(`${workspaceId}:${fileId}`)
    return session ? session.crdtSession.getVisibleText() : null
  }

  public getDiagnostics(workspaceId: string, fileId: string): DocumentDiagnosticsSnapshot | null {
    const session = this.sessions.get(`${workspaceId}:${fileId}`)
    return session ? session.getDiagnosticsSnapshot() : null
  }

  public getActiveDiagnostics(): DocumentDiagnosticsSnapshot | null {
    if (!this.activeDocumentKey) {
      return null
    }
    const session = this.sessions.get(this.activeDocumentKey)
    return session ? session.getDiagnosticsSnapshot() : null
  }

  public subscribeDocumentDiagnostics(
    workspaceId: string,
    fileId: string,
    listener: DiagnosticsListener,
  ): () => void {
    return this.hub.onDocumentDiagnostics(`${workspaceId}:${fileId}`, listener)
  }

  public subscribeActiveDiagnostics(listener: ActiveDocumentListener): () => void {
    return this.hub.onActiveDiagnostics(listener)
  }

  public dispose(): void {
    if (this.disposed) {
      return
    }
    this.disposed = true
    while (this.clientUnsubs.length > 0) {
      this.clientUnsubs.pop()?.()
    }
    this.syncedOnCurrentConnection.clear()
    this.selfViewingDocs.clear()
    this.bufferedCursorsByDoc.clear()
    this.bufferedSelectionsByDoc.clear()
    this.hydratePromiseByDoc.clear()
    this.idbQueueByDoc.clear()
    this.opSentAtMsByOpId.clear()
    this.hydratedCacheCheckDocs.clear()
    this.syncService.dispose()

    for (const [key, cursorManager] of this.cursorManagers.entries()) {
      cursorManager.dispose()
      this.cursorManagers.delete(key)
    }
    for (const [key, selectionManager] of this.selectionManagers.entries()) {
      selectionManager.dispose()
      this.selectionManagers.delete(key)
    }
    for (const [key, adapter] of this.boundAdapters.entries()) {
      adapter.dispose()
      this.boundAdapters.delete(key)
    }
    for (const session of this.sessions.values()) {
      if (this.wsClient.getSnapshot().connectionState === 'CONNECTED') {
        this.syncService.leaveDocument(session.workspaceId, session.fileId)
      }
    }
    this.sessions.clear()
    this.activeDocumentKey = null
    this.hub.emitActive(null)
  }

  private handleConnectivityMonitorChange(
    browserOnline: boolean,
    backendReachable: boolean,
    lastError: string | null,
  ): void {
    if (this.disposed) return
    const wasReachable = this.previousBackendReachable
    const nowReachable = browserOnline && backendReachable
    this.previousBackendReachable = nowReachable
    const wsState = this.wsClient.getSnapshot().connectionState

    if (!nowReachable) {
      for (const session of this.sessions.values()) {
        if (session.getSyncStatus() !== 'recovery_required') {
          session.setSyncStatus(
            'offline',
            wsState,
            lastError ?? (!browserOnline ? 'Network disconnected' : 'Backend unreachable'),
            'Offline — local changes saved in browser',
          )
          this.emitDiagnostics(session)
        }
      }
      return
    }

    if (!wasReachable || this.hasSessionsNeedingRecovery()) {
      void this.recoverConnectivity()
    }
  }

  private hasSessionsNeedingRecovery(): boolean {
    if (this.sessions.size === 0) return false
    const wsState = this.wsClient.getSnapshot().connectionState
    if (wsState !== 'CONNECTED') return true
    for (const session of this.sessions.values()) {
      if (session.tracker.getPendingCount() > 0 && session.getSyncStatus() === 'offline') {
        return true
      }
    }
    return false
  }

  private async recoverConnectivity(): Promise<void> {
    if (this.recoveryInFlight) {
      return this.recoveryInFlight
    }
    this.recoveryInFlight = (async () => {
      if (this.disposed) return
      const authReady = await this.ensureOnlineAuth()
      if (!authReady || this.disposed) {
        return
      }
      const wsState = this.wsClient.getSnapshot().connectionState
      if (wsState !== 'CONNECTED') {
        this.wsClient.connect()
        return
      }
      for (const session of this.sessions.values()) {
        const snap = this.wsClient.getSnapshot()
        if (!snap.joinedRooms.includes(session.workspaceId) && !snap.intendedRooms.includes(session.workspaceId)) {
          this.wsClient.joinRoom(session.workspaceId)
        }
        if (this.wsClient.getSnapshot().joinedRooms.includes(session.workspaceId)) {
          this.requestDocumentSync(session)
        }
      }
    })().finally(() => {
      this.recoveryInFlight = null
    })
    return this.recoveryInFlight
  }

  private handleWebSocketStateChange(
    nextState: ConnectionState,
    transportError: string | null,
  ): void {
    const becameConnected =
      nextState === 'CONNECTED' && this.previousConnectionState !== 'CONNECTED'
    this.previousConnectionState = nextState
    const wsSnap = this.wsClient.getSnapshot()
    const connectivity = this.reconnectionMonitor.getSnapshot()
    const isOffline = !connectivity.browserOnline || !connectivity.backendReachable

    if (nextState !== 'CONNECTED') {
      this.syncedOnCurrentConnection.clear()
      this.selfViewingDocs.clear()
    }

    if (nextState === 'CONNECTED') {
      this.reconnectionMonitor.markBackendReachable()
    } else if (nextState === 'FAILED') {
      this.reconnectionMonitor.markBackendUnreachable(
        transportError ?? 'WebSocket connection retries exhausted',
      )
    }

    for (const session of this.sessions.values()) {
      if (session.getSyncStatus() === 'recovery_required') {
        this.emitDiagnostics(session)
        continue
      }
      if (nextState === 'CONNECTED') {
        if (becameConnected) {
          session.setSyncStatus('synchronizing', nextState, null, 'Re-synchronizing open document')
          if (!wsSnap.joinedRooms.includes(session.workspaceId)) {
            if (!wsSnap.intendedRooms.includes(session.workspaceId)) {
              this.wsClient.joinRoom(session.workspaceId)
            }
          }
          if (this.wsClient.getSnapshot().joinedRooms.includes(session.workspaceId)) {
            this.requestDocumentSync(session)
          }
        }
      } else if (isOffline) {
        session.setSyncStatus(
          'offline',
          nextState,
          transportError,
          'Offline — working from local browser storage',
        )
      } else if (nextState === 'RECONNECTING') {
        session.setSyncStatus('reconnecting', nextState, transportError)
      } else if (nextState === 'FAILED') {
        session.setSyncStatus('error', nextState, transportError ?? 'WebSocket connection failed')
      } else if (nextState === 'DISCONNECTED') {
        session.setSyncStatus('disconnected', nextState, transportError)
      } else {
        session.setSyncStatus('connecting', nextState, null)
      }
      this.emitDiagnostics(session)
    }

    if (
      becameConnected &&
      this.currentWorkspaceId &&
      !wsSnap.joinedRooms.includes(this.currentWorkspaceId) &&
      !wsSnap.intendedRooms.includes(this.currentWorkspaceId)
    ) {
      this.wsClient.joinRoom(this.currentWorkspaceId)
    }
  }

  private syncSessionsForRoom(roomId: string): void {
    if (this.disposed || this.wsClient.getSnapshot().connectionState !== 'CONNECTED') {
      return
    }
    for (const session of this.sessions.values()) {
      if (
        session.workspaceId === roomId &&
        !this.syncedOnCurrentConnection.has(session.documentKey)
      ) {
        this.requestDocumentSync(session)
      }
    }
  }

  private handleSyncResponse(payload: DocumentSyncResponsePayload): void {
    if (!payload?.documentId || !payload?.workspaceId) {
      return
    }
    const key = `${payload.workspaceId}:${payload.documentId}`
    const session = this.sessions.get(key)
    if (!session) {
      return
    }

    const reconciled = session.reconcileServerSnapshot(
      payload.snapshotJson,
      payload.replicaId,
      payload.serverSequence,
      payload.note,
    )

    const adapter = this.boundAdapters.get(key)
    if (adapter) {
      if (reconciled.isInitialHydration) {
        adapter.syncModelFromDocument()
      } else if (reconciled.deltas.length > 0) {
        adapter.applyVisibleDeltas(reconciled.deltas)
      }
      this.refreshCursorAndSelectionVisuals(key)
    }

    const userId = this.userIdProvider()
    if (userId && this.offlineCoordinator.isStorageAvailable()) {
      const meta = session.getFileMetadata()
      void this.enqueueIdbTask(key, async () => {
        if (reconciled.confirmedOperationIds.length > 0) {
          await this.offlineCoordinator.confirmOperationsSynced(
            userId,
            session.workspaceId,
            session.fileId,
            reconciled.confirmedOperationIds,
            payload.serverSequence,
          )
        }
        await this.offlineCoordinator.checkpointDocumentSnapshot({
          userId,
          workspaceId: session.workspaceId,
          fileId: session.fileId,
          name: meta.name,
          path: meta.path,
          language: meta.language,
          crdtSession: session.crdtSession,
          serverSequence: payload.serverSequence,
          fileRevision: meta.revision,
          markSyncedNow:
            reconciled.retryOperations.length === 0 && session.tracker.getPendingCount() === 0,
        })
      })
    }

    if (reconciled.retryOperations.length > 0) {
      this.sendOperations(session, reconciled.retryOperations, false)
    }

    this.emitDiagnostics(session)
  }

  private handleRemoteOperation(payload: DocumentOperationPayload): void {
    if (!payload?.documentId || !payload?.operation) {
      return
    }
    this.applyRemoteOperationsBatch(payload.documentId, [payload.operation], payload.serverSequence)
  }

  private handleRemoteOperationBatch(payload: DocumentOperationBatchPayload): void {
    if (!payload?.documentId || !payload?.operations?.length) {
      return
    }
    this.applyRemoteOperationsBatch(payload.documentId, payload.operations, payload.serverSequence)
  }

  private applyRemoteOperationsBatch(
    documentId: string,
    operations: readonly CrdtOperation[],
    serverSequence?: number,
  ): void {
    const matchingKey = this.findKeyByFileId(documentId)
    if (!matchingKey) {
      return
    }
    const session = this.sessions.get(matchingKey)
    if (!session) {
      return
    }

    const deltas: import('../crdt').VisibleTextDelta[] = []
    for (const op of operations) {
      const outcome = session.applyRemoteOperation(op, serverSequence)
      if (outcome.appliedDeltas.length > 0) {
        deltas.push(...outcome.appliedDeltas)
      }
    }

    const adapter = this.boundAdapters.get(matchingKey)
    if (adapter && deltas.length > 0) {
      adapter.applyVisibleDeltas(deltas)
      this.refreshCursorAndSelectionVisuals(matchingKey)
    }
    const userId = this.userIdProvider()
    if (
      userId &&
      this.offlineCoordinator.isStorageAvailable() &&
      typeof serverSequence === 'number' &&
      (operations.length > 1 || serverSequence % 10 === 0)
    ) {
      const meta = session.getFileMetadata()
      void this.enqueueIdbTask(matchingKey, async () => {
        await this.offlineCoordinator.checkpointDocumentSnapshot({
          userId,
          workspaceId: session.workspaceId,
          fileId: session.fileId,
          name: meta.name,
          path: meta.path,
          language: meta.language,
          crdtSession: session.crdtSession,
          serverSequence: serverSequence ?? session.getDiagnosticsSnapshot().lastServerSequence,
          fileRevision: meta.revision,
        })
      })
    }
    this.emitDiagnostics(session)
  }

  private handleOperationAck(payload: DocumentOperationAckPayload): void {
    if (!payload?.documentId || !payload?.operationId) {
      return
    }
    this.processServerAckBatch(
      payload.documentId,
      [payload.operationId],
      payload.status,
      payload.serverSequence,
      payload.note,
      payload.persisted ?? true,
    )
  }

  private handleOperationBatchAck(payload: DocumentOperationBatchAckPayload): void {
    if (!payload?.documentId || !payload?.operationIds?.length) {
      return
    }
    this.processServerAckBatch(
      payload.documentId,
      payload.operationIds,
      payload.status,
      payload.serverSequence,
      payload.note,
      payload.persisted ?? true,
    )
  }

  private processServerAckBatch(
    documentId: string,
    operationIds: readonly string[],
    status: string,
    serverSequence: number,
    note: string | null,
    persisted: boolean,
  ): void {
    const key = this.findKeyByFileId(documentId)
    if (!key) {
      return
    }
    const session = this.sessions.get(key)
    if (!session) {
      return
    }

    const nowMs = Date.now()
    for (const opId of operationIds) {
      const sentAt = this.opSentAtMsByOpId.get(opId)
      if (sentAt !== undefined) {
        this.opSentAtMsByOpId.delete(opId)
        this.recordAckLatency(Math.max(0, nowMs - sentAt))
      }
    }

    session.applyServerAckBatch(
      operationIds,
      status,
      serverSequence,
      note,
      persisted,
    )

    const userId = this.userIdProvider()
    if (userId && this.offlineCoordinator.isStorageAvailable() && status !== 'PENDING_DEPENDENCY') {
      const accepted =
        (status === 'ACCEPTED_AND_ROUTED' || status === 'DUPLICATE_IGNORED') &&
        persisted
      let shouldExportSnapshot = false
      if (accepted) {
        this.ackedSinceSnapshotCount += operationIds.length
        if (
          session.tracker.getPendingCount() === 0 ||
          this.ackedSinceSnapshotCount >= IDB_ACK_SNAPSHOT_INTERVAL
        ) {
          this.ackedSinceSnapshotCount = 0
          shouldExportSnapshot = true
        }
      }
      void this.enqueueIdbTask(key, async () => {
        if (accepted) {
          await this.offlineCoordinator.confirmOperationsSynced(
            userId,
            session.workspaceId,
            session.fileId,
            operationIds,
            serverSequence,
            shouldExportSnapshot ? session.crdtSession : undefined,
          )
        } else {
          await this.offlineCoordinator.markOperationsFailed(
            userId,
            session.workspaceId,
            session.fileId,
            operationIds,
            note ?? 'Server persistence rejected or failed',
          )
        }
      })
    }

    this.emitDiagnostics(session)
  }

  private handleProtocolError(roomId: string | null, error: WsErrorPayload): void {
    for (const session of this.sessions.values()) {
      if (!roomId || session.workspaceId === roomId) {
        session.setSyncStatus(
          error.recoverable ? session.getSyncStatus() : 'error',
          this.wsClient.getSnapshot().connectionState,
          `${error.code}: ${error.message}`,
        )
        this.emitDiagnostics(session)
      }
    }
  }

  private requestDocumentSync(session: CollaborativeClientDocumentSession): void {
    const pendingHydrate = this.hydratePromiseByDoc.get(session.documentKey)
    if (pendingHydrate) {
      void pendingHydrate.then(() => {
        if (
          this.disposed ||
          !this.sessions.has(session.documentKey) ||
          this.wsClient.getSnapshot().connectionState !== 'CONNECTED'
        ) {
          return
        }
        this.dispatchDocumentSyncRequest(session)
      })
      return
    }
    this.dispatchDocumentSyncRequest(session)
  }

  private dispatchDocumentSyncRequest(session: CollaborativeClientDocumentSession): void {
    this.syncedOnCurrentConnection.add(session.documentKey)
    const userId = this.userIdProvider()
    const userReplica = userId ? this.resolvedReplicaIdByUser.get(userId) : undefined
    const replicaId =
      userReplica ?? this.wsClient.getSnapshot().connectionId ?? session.getReplicaId()
    const versionVector = session.crdtSession.replicaManager.getVersionVectorSnapshot()
    this.syncService.requestSync(
      session.workspaceId,
      session.fileId,
      replicaId,
      versionVector,
    )
  }

  private sendOperations(
    session: CollaborativeClientDocumentSession,
    operations: readonly CrdtOperation[],
    persistToIndexedDb = true,
  ): void {
    if (operations.length === 0) {
      return
    }
    const connState = this.wsClient.getSnapshot().connectionState
    const connectivity = this.reconnectionMonitor.getSnapshot()
    const isOffline =
      connState !== 'CONNECTED' || !connectivity.browserOnline || !connectivity.backendReachable

    session.setSyncStatus(
      isOffline ? 'offline' : 'synchronizing',
      connState,
      null,
      isOffline ? 'Offline — local changes saved in browser' : null,
    )

    const userId = this.userIdProvider()
    if (persistToIndexedDb && userId && this.offlineCoordinator.isStorageAvailable()) {
      const meta = session.getFileMetadata()
      const diag = session.getDiagnosticsSnapshot()
      void this.enqueueIdbTask(session.documentKey, async () => {
        try {
          await this.offlineCoordinator.persistLocalOperations({
            userId,
            workspaceId: session.workspaceId,
            fileId: session.fileId,
            name: meta.name,
            path: meta.path,
            language: meta.language,
            operations,
            crdtSession: session.crdtSession,
            serverSequence: diag.lastServerSequence,
            fileRevision: meta.revision,
          })
        } catch (err) {
          session.setLocalStorageError(
            err instanceof OfflineStorageException
              ? err.message
              : 'Failed to persist edits to local IndexedDB storage',
          )
          this.emitDiagnostics(session)
        }
      })
    }

    if (connState !== 'CONNECTED' || !connectivity.backendReachable) {
      for (const op of operations) {
        session.markOperationSendFailed(
          op.operationId,
          'Offline: edits saved locally and waiting for reconnection',
        )
      }
      this.emitDiagnostics(session)
      return
    }

    this.dispatchOperationBatches(session, operations, 0)
  }

  private dispatchOperationBatches(
    session: CollaborativeClientDocumentSession,
    operations: readonly CrdtOperation[],
    startIndex: number,
  ): void {
    if (this.disposed || !this.sessions.has(session.documentKey)) {
      return
    }
    const endIndex = Math.min(startIndex + REPLAY_BATCH_SIZE, operations.length)
    const chunk = operations.slice(startIndex, endIndex)
    const userId = this.userIdProvider()
    const nowMs = Date.now()
    const sentIds: string[] = []
    let sentCount = 0
    if (chunk.length >= BATCH_WIRE_THRESHOLD) {
      if (this.syncService.sendOperationBatch(session.workspaceId, session.fileId, chunk)) {
        for (const op of chunk) {
          this.opSentAtMsByOpId.set(op.operationId, nowMs)
          session.markOperationSent(op.operationId)
          sentIds.push(op.operationId)
          sentCount += 1
        }
      }
    } else {
      for (const op of chunk) {
        if (!this.syncService.sendOperation(session.workspaceId, session.fileId, op)) {
          break
        }
        this.opSentAtMsByOpId.set(op.operationId, nowMs)
        session.markOperationSent(op.operationId)
        sentIds.push(op.operationId)
        sentCount += 1
      }
    }

    if (sentIds.length > 0 && userId && this.offlineCoordinator.isStorageAvailable()) {
      void this.enqueueIdbTask(session.documentKey, () =>
        this.offlineCoordinator.markOperationsSent(
          userId,
          session.workspaceId,
          session.fileId,
          sentIds,
        ),
      )
    }

    if (sentCount < chunk.length) {
      for (let i = startIndex + sentCount; i < operations.length; i++) {
        session.markOperationSendFailed(
          operations[i].operationId,
          'Disconnected: waiting for WebSocket reconnection to sync edits',
        )
      }
      this.emitDiagnostics(session)
      return
    }

    this.emitDiagnostics(session)
    if (endIndex < operations.length) {
      setTimeout(() => {
        this.dispatchOperationBatches(session, operations, endIndex)
      }, 0)
    }
  }

  private async getOrResolveUserReplicaId(userId: string): Promise<string> {
    const cached = this.resolvedReplicaIdByUser.get(userId)
    if (cached) return cached
    const resolved = await this.offlineCoordinator.getOrAssignUserReplicaId(userId)
    this.resolvedReplicaIdByUser.set(userId, resolved)
    return resolved
  }

  private async hydrateFromOfflineStore(
    session: CollaborativeClientDocumentSession,
    userId: string,
  ): Promise<void> {
    try {
      const userReplicaId = await this.getOrResolveUserReplicaId(userId)
      const recovered = await this.offlineCoordinator.recoverDocument(
        userId,
        session.workspaceId,
        session.fileId,
      )
      if (this.disposed || !this.sessions.has(session.documentKey)) {
        return
      }

      if (recovered.status === 'CORRUPTED') {
        session.markRecoveryRequired(
          recovered.errorMessage ?? 'Local offline storage entry is corrupted',
        )
        this.emitDiagnostics(session)
        return
      }

      if (recovered.status === 'NONE') {
        if (session.crdtSession.getTotalElementCount() === 0 && session.tracker.getPendingCount() === 0) {
          session.hydrateFromIndexedDb(null, [], userReplicaId, 0, null)
          this.boundAdapters.get(session.documentKey)?.syncModelFromDocument()
        }
        return
      }

      if (recovered.cachedDocument) {
        session.setFileMetadata({
          name: recovered.cachedDocument.name,
          path: recovered.cachedDocument.path,
          language: recovered.cachedDocument.language,
          revision: recovered.cachedDocument.fileRevision,
        })
      }

      if (
        session.crdtSession.getTotalElementCount() === 0 &&
        session.tracker.getPendingCount() === 0
      ) {
        session.hydrateFromIndexedDb(
          recovered.cachedDocument?.snapshotJson ?? null,
          recovered.pendingOperations.map((p) => ({
            operation: p.operation,
            createdAt: p.createdAt,
            lastError: p.lastError,
          })),
          userReplicaId,
          recovered.cachedDocument?.serverSequence ?? 0,
          recovered.cachedDocument?.lastSyncedAt ??
            recovered.syncMetadata?.lastSuccessfulSyncAt ??
            null,
        )
        this.boundAdapters.get(session.documentKey)?.syncModelFromDocument()
        this.refreshCursorAndSelectionVisuals(session.documentKey)
      }

      const connectivity = this.reconnectionMonitor.getSnapshot()
      const connState = this.wsClient.getSnapshot().connectionState
      if (
        !connectivity.browserOnline ||
        !connectivity.backendReachable ||
        connState !== 'CONNECTED'
      ) {
        const pendingCount = recovered.pendingOperations.length
        session.setSyncStatus(
          'offline',
          connState,
          null,
          pendingCount > 0
            ? `Recovered ${pendingCount} offline edit(s) from browser storage`
            : 'Loaded cached document from browser storage',
        )
      }
      this.emitDiagnostics(session)
    } catch (err) {
      session.setLocalStorageError(
        err instanceof OfflineStorageException
          ? err.message
          : 'Failed to inspect offline storage',
      )
      this.emitDiagnostics(session)
    } finally {
      this.hydratePromiseByDoc.delete(session.documentKey)
    }
  }

  private enqueueIdbTask(docKey: string, task: () => Promise<void>): Promise<void> {
    const prev = this.idbQueueByDoc.get(docKey) ?? Promise.resolve()
    const next = prev
      .catch(() => undefined)
      .then(async () => {
        if (this.disposed) return
        try {
          await task()
        } catch (err) {
          const session = this.sessions.get(docKey)
          if (session) {
            session.setLocalStorageError(
              err instanceof Error ? err.message : 'Offline IndexedDB persistence failed',
            )
            this.emitDiagnostics(session)
          }
        }
      })
    this.idbQueueByDoc.set(docKey, next)
    void next.finally(() => {
      if (this.idbQueueByDoc.get(docKey) === next) {
        this.idbQueueByDoc.delete(docKey)
      }
    })
    return next
  }

  private findKeyByFileId(fileId: string): string | null {
    if (this.currentWorkspaceId) {
      const preferred = `${this.currentWorkspaceId}:${fileId}`
      if (this.sessions.has(preferred)) {
        return preferred
      }
    }
    for (const [key, session] of this.sessions.entries()) {
      if (session.fileId === fileId) {
        return key
      }
    }
    return null
  }

  private refreshCursorAndSelectionVisuals(key: string): void {
    this.cursorManagers.get(key)?.refreshAfterDocumentMutation()
    this.selectionManagers.get(key)?.refreshAfterDocumentMutation()
  }

  private recordAckLatency(latencyMs: number): void {
    this.lastAckLatencyMs = latencyMs
    this.ackLatencySamplesMs.push(latencyMs)
    if (this.ackLatencySamplesMs.length > MAX_LATENCY_SAMPLES) {
      this.ackLatencySamplesMs.shift()
    }
  }

  private getP95AckLatencyMs(): number | null {
    if (this.ackLatencySamplesMs.length === 0) {
      return null
    }
    const sorted = [...this.ackLatencySamplesMs].sort((a, b) => a - b)
    const idx = Math.floor((sorted.length - 1) * 0.95)
    return sorted[idx]
  }

  private emitDiagnostics(session: CollaborativeClientDocumentSession): void {
    const snap: DocumentDiagnosticsSnapshot = {
      ...session.getDiagnosticsSnapshot(),
      lastAckLatencyMs: this.lastAckLatencyMs,
      p95AckLatencyMs: this.getP95AckLatencyMs(),
    }
    this.hub.emitDocument(snap)
    if (this.activeDocumentKey === session.documentKey) {
      this.hub.emitActive(snap)
    }
  }
}
