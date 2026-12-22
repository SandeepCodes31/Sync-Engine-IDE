import { afterEach, describe, expect, it, vi } from 'vitest'
import * as Y from 'yjs'
import {
  YjsCollaborationManager,
  YjsMonacoAdapter,
  createCursorAnchor,
  resolveCursorAnchor,
} from '../collaboration'
import type { MonacoTextModelLike } from '../crdt'
import {
  IndexedDbOfflineStore,
  OfflinePersistenceCoordinator,
} from '../offline'
import type { OfflineReconnectionMonitor } from '../offline/OfflineReconnectionMonitor'
import { YjsDocumentManager } from '../services/yjsDocumentManager'
import type { CrdtProtocolMessage } from '../types/editor'
import { base64ToUint8Array, uint8ArrayToBase64 } from '../utils/base64'
import {
  WebSocketClient,
  type StompTransportAdapter,
  type StompTransportHooks,
} from '../websocket'

function createMemoryIndexedDbFactory() {
  const databases = new Map<
    string,
    {
      version: number
      stores: Map<
        string,
        {
          keyPath: string | string[]
          records: Map<string, Record<string, unknown>>
          indexes: Map<string, { keyPath: string | string[]; unique: boolean }>
        }
      >
    }
  >()

  const compareIdbKeys = (a: unknown, b: unknown): number => {
    if (Array.isArray(a) && Array.isArray(b)) {
      const len = Math.min(a.length, b.length)
      for (let i = 0; i < len; i += 1) {
        const cmp = compareIdbKeys(a[i], b[i])
        if (cmp !== 0) return cmp
      }
      return a.length - b.length
    }
    if (typeof a === 'number' && typeof b === 'number') {
      return a === b ? 0 : a < b ? -1 : 1
    }
    const sa = String(a ?? '')
    const sb = String(b ?? '')
    return sa === sb ? 0 : sa < sb ? -1 : 1
  }

  const extractKey = (record: Record<string, unknown>, keyPath: string | string[]) =>
    Array.isArray(keyPath) ? keyPath.map((k) => record[k]) : record[keyPath]

  function makeReq<T>(runner: () => T, onSched?: () => void, onSettled?: () => void): IDBRequest<T> {
    const req: Record<string, unknown> = { result: undefined, error: null, onsuccess: null, onerror: null }
    onSched?.()
    queueMicrotask(() => {
      try {
        req.result = runner()
        ;(req.onsuccess as ((ev: Event) => void) | null)?.({ target: req } as unknown as Event)
      } catch (err) {
        req.error = err
        ;(req.onerror as ((ev: Event) => void) | null)?.({ target: req } as unknown as Event)
      } finally {
        onSettled?.()
      }
    })
    return req as unknown as IDBRequest<T>
  }

  return {
    open(name: string, version = 1) {
      const req: Record<string, unknown> = {
        result: undefined,
        error: null,
        onsuccess: null,
        onerror: null,
        onupgradeneeded: null,
      }
      queueMicrotask(() => {
        let dbEntry = databases.get(name)
        const oldVersion = dbEntry?.version ?? 0
        if (!dbEntry) {
          dbEntry = { version, stores: new Map() }
          databases.set(name, dbEntry)
        }
        const dbObj = {
          objectStoreNames: {
            contains: (storeName: string) => dbEntry!.stores.has(storeName),
          },
          createObjectStore(storeName: string, opts: { keyPath: string | string[] }) {
            const store = {
              keyPath: opts.keyPath,
              records: new Map<string, Record<string, unknown>>(),
              indexes: new Map<string, { keyPath: string | string[]; unique: boolean }>(),
            }
            dbEntry!.stores.set(storeName, store)
            return {
              createIndex(idxName: string, keyPath: string | string[], options?: { unique?: boolean }) {
                store.indexes.set(idxName, { keyPath, unique: Boolean(options?.unique) })
              },
            }
          },
          transaction(storeNames: string | string[]) {
            const names = Array.isArray(storeNames) ? storeNames : [storeNames]
            let pending = 0
            let done = false
            const tx: Record<string, unknown> = {
              oncomplete: null,
              onerror: null,
              onabort: null,
              objectStore(storeName: string) {
                if (!names.includes(storeName)) throw new Error(`Missing store ${storeName}`)
                const store = dbEntry!.stores.get(storeName)!
                const onSched = () => {
                  pending += 1
                }
                const onSettled = () => {
                  pending -= 1
                  if (pending === 0 && !done) {
                    setTimeout(() => {
                      if (pending === 0 && !done) {
                        done = true
                        ;(tx.oncomplete as (() => void) | null)?.()
                      }
                    }, 0)
                  }
                }
                const serializeKey = (key: unknown) =>
                  Array.isArray(key) ? JSON.stringify(key) : String(key ?? '')
                return {
                  put(record: Record<string, unknown>) {
                    return makeReq(
                      () => {
                        const k = serializeKey(extractKey(record, store.keyPath))
                        store.records.set(k, structuredClone(record))
                        return k
                      },
                      onSched,
                      onSettled,
                    )
                  },
                  get(key: unknown) {
                    return makeReq(
                      () => {
                        const rec = store.records.get(serializeKey(key))
                        return rec ? structuredClone(rec) : undefined
                      },
                      onSched,
                      onSettled,
                    )
                  },
                  delete(key: unknown) {
                    return makeReq(
                      () => {
                        store.records.delete(serializeKey(key))
                        return undefined
                      },
                      onSched,
                      onSettled,
                    )
                  },
                  getAll() {
                    return makeReq(
                      () => [...store.records.values()].map((v) => structuredClone(v)),
                      onSched,
                      onSettled,
                    )
                  },
                  index(idxName: string) {
                    const idxMeta = store.indexes.get(idxName)!
                    return {
                      getAll(query?: unknown) {
                        return makeReq(
                          () => {
                            const all = [...store.records.values()].filter((rec) => {
                              if (query === undefined) return true
                              if (typeof query === 'object' && query !== null && 'lower' in query) {
                                const range = query as { lower: unknown; upper: unknown }
                                const val = extractKey(rec, idxMeta.keyPath)
                                return (
                                  compareIdbKeys(val, range.lower) >= 0 &&
                                  compareIdbKeys(val, range.upper) <= 0
                                )
                              }
                              return compareIdbKeys(extractKey(rec, idxMeta.keyPath), query) === 0
                            })
                            return all.map((v) => structuredClone(v))
                          },
                          onSched,
                          onSettled,
                        )
                      },
                    }
                  },
                }
              },
            }
            setTimeout(() => {
              if (pending === 0 && !done) {
                done = true
                ;(tx.oncomplete as (() => void) | null)?.()
              }
            }, 0)
            return tx
          },
        }
        req.result = dbObj
        if (oldVersion < version) {
          ;(req.onupgradeneeded as ((ev: unknown) => void) | null)?.({
            oldVersion,
            target: req,
          })
        }
        ;(req.onsuccess as ((ev: unknown) => void) | null)?.({ target: req })
      })
      return req as unknown as IDBOpenDBRequest
    },
  } as unknown as IDBFactory
}

