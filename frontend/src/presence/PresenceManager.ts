import type {
  CollaboratorPresenceView,
  ConnectionState,
  DocumentViewerView,
  DocumentViewersUpdatedPayload,
  PresenceSnapshotPayload,
  RoomEventPayload,
  ServerPresenceStatus,
  UserLeftPresencePayload,
  UserPresenceChangedPayload,
  WebSocketClient,
  WebSocketSnapshot,
  WsEnvelope,
  WsErrorPayload,
} from '../websocket'
import { PresenceEventHub, type PresenceSnapshotListener } from './PresenceEvents'
import type { WorkspacePresenceSnapshot } from './PresenceTypes'

const DEFAULT_IDLE_TIMEOUT_MS = 60_000
const MIN_ACTIVITY_SEND_INTERVAL_MS = 5_000

/**
 * Manages workspace/room and active document presence over Phase 9's {@link WebSocketClient},
 * sequencing room join -> presence registration -> document view strictly after server confirmation
 * while supporting throttled idle detection and seamless reconnection restoration.
 */
export class PresenceManager {
  private readonly wsClient: WebSocketClient
  private readonly hub = new PresenceEventHub()
  private readonly idleTimeoutMs: number
  private readonly unsubscribers: Array<() => void> = []

  private workspaceId: string | null = null
  private activeDocumentId: string | null = null
  private selfStatus: ServerPresenceStatus = 'ACTIVE'
  private collaborators: CollaboratorPresenceView[] = []
  private documentViewers: DocumentViewerView[] = []
  private distributedDegraded = false
  private lastError: string | null = null
  private lastErrorCode: string | null = null
  private previousConnectionState: ConnectionState = 'DISCONNECTED'
  private presenceRegistered = false
  private presenceJoinInFlight = false
  private lastJoinAttemptDocId: string | null = null
  private lastSentDocumentViewId: string | null = null
  private lastActivitySentMs = 0
  private idleTimer: ReturnType<typeof setTimeout> | null = null
  private disposed = false

  private cachedSnapshot: WorkspacePresenceSnapshot = {
    workspaceId: null,
    activeDocumentId: null,
    selfStatus: 'ACTIVE',
    collaborators: [],
    documentViewers: [],
    distributedDegraded: false,
    lastError: null,
  }

  constructor(wsClient: WebSocketClient, options: { idleTimeoutMs?: number } = {}) {
    this.wsClient = wsClient
    this.idleTimeoutMs = options.idleTimeoutMs ?? DEFAULT_IDLE_TIMEOUT_MS
    this.previousConnectionState = wsClient.getSnapshot().connectionState
  }

  public getSnapshot(): WorkspacePresenceSnapshot {
    return this.cachedSnapshot
  }

  public subscribe(listener: PresenceSnapshotListener): () => void {
    return this.hub.subscribe(listener)
  }

  public enterWorkspace(workspaceId: string): void {
    const previousWorkspace = this.workspaceId
    if (
      previousWorkspace &&
      previousWorkspace !== workspaceId &&
      this.wsClient.getSnapshot().connectionState === 'CONNECTED' &&
      this.presenceRegistered
    ) {
      this.wsClient.sendEnvelope('PRESENCE_LEAVE', previousWorkspace, {
        roomId: previousWorkspace,
      })
    }

    this.disposed = false
    this.ensureSubscriptions()
    this.workspaceId = workspaceId
    if (previousWorkspace && previousWorkspace !== workspaceId) {
      this.activeDocumentId = null
    }
    this.collaborators = []
    this.documentViewers = []
    this.lastError = null
    this.presenceRegistered = false
    this.presenceJoinInFlight = false
    this.lastJoinAttemptDocId = null
    this.lastSentDocumentViewId = null
    this.emitSnapshot()

    this.syncRoomAndPresence()
    this.scheduleIdleCheck()
  }

