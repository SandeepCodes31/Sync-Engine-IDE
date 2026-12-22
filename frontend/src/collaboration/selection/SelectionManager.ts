import type { CrdtAnchor, MonacoDisposableLike } from '../../crdt'
import type {
  ConnectionState,
  DocumentViewersUpdatedPayload,
  SelectionBroadcastPayload,
  UserLeftPresencePayload,
  WebSocketClient,
  WsEnvelope,
  WsErrorPayload,
} from '../../websocket'
import {
  type AnchorDocumentSource,
  anchorsEqual,
  createSelectionAnchors,
  resolveSelectionAnchors,
  type ModelPositionCapable,
  type MonacoSelectionLike,
} from '../cursor/CursorAnchorMapper'
import type { MonacoDecorationCapableEditor } from '../cursor/RemoteCursorRenderer'
import {
  RemoteSelectionRenderer,
  type RenderedRemoteSelection,
} from './RemoteSelectionRenderer'

export interface SelectionCapableEditor extends MonacoDecorationCapableEditor {
  getSelection?(): MonacoSelectionLike | null
  onDidChangeCursorSelection?(
    listener: (event: { selection: MonacoSelectionLike }) => void,
  ): MonacoDisposableLike
}

interface TrackedRemoteSelection {
  connectionId: string
  userId: string
  displayName: string
  cursorColor: string
  anchor: CrdtAnchor
  head: CrdtAnchor
  empty: boolean
  updatedAtMs: number
}

const DEFAULT_SELECTION_THROTTLE_MS = 45

/**
 * Manages throttled CRDT-anchored text selection broadcasting for the local user
 * and live range resolution/rendering for remote collaborators inside Monaco.
 */
export class SelectionManager {
  private readonly workspaceId: string
  private readonly documentId: string
  private readonly getDocument: () => AnchorDocumentSource
  private readonly model: ModelPositionCapable
  private readonly editor: SelectionCapableEditor
  private readonly wsClient: WebSocketClient
  private readonly renderer: RemoteSelectionRenderer
  private readonly throttleMs: number
  private readonly isDocumentViewReady: () => boolean