function createInteractiveModel(initial = '') {
  let text = initial
  const contentListeners = new Set<(event: { changes: Array<{ rangeOffset: number; rangeLength: number; text: string }> }) => void>()
  const disposeListeners = new Set<() => void>()

  const getPositionAt = (offset: number) => {
    const clamped = Math.max(0, Math.min(offset, text.length))
    const lines = text.slice(0, clamped).split('\n')
    return {
      lineNumber: lines.length,
      column: lines[lines.length - 1].length + 1,
    }
  }

  const getOffsetAt = (pos: { lineNumber: number; column: number }) => {
    const lines = text.split('\n')
    let off = 0
    for (let i = 0; i < pos.lineNumber - 1 && i < lines.length; i += 1) {
      off += lines[i].length + 1
    }
    return Math.max(0, Math.min(text.length, off + Math.max(0, pos.column - 1)))
  }

  const model: MonacoTextModelLike & {
    getOffsetAt: typeof getOffsetAt
    onWillDispose: (cb: () => void) => { dispose: () => void }
    applyEdits: (edits: Array<{ range: { startLineNumber: number; startColumn: number; endLineNumber: number; endColumn: number }; text: string }>) => void
    simulateUserEdit: (offset: number, deleteCount: number, insertText: string) => void
  } = {
    getValue: () => text,
    setValue: (next: string) => {
      const oldLen = text.length
      text = next
      contentListeners.forEach((cb) =>
        cb({ changes: [{ rangeOffset: 0, rangeLength: oldLen, text: next }] }),
      )
    },
    getPositionAt,
    getOffsetAt,
    applyEdits: (edits) => {
      const sorted = [...edits].sort((a, b) =>
        getOffsetAt({ lineNumber: b.range.startLineNumber, column: b.range.startColumn }) -
        getOffsetAt({ lineNumber: a.range.startLineNumber, column: a.range.startColumn }),
      )
      const changes: Array<{ rangeOffset: number; rangeLength: number; text: string }> = []
      for (const edit of sorted) {
        const start = getOffsetAt({
          lineNumber: edit.range.startLineNumber,
          column: edit.range.startColumn,
        })
        const end = getOffsetAt({
          lineNumber: edit.range.endLineNumber,
          column: edit.range.endColumn,
        })
        const inserted = edit.text ?? ''
        text = text.slice(0, start) + inserted + text.slice(end)
        changes.push({ rangeOffset: start, rangeLength: end - start, text: inserted })
      }
      if (changes.length > 0) {
        contentListeners.forEach((cb) => cb({ changes }))
      }
    },
    onDidChangeContent: (cb) => {
      contentListeners.add(cb)
      return {
        dispose: () => contentListeners.delete(cb),
      }
    },
    onWillDispose: (cb) => {
      disposeListeners.add(cb)
      return {
        dispose: () => disposeListeners.delete(cb),
      }
    },
    simulateUserEdit: (offset, deleteCount, insertText) => {
      text = text.slice(0, offset) + insertText + text.slice(offset + deleteCount)
      contentListeners.forEach((cb) =>
        cb({
          changes: [{ rangeOffset: offset, rangeLength: deleteCount, text: insertText }],
        }),
      )
    },
  }

  return model
}

class InMemoryYjsStompBroker {
  private readonly subscriptions = new Map<string, Set<(body: string) => void>>()
  private readonly serverDocs = new Map<
    string,
    {
      ydoc: Y.Doc
      sequence: number
      snapshotVersion: number
      seenUpdateIds: Set<string>
      updates: Array<{ sequence: number; updateId: string; updatePayloadBase64: string }>
    }
  >()
  public dropNextUpdateAck = false
  public readonly nextUpdateErrorQueue: Array<'PERSISTENCE_FAILED' | 'INVALID_MESSAGE' | 'FORBIDDEN'> = []
  public readonly publishedMessages: Array<{ destination: string; body: Record<string, unknown> }> = []

  createClient(userId: string): {
    client: WebSocketClient
    setOnline: (online: boolean) => void
  } {
    let active = false
    let connected = false
    let hooksRef: StompTransportHooks | null = null
    let userQueueCb: ((msg: { body: string }) => void) | null = null

    const client = new WebSocketClient({
      tokenProvider: async () => `jwt-${userId}`,
      transportFactory: (_cfg, hooks) => {
        hooksRef = hooks
        const adapter: StompTransportAdapter = {
          get active() {
            return active
          },
          get connected() {
            return connected
          },
          connectHeaders: {},
          activate: () => {
            active = true
            connected = true
            hooks.onConnect()
            userQueueCb?.({
              body: JSON.stringify({
                protocolVersion: 1,
                messageId: `ack-${userId}`,
                type: 'CONNECTION_ACK',
                roomId: null,
                correlationId: null,
                timestamp: new Date().toISOString(),
                payload: {
                  connectionId: `conn-${userId}`,
                  userId,
                  username: userId,
                  heartbeatIntervalMs: 15000,
                  heartbeatTimeoutMs: 45000,
                },
              }),
            })
          },
          deactivate: async () => {
            active = false
            connected = false
          },
          subscribe: (destination, callback) => {
            if (destination === '/user/queue/ws') {
              userQueueCb = callback
            }
            const set = this.subscriptions.get(destination) ?? new Set()
            const wrapper = (body: string) => callback({ body })
            set.add(wrapper)
            this.subscriptions.set(destination, set)
            return {
              id: `sub-${destination}-${Math.random()}`,
              unsubscribe: () => {
                set.delete(wrapper)
                if (destination === '/user/queue/ws') {
                  userQueueCb = null
                }
              },
            }
          },
          publish: ({ destination, body }) => {
            const parsed = JSON.parse(body) as Record<string, unknown>
            this.publishedMessages.push({ destination, body: parsed })
            this.handleClientPublish(destination, userId, parsed)
          },
        }
        return adapter
      },
    })

    return {
      client,
      setOnline: (online: boolean) => {
        if (!online && connected) {
          active = false
          connected = false
          hooksRef?.onWebSocketClose()
        } else if (online && !connected) {
          client.connect()
        }
      },
    }
  }