  private ensureSubscriptions(): void {
    if (this.unsubscribers.length > 0) {
      return
    }
    this.previousConnectionState = this.wsClient.getSnapshot().connectionState
    this.unsubscribers.push(
      this.wsClient.subscribeSnapshot((snap) => this.handleWsSnapshotChange(snap)),
      this.wsClient.subscribeMessageType('ROOM_JOINED', (env) => this.handleRoomJoined(env)),
      this.wsClient.subscribeMessageType('ROOM_LEFT', (env) => this.handleRoomLeft(env)),
      this.wsClient.subscribeMessageType('PRESENCE_SNAPSHOT', (env) => this.handleSnapshot(env)),
      this.wsClient.subscribeMessageType('USER_JOINED', (env) => this.handleUserChanged(env)),
      this.wsClient.subscribeMessageType('USER_STATUS_CHANGED', (env) => this.handleUserChanged(env)),
      this.wsClient.subscribeMessageType('USER_LEFT', (env) => this.handleUserLeft(env)),
      this.wsClient.subscribeMessageType('DOCUMENT_VIEWERS_UPDATED', (env) =>
        this.handleViewersUpdated(env),
      ),
      this.wsClient.subscribeMessageType('PRESENCE_ERROR', (env) => this.handlePresenceError(env)),
      this.wsClient.subscribeMessageType('SERVER_MESSAGE', (env) => this.handleServerNotice(env)),
    )
  }

  private clearSubscriptions(): void {
    while (this.unsubscribers.length > 0) {
      this.unsubscribers.pop()?.()
    }
  }

  public isDocumentViewRegistered(documentId: string): boolean {
    return (
      !this.disposed &&
      Boolean(this.workspaceId) &&
      this.presenceRegistered &&
      this.activeDocumentId === documentId &&
      this.lastSentDocumentViewId === documentId
    )
  }

  public setActiveDocument(documentId: string | null): void {
    const prevDocId = this.activeDocumentId
    if (prevDocId === documentId) {
      if (
        documentId &&
        this.workspaceId &&
        this.presenceRegistered &&
        this.lastSentDocumentViewId !== documentId &&
        this.wsClient.getSnapshot().connectionState === 'CONNECTED'
      ) {
        this.lastSentDocumentViewId = documentId
        this.wsClient.sendEnvelope('DOCUMENT_VIEW_STARTED', this.workspaceId, {
          documentId,
        })
      }
      return
    }

    const canSend =
      Boolean(this.workspaceId) &&
      this.presenceRegistered &&
      this.wsClient.getSnapshot().connectionState === 'CONNECTED'

    if (canSend && this.workspaceId && prevDocId && this.lastSentDocumentViewId === prevDocId) {
      this.wsClient.sendEnvelope('DOCUMENT_VIEW_STOPPED', this.workspaceId, {
        documentId: prevDocId,
      })
      this.lastSentDocumentViewId = null
    }

    this.activeDocumentId = documentId
    this.documentViewers = []
    if (this.workspaceId) {
      this.emitSnapshot()
    }

    if (canSend && this.workspaceId && documentId) {
      this.lastSentDocumentViewId = documentId
      this.wsClient.sendEnvelope('DOCUMENT_VIEW_STARTED', this.workspaceId, {
        documentId,
      })
    }
  }

  public recordUserActivity(): void {
    if (this.disposed || !this.workspaceId) {
      return
    }
    this.scheduleIdleCheck()
    const now = Date.now()
    const statusChanged = this.selfStatus !== 'ACTIVE'
    this.selfStatus = 'ACTIVE'

    if (
      this.presenceRegistered &&
      this.wsClient.getSnapshot().connectionState === 'CONNECTED' &&
      (statusChanged || now - this.lastActivitySentMs >= MIN_ACTIVITY_SEND_INTERVAL_MS)
    ) {
      this.lastActivitySentMs = now
      this.wsClient.sendEnvelope('PRESENCE_ACTIVITY', this.workspaceId, {
        status: 'ACTIVE',
        activeDocumentId: this.activeDocumentId,
      })
    }
    if (statusChanged) {
      this.emitSnapshot()
    }
  }

  public leaveWorkspace(): void {
    this.clearIdleTimer()
    if (
      this.workspaceId &&
      this.presenceRegistered &&
      this.wsClient.getSnapshot().connectionState === 'CONNECTED'
    ) {
      this.wsClient.sendEnvelope('PRESENCE_LEAVE', this.workspaceId, {
        roomId: this.workspaceId,
      })
    }
    this.clearSubscriptions()
    this.workspaceId = null
    this.activeDocumentId = null
    this.collaborators = []
    this.documentViewers = []
    this.presenceRegistered = false
    this.presenceJoinInFlight = false
    this.lastJoinAttemptDocId = null
    this.lastSentDocumentViewId = null
    this.lastError = null
    this.emitSnapshot()
  }

  public dispose(): void {
    if (this.disposed) {
      return
    }
    this.disposed = true
    this.clearIdleTimer()
    this.clearSubscriptions()
  }

