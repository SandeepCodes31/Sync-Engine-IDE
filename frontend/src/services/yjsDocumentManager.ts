import * as Y from 'yjs'
import {
  Awareness,
  applyAwarenessUpdate,
  encodeAwarenessUpdate,
  removeAwarenessStates,
} from 'y-protocols/awareness'
import type { CrdtProtocolMessage } from '../types/editor'
import { base64ToUint8Array, uint8ArrayToBase64 } from '../utils/base64'

const UPDATE_BATCH_WINDOW_MS = 80

export interface BatchedUpdateListener {
  onBatchedUpdate: (
    fileId: string,
    updateId: string,
    updateBase64: string,
    workspaceId?: string,
  ) => void
  onPendingCountChange: (
    fileId: string,
    pendingCount: number,
    workspaceId?: string,
  ) => void
  onLocalAwarenessUpdate?: (
    fileId: string,
    awarenessBase64: string,
    workspaceId?: string,
  ) => void
}

export interface ManagedYjsDocument {
  documentId: string
  workspaceId: string
  fileId: string
  ydoc: Y.Doc
  ytext: Y.Text
  awareness: Awareness
  remoteAwarenessClientsByUser: Map<string, Set<number>>
  remoteAwarenessClientsBySession: Map<string, Set<number>>
  latestSequence: number
  latestSnapshotVersion: number
  isSynchronized: boolean
  readOnly: boolean
  pendingAckUpdates: Map<string, string>
  seenRemoteUpdateIds: Set<string>
  bufferedUpdates: Uint8Array[]
  batchTimer: ReturnType<typeof setTimeout> | null
  destroyHandler: () => void
}