  private getOrCreateServerDoc(workspaceId: string, fileId: string) {
    const key = `${workspaceId}:${fileId}`
    let doc = this.serverDocs.get(key)
    if (!doc) {
      doc = {
        ydoc: new Y.Doc(),
        sequence: 0,
        snapshotVersion: 0,
        seenUpdateIds: new Set(),
        updates: [],
      }
      this.serverDocs.set(key, doc)
    }
    return doc
  }

  private emitToTopic(workspaceId: string, fileId: string, msg: CrdtProtocolMessage) {
    const topic = `/topic/workspaces/${workspaceId}/docs/${fileId}`
    const payload = JSON.stringify(msg)
    this.subscriptions.get(topic)?.forEach((cb) => cb(payload))
  }

  private handleClientPublish(
    destination: string,
    userId: string,
    payload: Record<string, unknown>,
  ) {
    const match = /^\/app\/workspaces\/([^/]+)\/crdt\/([^/]+)\/(join|update|sync-response|snapshot|awareness)$/.exec(
      destination,
    )
    if (!match) return
    const [, workspaceId, fileId, action] = match
    const doc = this.getOrCreateServerDoc(workspaceId, fileId)
    const docId = `${workspaceId}:${fileId}`
    const now = new Date().toISOString()

    if (action === 'join') {
      const clientSessionId = String(payload.clientSessionId ?? '')
      const snapshotBase64 =
        doc.sequence > 0
          ? uint8ArrayToBase64(Y.encodeStateAsUpdate(doc.ydoc))
          : null
      this.emitToTopic(workspaceId, fileId, {
        messageType: 'DOCUMENT_SYNC_RESPONSE',
        documentId: docId,
        workspaceId,
        fileId,
        senderId: null,
        senderUsername: null,
        clientSessionId: null,
        targetClientSessionId: clientSessionId,
        updateId: null,
        sequence: doc.sequence,
        updatePayloadBase64: null,
        stateVectorBase64: null,
        snapshotBase64,
        snapshotVersion: doc.snapshotVersion,
        snapshotBaseSequence: doc.sequence,
        updates: [],
        requiresSeedFromContent: null,
        persisted: true,
        snapshotRecommended: false,
        errorCode: null,
        message: null,
        timestamp: now,
      })
      if (payload.stateVectorBase64) {
        this.emitToTopic(workspaceId, fileId, {
          messageType: 'DOCUMENT_SYNC_REQUEST',
          documentId: docId,
          workspaceId,
          fileId,
          senderId: userId,
          senderUsername: userId,
          clientSessionId,
          targetClientSessionId: null,
          updateId: null,
          sequence: null,
          updatePayloadBase64: null,
          stateVectorBase64: String(payload.stateVectorBase64),
          snapshotBase64: null,
          snapshotVersion: null,
          snapshotBaseSequence: null,
          updates: null,
          requiresSeedFromContent: null,
          persisted: null,
          snapshotRecommended: null,
          errorCode: null,
          message: null,
          timestamp: now,
        })
      }
      return
    }

    if (action === 'update') {
      const updateId = String(payload.updateId ?? '')
      const clientSessionId = String(payload.clientSessionId ?? '')
      const updateBase64 = String(payload.updatePayloadBase64 ?? '')
      if (this.dropNextUpdateAck) {
        this.dropNextUpdateAck = false
        return
      }
      const queuedErr = this.nextUpdateErrorQueue.shift()
      if (queuedErr) {
        this.emitToTopic(workspaceId, fileId, {
          messageType: 'ERROR',
          documentId: docId,
          workspaceId,
          fileId,
          senderId: null,
          senderUsername: null,
          clientSessionId: null,
          targetClientSessionId: clientSessionId,
          updateId,
          sequence: doc.sequence,
          updatePayloadBase64: null,
          stateVectorBase64: null,
          snapshotBase64: null,
          snapshotVersion: doc.snapshotVersion,
          snapshotBaseSequence: null,
          updates: null,
          requiresSeedFromContent: null,
          persisted: false,
          snapshotRecommended: false,
          errorCode: queuedErr,
          message: `Simulated ${queuedErr}`,
          timestamp: now,
        })
        return
      }
      const isDuplicate = doc.seenUpdateIds.has(updateId)
      if (!isDuplicate) {
        doc.seenUpdateIds.add(updateId)
        doc.sequence += 1
        Y.applyUpdate(doc.ydoc, base64ToUint8Array(updateBase64))
        doc.updates.push({
          sequence: doc.sequence,
          updateId,
          updatePayloadBase64: updateBase64,
        })
      }

      this.emitToTopic(workspaceId, fileId, {
        messageType: 'DOCUMENT_SYNC_COMPLETE',
        documentId: docId,
        workspaceId,
        fileId,
        senderId: null,
        senderUsername: null,
        clientSessionId: null,
        targetClientSessionId: clientSessionId,
        updateId,
        sequence: doc.sequence,
        updatePayloadBase64: null,
        stateVectorBase64: null,
        snapshotBase64: null,
        snapshotVersion: doc.snapshotVersion,
        snapshotBaseSequence: null,
        updates: null,
        requiresSeedFromContent: null,
        persisted: true,
        snapshotRecommended: false,
        errorCode: null,
        message: null,
        timestamp: now,
      })

      if (!isDuplicate) {
        this.emitToTopic(workspaceId, fileId, {
          messageType: 'DOCUMENT_UPDATE',
          documentId: docId,
          workspaceId,
          fileId,
          senderId: userId,
          senderUsername: userId,
          clientSessionId,
          targetClientSessionId: null,
          updateId,
          sequence: doc.sequence,
          updatePayloadBase64: updateBase64,
          stateVectorBase64: null,
          snapshotBase64: null,
          snapshotVersion: null,
          snapshotBaseSequence: null,
          updates: null,
          requiresSeedFromContent: null,
          persisted: true,
          snapshotRecommended: null,
          errorCode: null,
          message: null,
          timestamp: now,
        })
      }
      return
    }

    if (action === 'sync-response') {
      this.emitToTopic(workspaceId, fileId, {
        messageType: 'DOCUMENT_UPDATE',
        documentId: docId,
        workspaceId,
        fileId,
        senderId: userId,
        senderUsername: userId,
        clientSessionId: String(payload.clientSessionId ?? ''),
        targetClientSessionId: String(payload.targetClientSessionId ?? ''),
        updateId: 'sync-diff',
        sequence: doc.sequence,
        updatePayloadBase64: String(payload.diffUpdateBase64 ?? ''),
        stateVectorBase64: null,
        snapshotBase64: null,
        snapshotVersion: null,
        snapshotBaseSequence: null,
        updates: null,
        requiresSeedFromContent: null,
        persisted: true,
        snapshotRecommended: null,
        errorCode: null,
        message: null,
        timestamp: now,
      })
      return
    }

    if (action === 'awareness') {
      this.emitToTopic(workspaceId, fileId, {
        messageType: 'AWARENESS_UPDATE',
        documentId: docId,
        workspaceId,
        fileId,
        senderId: userId,
        senderUsername: userId,
        clientSessionId: String(payload.clientSessionId ?? ''),
        targetClientSessionId: payload.targetClientSessionId
          ? String(payload.targetClientSessionId)
          : null,
        updateId: null,
        sequence: null,
        updatePayloadBase64: String(payload.awarenessPayloadBase64 ?? ''),
        stateVectorBase64: null,
        snapshotBase64: null,
        snapshotVersion: null,
        snapshotBaseSequence: null,
        updates: null,
        requiresSeedFromContent: null,
        persisted: null,
        snapshotRecommended: null,
        errorCode: null,
        message: '#38BDF8',
        timestamp: now,
      })
    }
  }