  private handleWsSnapshotChange(snap: WebSocketSnapshot): void {
    const nextState = snap.connectionState
    const becameConnected =
      nextState === 'CONNECTED' && this.previousConnectionState !== 'CONNECTED'
    this.previousConnectionState = nextState

    if (
      nextState === 'DISCONNECTED' ||
      nextState === 'FAILED' ||
      nextState === 'RECONNECTING'
    ) {
      this.presenceRegistered = false
      this.presenceJoinInFlight = false
      this.lastJoinAttemptDocId = null
      this.lastSentDocumentViewId = null
      this.documentViewers = []
      if (nextState === 'DISCONNECTED') {
        this.distributedDegraded = false
      }
      this.emitSnapshot()
      return
    }

    if (nextState === 'CONNECTED' && this.workspaceId) {
      if (becameConnected || (snap.joinedRooms.includes(this.workspaceId) && !this.presenceRegistered)) {
        this.syncRoomAndPresence()
      }
    }
  }

  private handleRoomJoined(env: WsEnvelope): void {
    if (!this.workspaceId || this.disposed) {
      return
    }
    const payload = env.payload as unknown as RoomEventPayload | undefined
    const joinedRoomId = payload?.roomId ?? env.roomId
    if (joinedRoomId !== this.workspaceId) {
      return
    }
    // Only now is our connection authorized & registered in server RoomManager
    this.syncRoomAndPresence()
  }

  private handleRoomLeft(env: WsEnvelope): void {
    if (!this.workspaceId) {
      return
    }
    const payload = env.payload as unknown as RoomEventPayload | undefined
    const leftRoomId = payload?.roomId ?? env.roomId
    const selfConnId = this.wsClient.getSnapshot().connectionId
    if (leftRoomId === this.workspaceId && (!payload?.connectionId || payload.connectionId === selfConnId)) {
      this.presenceRegistered = false
      this.presenceJoinInFlight = false
      this.lastJoinAttemptDocId = null
      this.lastSentDocumentViewId = null
    }
  }

  private syncRoomAndPresence(): void {
    if (this.disposed || !this.workspaceId) {
      return
    }
    const initialSnap = this.wsClient.getSnapshot()
    if (initialSnap.connectionState !== 'CONNECTED') {
      return
    }

    if (!initialSnap.joinedRooms.includes(this.workspaceId)) {
      if (!initialSnap.intendedRooms.includes(this.workspaceId)) {
        this.wsClient.joinRoom(this.workspaceId)
      }
      // Wait for ROOM_JOINED before sending PRESENCE_JOIN unless transport delivered synchronously
      if (!this.wsClient.getSnapshot().joinedRooms.includes(this.workspaceId)) {
        return
      }
    }

    if (!this.presenceRegistered && !this.presenceJoinInFlight) {
      this.presenceJoinInFlight = true
      const docToSend = this.activeDocumentId
      this.lastJoinAttemptDocId = docToSend
      const sent = this.wsClient.sendEnvelope('PRESENCE_JOIN', this.workspaceId, {
        roomId: this.workspaceId,
        activeDocumentId: docToSend,
      })
      if (!sent) {
        this.presenceJoinInFlight = false
        this.lastJoinAttemptDocId = null
      }
      return
    }

    if (
      this.presenceRegistered &&
      this.activeDocumentId &&
      this.lastSentDocumentViewId !== this.activeDocumentId
    ) {
      this.lastSentDocumentViewId = this.activeDocumentId
      this.wsClient.sendEnvelope('DOCUMENT_VIEW_STARTED', this.workspaceId, {
        documentId: this.activeDocumentId,
      })
    }
  }

  private handleSnapshot(env: WsEnvelope): void {
    const payload = env.payload as unknown as PresenceSnapshotPayload
    if (!payload || payload.workspaceId !== this.workspaceId) {
      return
    }
    this.presenceRegistered = true
    this.presenceJoinInFlight = false
    this.collaborators = payload.collaborators ?? []
    this.lastError = null
    this.lastErrorCode = null

    if (this.lastJoinAttemptDocId && this.activeDocumentId === this.lastJoinAttemptDocId) {
      this.lastSentDocumentViewId = this.activeDocumentId
    } else if (this.activeDocumentId && this.lastSentDocumentViewId !== this.activeDocumentId) {
      this.lastSentDocumentViewId = this.activeDocumentId
      this.wsClient.sendEnvelope('DOCUMENT_VIEW_STARTED', this.workspaceId, {
        documentId: this.activeDocumentId,
      })
    }

    this.emitSnapshot()
  }