  private readonly remoteSelections = new Map<string, TrackedRemoteSelection>()
  private readonly unsubscribers: Array<() => void> = []
  private lastAnchor: CrdtAnchor | null = null
  private lastHead: CrdtAnchor | null = null
  private lastEmpty: boolean | null = null
  private lastSentTimeMs = 0
  private pendingSelection: MonacoSelectionLike | null = null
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
    editor: SelectionCapableEditor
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
          throw new Error('SelectionManager requires rgaDocument or getDocument')
        }
        return options.rgaDocument
      })
    this.model = options.model
    this.editor = options.editor
    this.wsClient = options.wsClient
    this.throttleMs = options.throttleMs ?? DEFAULT_SELECTION_THROTTLE_MS
    this.isDocumentViewReady = options.isDocumentViewReady ?? (() => true)
    this.renderer = new RemoteSelectionRenderer(options.editor)

    if (typeof this.editor.onDidChangeCursorSelection === 'function') {
      const sub = this.editor.onDidChangeCursorSelection((event) => {
        this.scheduleLocalSelectionUpdate(event.selection)
      })
      this.unsubscribers.push(() => sub.dispose())
    }

    this.previousConnectionState = this.wsClient.getSnapshot().connectionState

    this.unsubscribers.push(
      this.wsClient.subscribeMessageType('SELECTION_BROADCAST', (env) =>
        this.handleRemoteSelectionBroadcast(env),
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
          this.lastAnchor = null
          this.lastHead = null
          this.lastEmpty = null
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
      this.isDocumentViewReady() &&
      typeof this.editor.getSelection === 'function'
    ) {
      const initialSel = this.editor.getSelection()
      if (
        initialSel &&
        (initialSel.selectionStartLineNumber !== initialSel.positionLineNumber ||
          initialSel.selectionStartColumn !== initialSel.positionColumn)
      ) {
        this.publishCurrentSelection(true)
      }
    }
  }

  public publishCurrentSelection(force = false): void {
    if (this.disposed || typeof this.editor.getSelection !== 'function') {
      return
    }
    const sel = this.editor.getSelection()
    if (!sel) {
      return
    }
    this.transmitSelection(sel, force)
  }

  public refreshAfterDocumentMutation(): void {
    if (!this.disposed) {
      this.renderAllSelections()
    }
  }

  public applyBufferedSelection(payload: SelectionBroadcastPayload): void {
    if (this.disposed) {
      return
    }
    this.applyRemoteSelectionPayload(payload)
  }

  public getRemoteSelectionSnapshot(): RenderedRemoteSelection[] {
    return this.buildRenderedSelections()
  }

  public reconcilePositions(): void {
    if (!this.disposed) {
      this.renderAllSelections()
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
    this.remoteSelections.clear()
    while (this.unsubscribers.length > 0) {
      this.unsubscribers.pop()?.()
    }
  }

  private scheduleLocalSelectionUpdate(selection: MonacoSelectionLike): void {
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
      this.transmitSelection(selection, false)
      return
    }

    this.pendingSelection = selection
    if (!this.throttleTimer) {
      this.throttleTimer = setTimeout(() => {
        this.throttleTimer = null
        if (this.pendingSelection && !this.disposed) {
          const next = this.pendingSelection
          this.pendingSelection = null
          this.transmitSelection(next, false)
        }
      }, this.throttleMs - elapsed)
    }
  }

  private transmitSelection(selection: MonacoSelectionLike, force: boolean): void {
    if (!this.isDocumentViewReady() || this.wsClient.getSnapshot().connectionState !== 'CONNECTED') {
      return
    }
    const mapped = createSelectionAnchors(this.getDocument(), this.model, selection)
    const unchanged =
      !force &&
      this.lastEmpty === mapped.empty &&
      (mapped.empty ||
        (anchorsEqual(this.lastAnchor, mapped.anchor) &&
          anchorsEqual(this.lastHead, mapped.head)))
    if (unchanged) {
      return
    }

    const sent = this.wsClient.sendEnvelope('SELECTION_UPDATE', this.workspaceId, {
      documentId: this.documentId,
      anchor: mapped.anchor,
      head: mapped.head,
      empty: mapped.empty,
    })
    if (sent) {
      this.lastAnchor = mapped.anchor
      this.lastHead = mapped.head
      this.lastEmpty = mapped.empty
      this.lastSentTimeMs = Date.now()
      this.publishedSinceConnect = true
    }
  }

  private handleUserLeft(env: WsEnvelope): void {
    const payload = env.payload as unknown as UserLeftPresencePayload
    if (!payload || payload.workspaceId !== this.workspaceId || !payload.connectionId) {
      return
    }
    let removed = this.remoteSelections.delete(payload.connectionId)
    if (payload.userFullyOfflineInRoom && payload.userId) {
      for (const [connId, sel] of this.remoteSelections.entries()) {
        if (sel.userId === payload.userId) {
          this.remoteSelections.delete(connId)
          removed = true
        }
      }
    }
    if (removed) {
      this.renderAllSelections()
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
    for (const [connectionId, sel] of this.remoteSelections.entries()) {
      if (!activeUserIds.has(sel.userId)) {
        this.remoteSelections.delete(connectionId)
        removed = true
      }
    }
    if (removed) {
      this.renderAllSelections()
    }

    const selfUserId = this.wsClient.getSnapshot().userId
    if (selfUserId && activeUserIds.has(selfUserId) && !this.publishedSinceConnect) {
      this.publishCurrentSelection(true)
    }
  }

  private handleRemoteSelectionBroadcast(env: WsEnvelope): void {
    const payload = env.payload as unknown as SelectionBroadcastPayload
    this.applyRemoteSelectionPayload(payload)
  }

  private applyRemoteSelectionPayload(payload: SelectionBroadcastPayload): void {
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

    if (!payload.active || payload.empty) {
      this.remoteSelections.delete(payload.connectionId)
      this.renderAllSelections()
      return
    }

    const incomingTime = Date.parse(payload.updatedAt) || Date.now()
    const existing = this.remoteSelections.get(payload.connectionId)
    if (existing && incomingTime < existing.updatedAtMs) {
      return
    }

    this.remoteSelections.set(payload.connectionId, {
      connectionId: payload.connectionId,
      userId: payload.userId,
      displayName: payload.displayName,
      cursorColor: payload.cursorColor,
      anchor: payload.anchor,
      head: payload.head,
      empty: payload.empty,
      updatedAtMs: incomingTime,
    })
    this.renderAllSelections()
  }

  private renderAllSelections(): void {
    this.renderer.render(this.buildRenderedSelections())
  }

  private buildRenderedSelections(): RenderedRemoteSelection[] {
    const rendered: RenderedRemoteSelection[] = []
    for (const entry of this.remoteSelections.values()) {
      const resolved = resolveSelectionAnchors(
        this.getDocument(),
        this.model,
        entry.anchor,
        entry.head,
      )
      if (resolved.status === 'PENDING_ELEMENT' || resolved.empty) {
        continue
      }
      rendered.push({
        connectionId: entry.connectionId,
        userId: entry.userId,
        displayName: entry.displayName,
        cursorColor: entry.cursorColor,
        range: resolved.range,
      })
    }
    return rendered
  }
}