function generateUpdateId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID()
  }
  return `upd-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
}

/**
 * Owns per-file Yjs CRDT documents (`Y.Doc` -> `Y.Text('content')`),
 * outbound binary update batching, state-vector sync, and persistence ack tracking.
 */
export class YjsDocumentManager {
  private readonly documents = new Map<string, ManagedYjsDocument>()
  private readonly listeners: BatchedUpdateListener

  constructor(listeners: BatchedUpdateListener) {
    this.listeners = listeners
  }

  static buildDocumentId(workspaceId: string, fileId: string): string {
    return `${workspaceId}:${fileId}`
  }

  private resolveDocument(
    fileIdOrDocKey: string,
    workspaceId?: string,
  ): ManagedYjsDocument | undefined {
    if (workspaceId) {
      return this.documents.get(YjsDocumentManager.buildDocumentId(workspaceId, fileIdOrDocKey))
    }
    const direct = this.documents.get(fileIdOrDocKey)
    if (direct) {
      return direct
    }
    let matched: ManagedYjsDocument | undefined
    for (const candidate of this.documents.values()) {
      if (candidate.fileId === fileIdOrDocKey) {
        if (matched) {
          throw new Error(
            `Ambiguous Yjs document lookup for fileId=${fileIdOrDocKey}; pass workspaceId explicitly`,
          )
        }
        matched = candidate
      }
    }
    return matched
  }

  getDocument(fileId: string, workspaceId?: string): ManagedYjsDocument | undefined {
    return this.resolveDocument(fileId, workspaceId)
  }

  getOrCreateDocument(
    workspaceId: string,
    fileId: string,
    options?: { readOnly?: boolean },
  ): ManagedYjsDocument {
    const docId = YjsDocumentManager.buildDocumentId(workspaceId, fileId)
    const existing = this.documents.get(docId)
    if (existing) {
      if (typeof options?.readOnly === 'boolean') {
        existing.readOnly = options.readOnly
      }
      return existing
    }

    const ydoc = new Y.Doc()
    const ytext = ydoc.getText('content')
    const awareness = new Awareness(ydoc)
    // Suppress local default empty state until collaborator identity/selection is attached
    awareness.setLocalState(null)
    const remoteAwarenessClientsByUser = new Map<string, Set<number>>()
    const remoteAwarenessClientsBySession = new Map<string, Set<number>>()

    const managed: ManagedYjsDocument = {
      documentId: docId,
      workspaceId,
      fileId,
      ydoc,
      ytext,
      awareness,
      remoteAwarenessClientsByUser,
      remoteAwarenessClientsBySession,
      latestSequence: 0,
      latestSnapshotVersion: 0,
      isSynchronized: false,
      readOnly: Boolean(options?.readOnly),
      pendingAckUpdates: new Map(),
      seenRemoteUpdateIds: new Set(),
      bufferedUpdates: [],
      batchTimer: null,
      destroyHandler: () => {},
    }

    const onUpdate = (update: Uint8Array, origin: unknown) => {
      // Ignore updates applied from remote peers, server recovery, or read-only views
      if (origin === 'remote' || origin === 'sync' || origin === 'restore' || managed.readOnly) {
        return
      }
      managed.bufferedUpdates.push(update)
      if (!managed.batchTimer) {
        managed.batchTimer = setTimeout(() => {
          managed.batchTimer = null
          this.flushBufferedUpdates(fileId, workspaceId)
        }, UPDATE_BATCH_WINDOW_MS)
      }
    }

    const onAwarenessUpdate = (
      changes: { added: number[]; updated: number[]; removed: number[] },
      origin: unknown,
    ) => {
      const changedClients = [...changes.added, ...changes.updated, ...changes.removed]
      if (changedClients.length === 0) {
        return
      }
      if (origin === 'local') {
        const encoded = encodeAwarenessUpdate(awareness, changedClients)
        this.listeners.onLocalAwarenessUpdate?.(
          managed.fileId,
          uint8ArrayToBase64(encoded),
          managed.workspaceId,
        )
        return
      }
      if (
        origin &&
        typeof origin === 'object' &&
        (origin as { source?: string }).source === 'remote'
      ) {
        const meta = origin as {
          senderId?: string | null
          senderUsername?: string | null
          clientSessionId?: string | null
          cursorColor?: string | null
        }
        for (const cid of [...changes.added, ...changes.updated]) {
          if (cid === awareness.clientID) continue
          if (meta.senderId) {
            const set = remoteAwarenessClientsByUser.get(meta.senderId) ?? new Set<number>()
            set.add(cid)
            remoteAwarenessClientsByUser.set(meta.senderId, set)
          }
          if (meta.clientSessionId) {
            const set =
              remoteAwarenessClientsBySession.get(meta.clientSessionId) ?? new Set<number>()
            set.add(cid)
            remoteAwarenessClientsBySession.set(meta.clientSessionId, set)
          }
          // Enforce server-authenticated identity on remote awareness state
          const state = awareness.states.get(cid)
          if (state && meta.senderId) {
            state.user = {
              id: meta.senderId,
              name: meta.senderUsername ?? meta.senderId,
              ...(meta.cursorColor ? { color: meta.cursorColor } : {}),
            }
          }
        }
        for (const cid of changes.removed) {
          for (const [uid, set] of remoteAwarenessClientsByUser.entries()) {
            set.delete(cid)
            if (set.size === 0) remoteAwarenessClientsByUser.delete(uid)
          }
          for (const [sid, set] of remoteAwarenessClientsBySession.entries()) {
            set.delete(cid)
            if (set.size === 0) remoteAwarenessClientsBySession.delete(sid)
          }
        }
      }
    }

    ydoc.on('update', onUpdate)
    awareness.on('update', onAwarenessUpdate)
    managed.destroyHandler = () => {
      if (managed.batchTimer) {
        clearTimeout(managed.batchTimer)
        managed.batchTimer = null
      }
      awareness.off('update', onAwarenessUpdate)
      try {
        removeAwarenessStates(awareness, [awareness.clientID], 'teardown')
      } catch {
        // Ignore teardown awareness error
      }
      awareness.destroy()
      remoteAwarenessClientsByUser.clear()
      remoteAwarenessClientsBySession.clear()
      ydoc.off('update', onUpdate)
      ydoc.destroy()
    }

    this.documents.set(docId, managed)
    return managed
  }

  setDocumentReadOnly(
    workspaceId: string,
    fileId: string,
    readOnly: boolean,
  ): void {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (managed) {
      managed.readOnly = readOnly
    }
  }

  flushBufferedUpdates(fileId: string, workspaceId?: string): void {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed) return

    if (managed.batchTimer) {
      clearTimeout(managed.batchTimer)
      managed.batchTimer = null
    }
    if (managed.bufferedUpdates.length === 0) {
      return
    }
    if (managed.readOnly) {
      managed.bufferedUpdates = []
      return
    }

    const merged =
      managed.bufferedUpdates.length === 1
        ? managed.bufferedUpdates[0]
        : Y.mergeUpdates(managed.bufferedUpdates)
    managed.bufferedUpdates = []
    if (merged.length === 0 || (merged.length <= 2 && merged.every((b) => b === 0))) {
      return
    }

    const updateId = generateUpdateId()
    const updateBase64 = uint8ArrayToBase64(merged)
    managed.pendingAckUpdates.set(updateId, updateBase64)
    this.listeners.onPendingCountChange(
      managed.fileId,
      managed.pendingAckUpdates.size,
      managed.workspaceId,
    )
    this.listeners.onBatchedUpdate(
      managed.fileId,
      updateId,
      updateBase64,
      managed.workspaceId,
    )
  }

  encodeStateVectorBase64(fileId: string, workspaceId?: string): string {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed) {
      return uint8ArrayToBase64(Y.encodeStateVector(new Y.Doc()))
    }
    return uint8ArrayToBase64(Y.encodeStateVector(managed.ydoc))
  }

  encodeDiffForStateVectorBase64(
    fileId: string,
    remoteStateVectorBase64: string,
    workspaceId?: string,
  ): string | null {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed) return null
    const remoteStateVector = base64ToUint8Array(remoteStateVectorBase64)
    const diff = Y.encodeStateAsUpdate(managed.ydoc, remoteStateVector)
    // Empty Yjs updates are 2 zero bytes ([0, 0]); skip transmitting no-op diffs
    if (diff.length <= 2 && diff.every((b) => b === 0)) {
      return null
    }
    return uint8ArrayToBase64(diff)
  }

  encodeFullSnapshot(fileId: string, workspaceId?: string): {
    snapshotPayloadBase64: string
    stateVectorBase64: string
    baseSequence: number
  } | null {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed || managed.latestSequence <= 0) return null
    const snapshot = Y.encodeStateAsUpdate(managed.ydoc)
    const stateVector = Y.encodeStateVector(managed.ydoc)
    return {
      snapshotPayloadBase64: uint8ArrayToBase64(snapshot),
      stateVectorBase64: uint8ArrayToBase64(stateVector),
      baseSequence: managed.latestSequence,
    }
  }

  encodeFullUpdateBase64(workspaceId: string, fileId: string): string | null {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed) return null
    return uint8ArrayToBase64(Y.encodeStateAsUpdate(managed.ydoc))
  }

  applyOfflineSnapshotAndUpdates(
    workspaceId: string,
    fileId: string,
    snapshotBase64: string | null,
    pendingUpdates: ReadonlyArray<{ updateId: string; updateBase64: string }>,
    options?: {
      readOnly?: boolean
      latestSequence?: number
      latestSnapshotVersion?: number
    },
  ): ManagedYjsDocument {
    const managed = this.getOrCreateDocument(workspaceId, fileId, {
      readOnly: options?.readOnly,
    })
    managed.ydoc.transact(() => {
      if (snapshotBase64) {
        Y.applyUpdate(managed.ydoc, base64ToUint8Array(snapshotBase64), 'sync')
      }
      for (const pending of pendingUpdates) {
        if (pending.updateBase64) {
          Y.applyUpdate(managed.ydoc, base64ToUint8Array(pending.updateBase64), 'sync')
          managed.pendingAckUpdates.set(pending.updateId, pending.updateBase64)
        }
      }
    }, 'sync')

    if (typeof options?.latestSequence === 'number') {
      managed.latestSequence = Math.max(managed.latestSequence, options.latestSequence)
    }
    if (typeof options?.latestSnapshotVersion === 'number') {
      managed.latestSnapshotVersion = Math.max(
        managed.latestSnapshotVersion,
        options.latestSnapshotVersion,
      )
    }
    if (pendingUpdates.length > 0) {
      this.listeners.onPendingCountChange(
        managed.fileId,
        managed.pendingAckUpdates.size,
        managed.workspaceId,
      )
    }
    return managed
  }

  applyRecoverySync(
    message: CrdtProtocolMessage,
    options?: { readOnly?: boolean },
  ): {
    latestSequence: number
    snapshotVersion: number
  } {
    const managed = this.getOrCreateDocument(message.workspaceId, message.fileId, options)
    managed.ydoc.transact(() => {
      if (message.snapshotBase64) {
        const snapshotBytes = base64ToUint8Array(message.snapshotBase64)
        Y.applyUpdate(managed.ydoc, snapshotBytes, 'sync')
      }
      if (message.updates && message.updates.length > 0) {
        for (const item of message.updates) {
          const updateBytes = base64ToUint8Array(item.updatePayloadBase64)
          Y.applyUpdate(managed.ydoc, updateBytes, 'sync')
        }
      }
    }, 'sync')

    // Single authoritative editor seeds pre-existing Phase 6 plain-text content once
    if (
      message.requiresSeedFromContent &&
      message.requiresSeedFromContent.length > 0 &&
      managed.ytext.length === 0
    ) {
      const seedOrigin = managed.readOnly ? 'sync' : 'seed'
      managed.ydoc.transact(() => {
        managed.ytext.insert(0, message.requiresSeedFromContent ?? '')
      }, seedOrigin)
      if (!managed.readOnly) {
        this.flushBufferedUpdates(message.fileId, message.workspaceId)
      }
    }

    managed.latestSequence = Math.max(
      managed.latestSequence,
      message.sequence ?? 0,
    )
    managed.latestSnapshotVersion = Math.max(
      managed.latestSnapshotVersion,
      message.snapshotVersion ?? 0,
    )
    managed.isSynchronized = true

    return {
      latestSequence: managed.latestSequence,
      snapshotVersion: managed.latestSnapshotVersion,
    }
  }

  applyRemoteUpdateBase64(
    workspaceId: string,
    fileId: string,
    updatePayloadBase64: string,
    sequence?: number | null,
    updateId?: string | null,
  ): boolean {
    const managed = this.getOrCreateDocument(workspaceId, fileId)
    if (updateId && updateId !== 'sync-diff') {
      if (managed.seenRemoteUpdateIds.has(updateId)) {
        if (typeof sequence === 'number' && sequence > managed.latestSequence) {
          managed.latestSequence = sequence
        }
        return false
      }
      managed.seenRemoteUpdateIds.add(updateId)
      if (managed.seenRemoteUpdateIds.size > 2048) {
        const oldest = managed.seenRemoteUpdateIds.values().next().value
        if (oldest) {
          managed.seenRemoteUpdateIds.delete(oldest)
        }
      }
    }
    const bytes = base64ToUint8Array(updatePayloadBase64)
    Y.applyUpdate(managed.ydoc, bytes, 'remote')
    if (typeof sequence === 'number' && sequence > managed.latestSequence) {
      managed.latestSequence = sequence
    }
    return true
  }

  replaceDocumentContent(
    workspaceId: string,
    fileId: string,
    nextText: string,
    origin: 'local-restore' | 'restore' | 'seed' = 'local-restore',
  ): void {
    const managed = this.getOrCreateDocument(workspaceId, fileId)
    const current = managed.ytext.toString()
    if (current === nextText) {
      return
    }
    managed.ydoc.transact(() => {
      if (managed.ytext.length > 0) {
        managed.ytext.delete(0, managed.ytext.length)
      }
      if (nextText.length > 0) {
        managed.ytext.insert(0, nextText)
      }
    }, origin)
    if (origin !== 'restore') {
      this.flushBufferedUpdates(fileId, workspaceId)
    }
  }

  markUpdateAcknowledged(
    fileId: string,
    updateId: string,
    sequence: number,
    snapshotVersion: number,
    workspaceId?: string,
  ): number {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed) return 0
    managed.pendingAckUpdates.delete(updateId)
    managed.latestSequence = Math.max(managed.latestSequence, sequence)
    managed.latestSnapshotVersion = Math.max(
      managed.latestSnapshotVersion,
      snapshotVersion,
    )
    const remaining = managed.pendingAckUpdates.size
    this.listeners.onPendingCountChange(
      managed.fileId,
      remaining,
      managed.workspaceId,
    )
    return remaining
  }

  discardPendingUpdate(
    fileId: string,
    updateId: string,
    workspaceId?: string,
  ): number {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed) return 0
    managed.pendingAckUpdates.delete(updateId)
    const remaining = managed.pendingAckUpdates.size
    this.listeners.onPendingCountChange(
      managed.fileId,
      remaining,
      managed.workspaceId,
    )
    return remaining
  }

  getPendingRetries(
    fileId: string,
    workspaceId?: string,
  ): Array<{ updateId: string; updateBase64: string }> {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed) return []
    return Array.from(managed.pendingAckUpdates.entries()).map(
      ([updateId, updateBase64]) => ({ updateId, updateBase64 }),
    )
  }

  getTextContent(fileId: string, workspaceId?: string): string {
    return this.resolveDocument(fileId, workspaceId)?.ytext.toString() ?? ''
  }

  hasUnacknowledgedUpdates(fileId: string, workspaceId?: string): boolean {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed) return false
    return (
      managed.bufferedUpdates.length > 0 || managed.pendingAckUpdates.size > 0
    )
  }

  getAwareness(fileId: string, workspaceId?: string): Awareness | undefined {
    return this.resolveDocument(fileId, workspaceId)?.awareness
  }

  setLocalAwarenessStateField(
    fileId: string,
    field: string,
    value: unknown,
    workspaceId?: string,
  ): void {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed) return
    if (managed.awareness.getLocalState() === null) {
      managed.awareness.setLocalState({ [field]: value })
      return
    }
    managed.awareness.setLocalStateField(field, value)
  }

  updateLocalAwarenessCursorSelection(
    fileId: string,
    anchorOffset: number,
    headOffset: number,
    workspaceId?: string,
  ): void {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed) return
    const clampedAnchor = Math.max(0, Math.min(anchorOffset, managed.ytext.length))
    const clampedHead = Math.max(0, Math.min(headOffset, managed.ytext.length))
    const relAnchor = Y.createRelativePositionFromTypeIndex(managed.ytext, clampedAnchor, -1)
    const relHead = Y.createRelativePositionFromTypeIndex(managed.ytext, clampedHead, -1)
    this.setLocalAwarenessStateField(
      fileId,
      'selection',
      {
        anchor: uint8ArrayToBase64(Y.encodeRelativePosition(relAnchor)),
        head: uint8ArrayToBase64(Y.encodeRelativePosition(relHead)),
        empty: clampedAnchor === clampedHead,
      },
      workspaceId,
    )
  }

  encodeLocalAwarenessBase64(fileId: string, workspaceId?: string): string | null {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed || managed.awareness.getLocalState() === null) {
      return null
    }
    const bytes = encodeAwarenessUpdate(managed.awareness, [managed.awareness.clientID])
    return uint8ArrayToBase64(bytes)
  }

  clearLocalAwarenessAndEncodeRemoval(fileId: string, workspaceId?: string): string | null {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed || managed.awareness.getLocalState() === null) {
      return null
    }
    removeAwarenessStates(managed.awareness, [managed.awareness.clientID], 'local-leave')
    const bytes = encodeAwarenessUpdate(managed.awareness, [managed.awareness.clientID])
    return uint8ArrayToBase64(bytes)
  }

  applyRemoteAwarenessBase64(
    workspaceId: string,
    fileId: string,
    awarenessPayloadBase64: string,
    remoteMeta?: {
      senderId?: string | null
      senderUsername?: string | null
      clientSessionId?: string | null
      cursorColor?: string | null
    },
  ): void {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed || !awarenessPayloadBase64) return
    try {
      const bytes = base64ToUint8Array(awarenessPayloadBase64)
      applyAwarenessUpdate(managed.awareness, bytes, {
        source: 'remote',
        senderId: remoteMeta?.senderId ?? null,
        senderUsername: remoteMeta?.senderUsername ?? null,
        clientSessionId: remoteMeta?.clientSessionId ?? null,
        cursorColor: remoteMeta?.cursorColor ?? null,
      })
    } catch {
      // Ignore malformed awareness frames defensively
    }
  }

  removeRemoteAwarenessForUser(
    workspaceId: string,
    fileId: string,
    userId: string,
  ): void {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed) return
    const cids = managed.remoteAwarenessClientsByUser.get(userId)
    if (!cids || cids.size === 0) return
    removeAwarenessStates(managed.awareness, Array.from(cids), 'remote-leave')
    managed.remoteAwarenessClientsByUser.delete(userId)
  }

  removeRemoteAwarenessForSession(
    workspaceId: string,
    fileId: string,
    clientSessionId: string,
  ): void {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed) return
    const cids = managed.remoteAwarenessClientsBySession.get(clientSessionId)
    if (!cids || cids.size === 0) return
    removeAwarenessStates(managed.awareness, Array.from(cids), 'remote-leave')
    managed.remoteAwarenessClientsBySession.delete(clientSessionId)
  }

  disposeDocument(fileId: string, workspaceId?: string): void {
    const managed = this.resolveDocument(fileId, workspaceId)
    if (!managed) return
    this.documents.delete(managed.documentId)
    managed.destroyHandler()
  }

  disposeAll(): void {
    for (const managed of Array.from(this.documents.values())) {
      this.documents.delete(managed.documentId)
      managed.destroyHandler()
    }
  }
}