  private handleUserChanged(env: WsEnvelope): void {
    const payload = env.payload as unknown as UserPresenceChangedPayload
    if (!payload || payload.workspaceId !== this.workspaceId) {
      return
    }
    this.collaborators = payload.collaborators ?? []
    this.emitSnapshot()
  }

  private handleUserLeft(env: WsEnvelope): void {
    const payload = env.payload as unknown as UserLeftPresencePayload
    if (!payload || payload.workspaceId !== this.workspaceId) {
      return
    }
    this.collaborators = payload.collaborators ?? []
    this.emitSnapshot()
  }

  private handleViewersUpdated(env: WsEnvelope): void {
    const payload = env.payload as unknown as DocumentViewersUpdatedPayload
    if (
      !payload ||
      payload.workspaceId !== this.workspaceId ||
      payload.documentId !== this.activeDocumentId
    ) {
      return
    }
    this.documentViewers = payload.viewers ?? []
    if (this.lastErrorCode === 'NOT_VIEWING_DOCUMENT') {
      this.lastError = null
      this.lastErrorCode = null
    }
    this.emitSnapshot()
  }

  private handlePresenceError(env: WsEnvelope): void {
    const payload = env.payload as unknown as WsErrorPayload
    if (!payload) {
      return
    }
    this.presenceJoinInFlight = false
    this.lastErrorCode = payload.code

    // Self-heal ordering races without leaving stale errors in the Collaborators sidebar
    if (payload.code === 'NOT_IN_ROOM' && this.workspaceId) {
      this.presenceRegistered = false
      this.lastJoinAttemptDocId = null
      this.lastSentDocumentViewId = null
      if (this.wsClient.getSnapshot().connectionState === 'CONNECTED') {
        this.wsClient.joinRoom(this.workspaceId)
      }
      this.lastError = null
      this.lastErrorCode = null
      this.emitSnapshot()
      return
    } else if (payload.code === 'PRESENCE_NOT_REGISTERED' && this.workspaceId) {
      this.presenceRegistered = false
      this.lastJoinAttemptDocId = null
      this.lastSentDocumentViewId = null
      this.syncRoomAndPresence()
      this.lastError = null
      this.lastErrorCode = null
      this.emitSnapshot()
      return
    } else if (payload.code === 'NOT_VIEWING_DOCUMENT' && this.workspaceId) {
      this.lastSentDocumentViewId = null
      if (this.activeDocumentId && this.wsClient.getSnapshot().connectionState === 'CONNECTED') {
        if (!this.presenceRegistered) {
          this.syncRoomAndPresence()
        } else {
          this.lastSentDocumentViewId = this.activeDocumentId
          this.wsClient.sendEnvelope('DOCUMENT_VIEW_STARTED', this.workspaceId, {
            documentId: this.activeDocumentId,
          })
        }
        this.lastError = null
        this.lastErrorCode = null
        this.emitSnapshot()
        return
      }
    }

    this.lastError = `${payload.code}: ${payload.message}`
    this.emitSnapshot()
  }

  private handleServerNotice(env: WsEnvelope): void {
    const payload = env.payload as Record<string, unknown> | undefined
    if (!payload || payload.category !== 'DISTRIBUTED_STATUS') {
      return
    }
    const nextDegraded = payload.status === 'DEGRADED'
    if (this.distributedDegraded !== nextDegraded) {
      this.distributedDegraded = nextDegraded
      this.emitSnapshot()
    }
  }

  private scheduleIdleCheck(): void {
    this.clearIdleTimer()
    this.idleTimer = setTimeout(() => {
      if (this.disposed || !this.workspaceId) {
        return
      }
      this.selfStatus = 'IDLE'
      if (this.presenceRegistered && this.wsClient.getSnapshot().connectionState === 'CONNECTED') {
        this.wsClient.sendEnvelope('PRESENCE_ACTIVITY', this.workspaceId, {
          status: 'IDLE',
          activeDocumentId: this.activeDocumentId,
        })
      }
      this.emitSnapshot()
    }, this.idleTimeoutMs)
  }

  private clearIdleTimer(): void {
    if (this.idleTimer) {
      clearTimeout(this.idleTimer)
      this.idleTimer = null
    }
  }

  private emitSnapshot(): void {
    this.cachedSnapshot = {
      workspaceId: this.workspaceId,
      activeDocumentId: this.activeDocumentId,
      selfStatus: this.selfStatus,
      collaborators: this.collaborators,
      documentViewers: this.documentViewers,
      distributedDegraded: this.distributedDegraded,
      lastError: this.lastError,
    }
    this.hub.emit(this.cachedSnapshot)
  }
}
