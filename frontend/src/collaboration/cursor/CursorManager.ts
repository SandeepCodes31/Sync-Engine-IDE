import type { CrdtAnchor, MonacoDisposableLike, MonacoPositionLike } from '../../crdt'
import type {
  ConnectionState,
  CursorBroadcastPayload,
  DocumentViewersUpdatedPayload,
  UserLeftPresencePayload,
  WebSocketClient,
  WsEnvelope,
  WsErrorPayload,
} from '../../websocket'
import {
  type AnchorDocumentSource,
  anchorsEqual,
  createCursorAnchor,
  resolveCursorAnchor,
  type ModelPositionCapable,
} from './CursorAnchorMapper'
import {
  RemoteCursorRenderer,
  type MonacoDecorationCapableEditor,
  type RenderedRemoteCursor,
} from './RemoteCursorRenderer'

export interface CursorCapableEditor extends MonacoDecorationCapableEditor {
  getPosition?(): MonacoPositionLike | null
  onDidChangeCursorPosition?(
    listener: (event: { position: MonacoPositionLike }) => void,
  ): MonacoDisposableLike
}

interface TrackedRemoteCursor {
  connectionId: string
  userId: string
  displayName: string
  cursorColor: string
  anchor: CrdtAnchor
  updatedAtMs: number
}

const DEFAULT_CURSOR_THROTTLE_MS = 45

/**
 * Manages throttled CRDT-anchored cursor capture for the local user and
 * live resolution/rendering of peer cursors inside Monaco.
 */
export class CursorManager {
  private readonly workspaceId: string
  private readonly documentId: string
  private readonly getDocument: () => AnchorDocumentSource
  private readonly model: ModelPositionCapable
  private readonly editor: CursorCapableEditor
  private readonly wsClient: WebSocketClient
  private readonly renderer: RemoteCursorRenderer
  private readonly throttleMs: number
  private readonly isDocumentViewReady: () => boolean

  private readonly remoteCursors = new Map<string, TrackedRemoteCursor>()
  private readonly unsubscribers: Array<() => void> = []
  private lastSentAnchor: CrdtAnchor | null = null
  private lastSentTimeMs = 0
  private pendingPosition: MonacoPositionLike | null = null
  private throttleTimer: ReturnType<typeof setTimeout> | null = null
  private previousConnectionState: ConnectionState = 'DISCONNECTED'
  private publishedSinceConnect = false
  private disposed = false

  constructor(options: {
    workspaceId: string
    documentId: string
    rgaDocument?: AnchorDocumentSource
    getDocument?: () => AnchorDocumentSource
    model: ModelPositionCapable
    editor: CursorCapableEditor
    wsClient: WebSocketClient
    throttleMs?: number
    isDocumentViewReady?: () => boolean
  }) {
    this.workspaceId = options.workspaceId
    this.documentId = options.documentId
    this.getDocument =
      options.getDocument ??
      (() => {
        if (!options.rgaDocument) {
          throw new Error('CursorManager requires rgaDocument or getDocument')
        }
        return options.rgaDocument
      })
    this.model = options.model
    this.editor = options.editor
    this.wsClient = options.wsClient
    this.throttleMs = options.throttleMs ?? DEFAULT_CURSOR_THROTTLE_MS
    this.isDocumentViewReady = options.isDocumentViewReady ?? (() => true)
    this.renderer = new RemoteCursorRenderer(options.editor)

    if (typeof this.editor.onDidChangeCursorPosition === 'function') {
      const sub = this.editor.onDidChangeCursorPosition((event) => {
        this.scheduleLocalCursorUpdate(event.position)
      })
      this.unsubscribers.push(() => sub.dispose())
    }

    this.previousConnectionState = this.wsClient.getSnapshot().connectionState

    this.unsubscribers.push(
      this.wsClient.subscribeMessageType('CURSOR_BROADCAST', (env) =>
        this.handleRemoteCursorBroadcast(env),
      ),
      this.wsClient.subscribeMessageType('USER_LEFT', (env) =>
        this.handleUserLeft(env),
      ),
      this.wsClient.subscribeMessageType('DOCUMENT_VIEWERS_UPDATED', (env) =>
        this.handleDocumentViewersUpdated(env),
      ),
      this.wsClient.subscribeMessageType('PRESENCE_ERROR', (env) => {
        const err = env.payload as unknown as WsErrorPayload | undefined
        if (err?.code === 'NOT_VIEWING_DOCUMENT' || err?.code === 'NOT_IN_ROOM_PRESENCE') {
          this.publishedSinceConnect = false
          this.lastSentAnchor = null
        }
      }),
      this.wsClient.subscribeSnapshot((snapshot) => {
        if (
          snapshot.connectionState !== 'CONNECTED' &&
          this.previousConnectionState === 'CONNECTED'
        ) {
          this.publishedSinceConnect = false
        }
        this.previousConnectionState = snapshot.connectionState
      }),
    )

    if (
      this.wsClient.getSnapshot().connectionState === 'CONNECTED' &&
      this.isDocumentViewReady()
    ) {
      this.publishCurrentCursor(true)
    }
  }

  public publishCurrentCursor(force = false): void {
    if (this.disposed || typeof this.editor.getPosition !== 'function') {
      return
    }
    const pos = this.editor.getPosition()
    if (!pos) {
      return
    }
    this.transmitCursor(pos, force)
  }

  public refreshAfterDocumentMutation(): void {
    if (!this.disposed) {
      this.renderAllCursors()
    }
  }

  public applyBufferedCursor(payload: CursorBroadcastPayload): void {
    if (this.disposed) {
      return
    }
    this.applyRemoteCursorPayload(payload)
  }