  getServerText(workspaceId: string, fileId: string): string {
    return (
      this.serverDocs.get(`${workspaceId}:${fileId}`)?.ydoc.getText('content').toString() ??
      ''
    )
  }
}

describe('Phase 7 Yjs Production Integration', () => {
  afterEach(() => {
    vi.useRealTimers()
  })

  it('keys YjsDocumentManager strictly by composite workspaceId:fileId without collision', () => {
    const manager = new YjsDocumentManager({
      onBatchedUpdate: vi.fn(),
      onPendingCountChange: vi.fn(),
    })

    const ws1Doc = manager.getOrCreateDocument('ws-alpha', 'shared-file-id')
    const ws2Doc = manager.getOrCreateDocument('ws-beta', 'shared-file-id')

    ws1Doc.ytext.insert(0, 'Alpha content')
    ws2Doc.ytext.insert(0, 'Beta content')

    expect(manager.getTextContent('shared-file-id', 'ws-alpha')).toBe('Alpha content')
    expect(manager.getTextContent('shared-file-id', 'ws-beta')).toBe('Beta content')
    expect(ws1Doc).not.toBe(ws2Doc)

    manager.disposeDocument('shared-file-id', 'ws-alpha')
    expect(manager.getDocument('shared-file-id', 'ws-alpha')).toBeUndefined()
    expect(manager.getTextContent('shared-file-id', 'ws-beta')).toBe('Beta content')

    manager.disposeAll()
  })

  it('binds Monaco model bidirectionally via YjsMonacoAdapter (MonacoBinding), preserves Yjs relative cursor anchors, and disposes cleanly', () => {
    const ydoc = new Y.Doc()
    const ytext = ydoc.getText('content')
    ytext.insert(0, 'const total = 10;')

    const model = createInteractiveModel('')
    const onLocalTextChange = vi.fn()
    const onRemoteTextChange = vi.fn()

    const adapter = new YjsMonacoAdapter({
      ydoc,
      ytext,
      model,
      onLocalTextChange,
      onRemoteTextChange,
    })

    // Initial Yjs -> Monaco reconciliation does not emit local edits
    expect(model.getValue()).toBe('const total = 10;')

    // Capture a Yjs cursor anchor before concurrent prefix edit
    const cursorPos = model.getPositionAt('const total = '.length)
    const anchor = createCursorAnchor({ ydoc, ytext }, model, cursorPos)
    expect(anchor.leftElementId?.replicaId.startsWith('yrel:')).toBe(true)

    // Remote insertion at offset 0 shifts cursor anchor from col 15 -> col 18
    ydoc.transact(() => {
      ytext.insert(0, '// ')
    }, 'remote')

    expect(model.getValue()).toBe('// const total = 10;')
    expect(onRemoteTextChange).toHaveBeenCalledTimes(1)

    const resolved = resolveCursorAnchor({ ydoc, ytext }, model, anchor)
    expect(resolved.status).toBe('RESOLVED')
    expect(resolved.offset).toBe('// const total = '.length)

    // Local user typing in Monaco propagates into Y.Text
    model.simulateUserEdit(model.getValue().length, 0, '\n')
    expect(ytext.toString()).toBe('// const total = 10;\n')

    adapter.dispose()
    // After disposal, subsequent model edits no longer mutate disposed adapter binding
    model.simulateUserEdit(model.getValue().length, 0, 'orphan')
    expect(ytext.toString()).toBe('// const total = 10;\n')
    ydoc.destroy()
  })

  it('converges across two concurrent live YjsCollaborationManager clients and handles ACK loss retry without duplication', async () => {
    const broker = new InMemoryYjsStompBroker()
    const aliceConn = broker.createClient('user-alice')
    const bobConn = broker.createClient('user-bob')

    const makeMonitor = (): OfflineReconnectionMonitor =>
      ({
        getSnapshot: () => ({
          browserOnline: true,
          backendReachable: true,
          lastCheckedAt: null,
          lastTransitionAt: null,
        }),
        subscribe: () => () => undefined,
      }) as unknown as OfflineReconnectionMonitor

    const disabledOffline = {
      isStorageAvailable: () => false,
      onStorageError: () => () => undefined,
    } as unknown as OfflinePersistenceCoordinator

    const aliceMgr = new YjsCollaborationManager(aliceConn.client, {
      offlineCoordinator: disabledOffline,
      reconnectionMonitor: makeMonitor(),
    })
    const bobMgr = new YjsCollaborationManager(bobConn.client, {
      offlineCoordinator: disabledOffline,
      reconnectionMonitor: makeMonitor(),
    })

    aliceConn.client.connect()
    bobConn.client.connect()

    aliceMgr.openDocument('ws-1', 'file-1', { name: 'Main.ts', path: '/Main.ts' })
    bobMgr.openDocument('ws-1', 'file-1', { name: 'Main.ts', path: '/Main.ts' })

    const modelA = createInteractiveModel('')
    const modelB = createInteractiveModel('')
    aliceMgr.bindMonacoModel('ws-1', 'file-1', modelA)
    bobMgr.bindMonacoModel('ws-1', 'file-1', modelB)

    // Allow initial /join microtasks to settle
    await new Promise((r) => setTimeout(r, 40))

    // Drop the first ACK intentionally to verify retry preserves convergence
    broker.dropNextUpdateAck = true
    modelA.simulateUserEdit(0, 0, 'alpha ')
    await new Promise((r) => setTimeout(r, 150))

    // Unacknowledged update remains pending until retrySyncNow succeeds
    expect(aliceMgr.getDiagnostics('ws-1', 'file-1')?.pendingAckCount).toBeGreaterThan(0)
    await aliceMgr.retrySyncNow()
    await new Promise((r) => setTimeout(r, 100))

    // Bob edits concurrently
    modelB.simulateUserEdit(modelB.getValue().length, 0, 'beta')
    await new Promise((r) => setTimeout(r, 160))

    expect(modelA.getValue()).toBe('alpha beta')
    expect(modelB.getValue()).toBe('alpha beta')
    expect(broker.getServerText('ws-1', 'file-1')).toBe('alpha beta')
    expect(aliceMgr.getDiagnostics('ws-1', 'file-1')?.syncStatus).toBe('synchronized')
    expect(bobMgr.getDiagnostics('ws-1', 'file-1')?.syncStatus).toBe('synchronized')

    aliceMgr.dispose()
    bobMgr.dispose()
    aliceConn.client.disconnect()
    bobConn.client.disconnect()
  })

  it('persists offline Yjs edits into IndexedDB across simulated reload and merges cleanly on reconnect', async () => {
    const broker = new InMemoryYjsStompBroker()
    const idbFactory = createMemoryIndexedDbFactory()
    const offlineStore = new IndexedDbOfflineStore(() => idbFactory)
    const coordinator = new OfflinePersistenceCoordinator(offlineStore)

    let browserOnline = true
    let backendReachable = true
    const listeners = new Set<(snap: { browserOnline: boolean; backendReachable: boolean; lastCheckedAt: string | null; lastTransitionAt: string | null }) => void>()
    const monitor = {
      getSnapshot: () => ({
        browserOnline,
        backendReachable,
        lastCheckedAt: null,
        lastTransitionAt: null,
      }),
      subscribe: (cb: (snap: { browserOnline: boolean; backendReachable: boolean; lastCheckedAt: string | null; lastTransitionAt: string | null }) => void) => {
        listeners.add(cb)
        return () => listeners.delete(cb)
      },
    } as unknown as OfflineReconnectionMonitor

    const alice = broker.createClient('user-offline')
    const peer = broker.createClient('user-online')

    const mgr1 = new YjsCollaborationManager(alice.client, {
      offlineCoordinator: coordinator,
      reconnectionMonitor: monitor,
    })
    const peerMgr = new YjsCollaborationManager(peer.client, {
      offlineCoordinator: {
        isStorageAvailable: () => false,
        onStorageError: () => () => undefined,
      } as unknown as OfflinePersistenceCoordinator,
      reconnectionMonitor: {
        getSnapshot: () => ({ browserOnline: true, backendReachable: true, lastCheckedAt: null, lastTransitionAt: null }),
        subscribe: () => () => undefined,
      } as unknown as OfflineReconnectionMonitor,
    })

    alice.client.connect()
    peer.client.connect()
    mgr1.openDocument('ws-off', 'file-off', { name: 'notes.ts', path: '/notes.ts' })
    peerMgr.openDocument('ws-off', 'file-off', { name: 'notes.ts', path: '/notes.ts' })

    const modelA1 = createInteractiveModel('')
    const modelPeer = createInteractiveModel('')
    mgr1.bindMonacoModel('ws-off', 'file-off', modelA1)
    peerMgr.bindMonacoModel('ws-off', 'file-off', modelPeer)

    await new Promise((r) => setTimeout(r, 40))
    modelPeer.simulateUserEdit(0, 0, 'base\n')
    await new Promise((r) => setTimeout(r, 150))
    expect(modelA1.getValue()).toBe('base\n')

    // Go offline and verify local edits persist in IndexedDB
    browserOnline = false
    backendReachable = false
    alice.setOnline(false)
    listeners.forEach((cb) =>
      cb({ browserOnline: false, backendReachable: false, lastCheckedAt: null, lastTransitionAt: null }),
    )

    modelA1.simulateUserEdit(modelA1.getValue().length, 0, 'offline-line\n')
    await new Promise((r) => setTimeout(r, 150))

    // Online peer concurrently adds another line
    modelPeer.simulateUserEdit(modelPeer.getValue().length, 0, 'online-line\n')
    await new Promise((r) => setTimeout(r, 150))

    // Verify logout warning sees pending work for user-offline
    const pendingSummary = await coordinator.summarizePendingWork('user-offline')
    expect(pendingSummary.totalPendingOperations).toBeGreaterThan(0)

    // Dispose manager 1 to simulate full page reload while still offline -> recover in mgr2 -> reconnect
    mgr1.dispose()

    const directRecovered = await coordinator.recoverYjsDocument('user-offline', 'ws-off', 'file-off')
    expect(directRecovered.status).toBe('RECOVERED')
    expect(directRecovered.pendingUpdates.length).toBeGreaterThan(0)
    const testDoc = new Y.Doc()
    if (directRecovered.snapshotBase64) {
      Y.applyUpdate(testDoc, base64ToUint8Array(directRecovered.snapshotBase64))
    }
    for (const u of directRecovered.pendingUpdates) {
      Y.applyUpdate(testDoc, base64ToUint8Array(u.updateBase64))
    }
    expect(testDoc.getText('content').toString()).toContain('offline-line')
    testDoc.destroy()

    const aliceReloaded = broker.createClient('user-offline')
    const mgr2 = new YjsCollaborationManager(aliceReloaded.client, {
      userId: 'user-offline',
      offlineCoordinator: coordinator,
      reconnectionMonitor: monitor,
    })
    mgr2.openDocument('ws-off', 'file-off', { name: 'notes.ts', path: '/notes.ts' })
    const modelA2 = createInteractiveModel('')
    mgr2.bindMonacoModel('ws-off', 'file-off', modelA2)

    await new Promise((r) => setTimeout(r, 250))
    const diag2 = mgr2.getDiagnostics('ws-off', 'file-off')
    expect(diag2?.localStorageError).toBeNull()
    expect(diag2?.recoveryRequired).toBe(false)
    expect(mgr2.getVisibleText('ws-off', 'file-off')).toContain('offline-line')
    expect(modelA2.getValue()).toContain('offline-line')

    // Restore connectivity -> pending updates sync and both peers converge
    browserOnline = true
    backendReachable = true
    aliceReloaded.setOnline(true)
    listeners.forEach((cb) =>
      cb({ browserOnline: true, backendReachable: true, lastCheckedAt: null, lastTransitionAt: null }),
    )

    await new Promise((r) => setTimeout(r, 200))

    expect(modelA2.getValue()).toContain('base\n')
    expect(modelA2.getValue()).toContain('offline-line\n')
    expect(modelA2.getValue()).toContain('online-line\n')
    expect(modelPeer.getValue()).toBe(modelA2.getValue())

    const afterSyncSummary = await coordinator.summarizePendingWork('user-offline')
    expect(afterSyncSummary.totalPendingOperations).toBe(0)

    mgr2.dispose()
    peerMgr.dispose()
    aliceReloaded.client.disconnect()
    peer.client.disconnect()
  })

  it('throttles full-doc IndexedDB snapshots on incremental edits and serializes concurrent writes safely', async () => {
    const idbFactory = createMemoryIndexedDbFactory()
    const store = new IndexedDbOfflineStore(() => idbFactory)
    let snapshotWrites = 0
    const origAppend = store.appendPendingOperations.bind(store)
    store.appendPendingOperations = async (records, updatedDocSnapshot, metaUpdate) => {
      if (updatedDocSnapshot) {
        snapshotWrites += 1
      }
      return origAppend(records, updatedDocSnapshot, metaUpdate)
    }

    const coordinator = new OfflinePersistenceCoordinator(store)
    const ydoc = new Y.Doc()
    const ytext = ydoc.getText('content')

    const writes: Array<{ updateId: string; seqPromise: Promise<void> }> = []
    for (let i = 0; i < 10; i += 1) {
      let delta: Uint8Array | null = null
      const capture = (u: Uint8Array) => {
        delta = u
      }
      ydoc.on('update', capture)
      ytext.insert(ytext.length, `chunk-${i}\n`)
      ydoc.off('update', capture)
      const updateId = `race-upd-${i}`
      writes.push({
        updateId,
        seqPromise: coordinator.persistYjsUpdate({
          userId: 'user-race',
          workspaceId: 'ws-race',
          fileId: 'file-race',
          name: 'race.java',
          path: '/race.java',
          language: 'java',
          updateId,
          updateBase64: uint8ArrayToBase64(delta!),
          ydoc,
          serverSequence: i,
          snapshotVersion: 0,
          fileRevision: 1,
        }),
      })
    }

    await Promise.all(writes.map((w) => w.seqPromise))
    // Only the initial baseline record wrote a full snapshot across 10 incremental edits (< 25 threshold)
    expect(snapshotWrites).toBe(1)

    const pendingBeforeAck = await coordinator.listPendingOperations('user-race', 'ws-race', 'file-race')
    expect(pendingBeforeAck).toHaveLength(10)
    expect(pendingBeforeAck.map((p) => p.localSequence)).toEqual([1, 2, 3, 4, 5, 6, 7, 8, 9, 10])

    // Confirm all concurrently and verify zero leaked orphan operations in IndexedDB
    await Promise.all(
      writes.map((w, idx) =>
        coordinator.confirmYjsUpdateSynced('user-race', 'ws-race', 'file-race', w.updateId, idx + 1, 0, ydoc),
      ),
    )
    const pendingAfterAck = await coordinator.listPendingOperations('user-race', 'ws-race', 'file-race')
    expect(pendingAfterAck).toHaveLength(0)
    const recovered = await coordinator.recoverYjsDocument('user-race', 'ws-race', 'file-race')
    expect(recovered.status).toBe('RECOVERED')
    ydoc.destroy()
  })

  it('decouples STOMP send from slow IndexedDB writes, recovers transient persistence failures via watchdog, and quarantines repeated invalid batches', async () => {
    const idbFactory = createMemoryIndexedDbFactory()
    const store = new IndexedDbOfflineStore(() => idbFactory)
    const origAppend = store.appendPendingOperations.bind(store)
    store.appendPendingOperations = async (records, updatedDocSnapshot, metaUpdate) => {
      await new Promise((r) => setTimeout(r, 45))
      return origAppend(records, updatedDocSnapshot, metaUpdate)
    }

    const coordinator = new OfflinePersistenceCoordinator(store)
    const monitor = {
      getSnapshot: () => ({
        browserOnline: true,
        backendReachable: true,
        lastCheckedAt: null,
        lastTransitionAt: null,
      }),
      subscribe: () => () => undefined,
    } as unknown as OfflineReconnectionMonitor

    const broker = new InMemoryYjsStompBroker()
    // First delivery fails transiently, second succeeds via exponential-backoff retry watchdog (~1500ms)
    broker.nextUpdateErrorQueue.push('PERSISTENCE_FAILED')

    const alice = broker.createClient('user-watchdog')
    const bob = broker.createClient('user-watchdog-peer')
    const mgrA = new YjsCollaborationManager(alice.client, {
      userId: 'user-watchdog',
      offlineCoordinator: coordinator,
      reconnectionMonitor: monitor,
    })
    const mgrB = new YjsCollaborationManager(bob.client, {
      userId: 'user-watchdog-peer',
      offlineCoordinator: {
        isStorageAvailable: () => false,
        onStorageError: () => () => undefined,
      } as unknown as OfflinePersistenceCoordinator,
      reconnectionMonitor: monitor,
    })

    alice.client.connect()
    bob.client.connect()
    mgrA.openDocument('ws-wd', 'file-wd', { name: 'Watch.java', path: '/Watch.java' })
    mgrB.openDocument('ws-wd', 'file-wd', { name: 'Watch.java', path: '/Watch.java' })

    const modelA = createInteractiveModel('')
    const modelB = createInteractiveModel('')
    mgrA.bindMonacoModel('ws-wd', 'file-wd', modelA)
    mgrB.bindMonacoModel('ws-wd', 'file-wd', modelB)
    await new Promise((r) => setTimeout(r, 40))

    modelA.simulateUserEdit(0, 0, 'WATCHDOG_OK')
    // STOMP publish occurs within ~110ms (80ms Yjs batch), before slow IDB + watchdog finishes retry
    await new Promise((r) => setTimeout(r, 120))
    const publishedCount = broker.publishedMessages.filter((m) => m.destination.endsWith('/update')).length
    expect(publishedCount).toBeGreaterThanOrEqual(1)
    expect(mgrA.getDiagnostics('ws-wd', 'file-wd')?.syncStatus).toBe('error')

    // Wait for automatic 1500ms backoff retry watchdog to resend and recover cleanly
    await new Promise((r) => setTimeout(r, 1700))
    expect(mgrA.getDiagnostics('ws-wd', 'file-wd')?.syncStatus).toBe('synchronized')
    expect(mgrA.getDiagnostics('ws-wd', 'file-wd')?.pendingAckCount).toBe(0)
    expect(modelB.getValue()).toBe('WATCHDOG_OK')

    // Repeated INVALID_MESSAGE quarantine ensures permanently corrupted batch doesn't trap Synchronizing (N)
    broker.nextUpdateErrorQueue.push('INVALID_MESSAGE', 'INVALID_MESSAGE')
    modelA.simulateUserEdit(modelA.getValue().length, 0, '_BAD')
    await new Promise((r) => setTimeout(r, 1800))
    expect(mgrA.getDiagnostics('ws-wd', 'file-wd')?.pendingAckCount).toBe(0)

    mgrA.dispose()
    mgrB.dispose()
    alice.client.disconnect()
    bob.client.disconnect()
  })

  it('converges on rapid typing and 10KB paste while recording low stage latencies', async () => {
    const broker = new InMemoryYjsStompBroker()
    const offlineMock = {
      isStorageAvailable: () => false,
      onStorageError: () => () => undefined,
    } as unknown as OfflinePersistenceCoordinator
    const monitor = {
      getSnapshot: () => ({
        browserOnline: true,
        backendReachable: true,
        lastCheckedAt: null,
        lastTransitionAt: null,
      }),
      subscribe: () => () => undefined,
    } as unknown as OfflineReconnectionMonitor

    const clientA = broker.createClient('perf-a')
    const clientB = broker.createClient('perf-b')
    const mgrA = new YjsCollaborationManager(clientA.client, {
      userId: 'perf-a',
      offlineCoordinator: offlineMock,
      reconnectionMonitor: monitor,
    })
    const mgrB = new YjsCollaborationManager(clientB.client, {
      userId: 'perf-b',
      offlineCoordinator: offlineMock,
      reconnectionMonitor: monitor,
    })

    clientA.client.connect()
    clientB.client.connect()
    mgrA.openDocument('ws-perf', 'file-perf', { name: 'Big.java', path: '/Big.java' })
    mgrB.openDocument('ws-perf', 'file-perf', { name: 'Big.java', path: '/Big.java' })

    const modelA = createInteractiveModel('')
    const modelB = createInteractiveModel('')
    mgrA.bindMonacoModel('ws-perf', 'file-perf', modelA)
    mgrB.bindMonacoModel('ws-perf', 'file-perf', modelB)
    await new Promise((r) => setTimeout(r, 30))

    // Large 10KB paste from A + concurrent edit from B
    const largeChunk = 'public void syncStep() { /* block_payload_1234567890 */ }\n'.repeat(180)
    expect(largeChunk.length).toBeGreaterThan(10_000)
    modelA.simulateUserEdit(0, 0, largeChunk)
    modelB.simulateUserEdit(0, 0, '// header comment\n')
    await new Promise((r) => setTimeout(r, 150))

    expect(modelA.getValue()).toBe(modelB.getValue())
    expect(modelB.getValue()).toContain('// header comment\n')
    expect(modelB.getValue().length).toBeGreaterThan(10_000)

    const perfA = mgrA.getPerfSnapshot('ws-perf', 'file-perf')
    const perfB = mgrB.getPerfSnapshot('ws-perf', 'file-perf')
    expect(perfA.batchFlushCount).toBeGreaterThanOrEqual(1)
    expect(perfA.ackRtt.sampleCount).toBeGreaterThanOrEqual(1)
    expect(perfB.remoteApply.sampleCount).toBeGreaterThanOrEqual(1)

    mgrA.dispose()
    mgrB.dispose()
    clientA.client.disconnect()
    clientB.client.disconnect()
  })

  it('synchronizes Yjs Awareness states across peers, stamps server identity, and clears awareness on close', async () => {
    const broker = new InMemoryYjsStompBroker()
    const offlineMock = {
      isStorageAvailable: () => false,
      onStorageError: () => () => undefined,
    } as unknown as OfflinePersistenceCoordinator
    const monitor = {
      getSnapshot: () => ({
        browserOnline: true,
        backendReachable: true,
        lastCheckedAt: null,
        lastTransitionAt: null,
      }),
      subscribe: () => () => undefined,
    } as unknown as OfflineReconnectionMonitor

    const peerA = broker.createClient('aware-a')
    const peerB = broker.createClient('aware-b')
    const mgrA = new YjsCollaborationManager(peerA.client, {
      userId: 'aware-a',
      offlineCoordinator: offlineMock,
      reconnectionMonitor: monitor,
    })
    const mgrB = new YjsCollaborationManager(peerB.client, {
      userId: 'aware-b',
      offlineCoordinator: offlineMock,
      reconnectionMonitor: monitor,
    })

    peerA.client.connect()
    peerB.client.connect()
    mgrA.openDocument('ws-aw', 'file-aw', { name: 'Aware.ts', path: '/Aware.ts' })
    const modelA = createInteractiveModel('')
    const editorA = {
      getModel: () => modelA,
      getPosition: () => ({ lineNumber: 1, column: 1 }),
      getSelection: () => ({
        selectionStartLineNumber: 1,
        selectionStartColumn: 1,
        positionLineNumber: 1,
        positionColumn: 1,
        getStartPosition: () => ({ lineNumber: 1, column: 1 }),
        getEndPosition: () => ({ lineNumber: 1, column: 1 }),
        getDirection: () => 0,
      }),
    }
    mgrA.bindMonacoModel('ws-aw', 'file-aw', modelA, editorA)
    await new Promise((r) => setTimeout(r, 30))

    modelA.simulateUserEdit(0, 0, 'hello awareness')
    mgrA.getYjsDocumentManager().updateLocalAwarenessCursorSelection('file-aw', 2, 7, 'ws-aw')
    await new Promise((r) => setTimeout(r, 140))

    // Late joiner B joins AFTER A updated awareness -> B must receive A's awareness + content
    mgrB.openDocument('ws-aw', 'file-aw', { name: 'Aware.ts', path: '/Aware.ts' })
    const modelB = createInteractiveModel('')
    mgrB.bindMonacoModel('ws-aw', 'file-aw', modelB)
    await new Promise((r) => setTimeout(r, 100))

    const awarenessA = mgrA.getYjsDocumentManager().getAwareness('file-aw', 'ws-aw')!
    const awarenessB = mgrB.getYjsDocumentManager().getAwareness('file-aw', 'ws-aw')!
    const remoteStateOnB = awarenessB.getStates().get(awarenessA.clientID)
    expect(remoteStateOnB?.user).toMatchObject({ id: 'aware-a', name: 'aware-a', color: '#38BDF8' })
    expect(remoteStateOnB?.selection).toBeTruthy()

    // Closing A's document removes A's awareness state on B immediately (no stale cursor/awareness)
    mgrA.closeDocument('ws-aw', 'file-aw')
    await new Promise((r) => setTimeout(r, 80))
    expect(awarenessB.getStates().get(awarenessA.clientID)).toBeUndefined()

    mgrA.dispose()
    mgrB.dispose()
    peerA.client.disconnect()
    peerB.client.disconnect()
  })

  it('throttles duplicate update retries while ACKs are in flight and skips duplicate join on connectionId ack fill', async () => {
    const broker = new InMemoryYjsStompBroker()
    broker.dropNextUpdateAck = true

    const offlineMock = {
      isStorageAvailable: () => false,
      onStorageError: () => () => undefined,
    } as unknown as OfflinePersistenceCoordinator
    const monitor = {
      getSnapshot: () => ({
        browserOnline: true,
        backendReachable: true,
        lastCheckedAt: null,
        lastTransitionAt: null,
      }),
      subscribe: () => () => undefined,
    } as unknown as OfflineReconnectionMonitor

    const peer = broker.createClient('retry-guard-user')
    const mgr = new YjsCollaborationManager(peer.client, {
      userId: 'retry-guard-user',
      offlineCoordinator: offlineMock,
      reconnectionMonitor: monitor,
    })

    peer.client.connect()
    mgr.openDocument('ws-rg', 'file-rg', { name: 'Guard.ts', path: '/Guard.ts' })
    const model = createInteractiveModel('')
    mgr.bindMonacoModel('ws-rg', 'file-rg', model)
    await new Promise((r) => setTimeout(r, 40))

    // Initial connect sent 1 join (not 2 despite connectionId transition on ack)
    const joinCountBeforeEdit = broker.publishedMessages.filter((m) =>
      m.destination.endsWith('/join'),
    ).length
    expect(joinCountBeforeEdit).toBe(1)

    // User types -> 1st update frame transmitted, server drops ACK simulating slow persistence.
    model.simulateUserEdit(0, 0, 'abc')
    await new Promise((r) => setTimeout(r, 130))

    // Subsequent DOCUMENT_SYNC_RESPONSE arrival within MIN_RETRY_AGE_MS must NOT re-flood the update
    const sentUpdatesAfterEdit = broker.publishedMessages.filter((m) =>
      m.destination.endsWith('/update'),
    ).length
    expect(sentUpdatesAfterEdit).toBe(1)

    mgr.dispose()
    peer.client.disconnect()
  })
})