  public getRemoteCursorSnapshot(): RenderedRemoteCursor[] {
    return this.buildRenderedCursors()
  }

  public reconcilePositions(): void {
    if (!this.disposed) {
      this.renderAllCursors()
    }
  }

  public dispose(): void {
    if (this.disposed) {
      return
    }
    this.disposed = true
    if (this.throttleTimer) {
      clearTimeout(this.throttleTimer)
      this.throttleTimer = null
    }
    this.renderer.clear()
    this.remoteCursors.clear()
    while (this.unsubscribers.length > 0) {
      this.unsubscribers.pop()?.()
    }
  }

  private scheduleLocalCursorUpdate(position: MonacoPositionLike): void {
    if (this.disposed) {
      return
    }
    const now = Date.now()
    const elapsed = now - this.lastSentTimeMs
    if (elapsed >= this.throttleMs) {
      if (this.throttleTimer) {
        clearTimeout(this.throttleTimer)
        this.throttleTimer = null
      }
      this.transmitCursor(position, false)
      return
    }

    this.pendingPosition = position
    if (!this.throttleTimer) {
      this.throttleTimer = setTimeout(() => {
        this.throttleTimer = null
        if (this.pendingPosition && !this.disposed) {
          const next = this.pendingPosition
          this.pendingPosition = null
          this.transmitCursor(next, false)
        }
      }, this.throttleMs - elapsed)
    }
  }

  private transmitCursor(position: MonacoPositionLike, force: boolean): void {
    if (!this.isDocumentViewReady() || this.wsClient.getSnapshot().connectionState !== 'CONNECTED') {
      return
    }
    const anchor = createCursorAnchor(this.getDocument(), this.model, position)
    if (!force && anchorsEqual(this.lastSentAnchor, anchor)) {
      return
    }
    const sent = this.wsClient.sendEnvelope('CURSOR_UPDATE', this.workspaceId, {
      documentId: this.documentId,
      anchor,
      lineNumber: position.lineNumber,
      column: position.column,
    })
    if (sent) {
      this.lastSentAnchor = anchor
      this.lastSentTimeMs = Date.now()
      this.publishedSinceConnect = true
    }
  }

  private handleUserLeft(env: WsEnvelope): void {
    const payload = env.payload as unknown as UserLeftPresencePayload
    if (!payload || payload.workspaceId !== this.workspaceId || !payload.connectionId) {
      return
    }
    let removed = this.remoteCursors.delete(payload.connectionId)
    if (payload.userFullyOfflineInRoom && payload.userId) {
      for (const [connId, cursor] of this.remoteCursors.entries()) {
        if (cursor.userId === payload.userId) {
          this.remoteCursors.delete(connId)
          removed = true
        }
      }
    }
    if (removed) {
      this.renderAllCursors()
    }
  }

  private handleDocumentViewersUpdated(env: WsEnvelope): void {
    const payload = env.payload as unknown as DocumentViewersUpdatedPayload
    if (
      !payload ||
      payload.workspaceId !== this.workspaceId ||
      payload.documentId !== this.documentId
    ) {
      return
    }
    const activeUserIds = new Set((payload.viewers ?? []).map((v) => v.userId))
    let removed = false
    for (const [connectionId, cursor] of this.remoteCursors.entries()) {
      if (!activeUserIds.has(cursor.userId)) {
        this.remoteCursors.delete(connectionId)
        removed = true
      }
    }
    if (removed) {
      this.renderAllCursors()
    }

    const selfUserId = this.wsClient.getSnapshot().userId
    if (selfUserId && activeUserIds.has(selfUserId) && !this.publishedSinceConnect) {
      this.publishCurrentCursor(true)
    }
  }

  private handleRemoteCursorBroadcast(env: WsEnvelope): void {
    const payload = env.payload as unknown as CursorBroadcastPayload
    this.applyRemoteCursorPayload(payload)
  }

  private applyRemoteCursorPayload(payload: CursorBroadcastPayload): void {
    if (
      !payload ||
      payload.workspaceId !== this.workspaceId ||
      payload.documentId !== this.documentId
    ) {
      return
    }

    const selfConnId = this.wsClient.getSnapshot().connectionId
    if (selfConnId && payload.connectionId === selfConnId) {
      return
    }

    if (!payload.active) {
      this.remoteCursors.delete(payload.connectionId)
      this.renderAllCursors()
      return
    }

    const incomingTime = Date.parse(payload.updatedAt) || Date.now()
    const existing = this.remoteCursors.get(payload.connectionId)
    if (existing && incomingTime < existing.updatedAtMs) {
      return
    }

    this.remoteCursors.set(payload.connectionId, {
      connectionId: payload.connectionId,
      userId: payload.userId,
      displayName: payload.displayName,
      cursorColor: payload.cursorColor,
      anchor: payload.anchor,
      updatedAtMs: incomingTime,
    })
    this.renderAllCursors()
  }

  private renderAllCursors(): void {
    this.renderer.render(this.buildRenderedCursors())
  }

  private buildRenderedCursors(): RenderedRemoteCursor[] {
    const rendered: RenderedRemoteCursor[] = []
    for (const entry of this.remoteCursors.values()) {
      const resolved = resolveCursorAnchor(this.getDocument(), this.model, entry.anchor)
      if (resolved.status === 'PENDING_ELEMENT') {
        continue
      }
      rendered.push({
        connectionId: entry.connectionId,
        userId: entry.userId,
        displayName: entry.displayName,
        cursorColor: entry.cursorColor,
        position: resolved.position,
      })
    }
    return rendered
  }
}
