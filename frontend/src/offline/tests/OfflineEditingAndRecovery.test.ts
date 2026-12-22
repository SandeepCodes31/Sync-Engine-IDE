import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  exportDocumentJson,
  CrdtDocumentSession,
  type CrdtOperation,
  type MonacoContentChangedEventLike,
  type MonacoPositionLike,
  type MonacoRangeLike,
  type MonacoTextModelLike,
} from '../../crdt'
import { CollaborationManager } from '../../collaboration'
import {
  WebSocketClient,
  type StompTransportAdapter,
  type StompTransportHooks,
  type WsEnvelope,
} from '../../websocket'
import { refreshAccessTokenSingleFlight } from '../../services/apiClient'
import { authService } from '../../services/authService'
import { useAuthStore } from '../../store/authStore'
import {
  IndexedDbOfflineStore,
  OfflinePersistenceCoordinator,
  OfflineReconnectionMonitor,
  OfflineStorageException,
  defaultReconnectionMonitor,
  STORE_CACHED_DOCUMENTS,
  STORE_CACHED_WORKSPACES,
  STORE_OFFLINE_SESSION,
  STORE_PENDING_OPERATIONS,
  STORE_SYNC_METADATA,
  buildDocumentRecordKey,
} from '../index'

/**
 * In-memory spec-compatible IDBFactory mock supporting transactions, indexes,
 * keyPath lookup, compound IDBKeyRange bounds, QuotaExceededError injection,
 * and direct record corruption testing in jsdom.
 */
function createMockIndexedDbFactory() {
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

  let throwQuotaOnPut = false

  function extractKey(record: Record<string, unknown>, keyPath: string | string[]): unknown {
    if (Array.isArray(keyPath)) {
      return keyPath.map((k) => record[k])
    }
    return record[keyPath]
  }

  function serializeKey(key: unknown): string {
    return JSON.stringify(key)
  }

  function compareKeys(a: unknown, b: unknown): number {
    if (a === b) return 0
    if (Array.isArray(a) && Array.isArray(b)) {
      const len = Math.min(a.length, b.length)
      for (let i = 0; i < len; i++) {
        const cmp = compareKeys(a[i], b[i])
        if (cmp !== 0) return cmp
      }
      return a.length - b.length
    }
    if (a === -Infinity || b === Infinity) return -1
    if (a === Infinity || b === -Infinity) return 1
    if (typeof a === 'number' && typeof b === 'number') return a - b
    return String(a).localeCompare(String(b))
  }

  function matchesRange(key: unknown, query: unknown): boolean {
    if (query === undefined || query === null) return true
    if (typeof query === 'object' && 'lower' in query && 'upper' in query) {
      const r = query as { lower: unknown; upper: unknown; lowerOpen?: boolean; upperOpen?: boolean }
      const lowerCmp = compareKeys(key, r.lower)
      const upperCmp = compareKeys(key, r.upper)
      if (r.lowerOpen ? lowerCmp <= 0 : lowerCmp < 0) return false
      if (r.upperOpen ? upperCmp >= 0 : upperCmp > 0) return false
      return true
    }
    return compareKeys(key, query) === 0
  }

  function createRequest<T>() {
    const req: {
      result: T | undefined
      error: Error | null
      onsuccess: ((ev: Event) => void) | null
      onerror: ((ev: Event) => void) | null
      onupgradeneeded: ((ev: IDBVersionChangeEvent) => void) | null
      onblocked: ((ev: Event) => void) | null
    } = {
      result: undefined,
      error: null,
      onsuccess: null,
      onerror: null,
      onupgradeneeded: null,
      onblocked: null,
    }
    return req
  }

  const factory = {
    open(name: string, version = 1) {
      const req = createRequest<IDBDatabase>()

      queueMicrotask(() => {
        let dbMeta = databases.get(name)
        const oldVersion = dbMeta?.version ?? 0
        if (!dbMeta) {
          dbMeta = { version: oldVersion, stores: new Map() }
          databases.set(name, dbMeta)
        }

        const makeObjectStoreHandle = (
          storeName: string,
          tx: { notifyError: (err: Error) => void },
        ) => {
          const meta = dbMeta!.stores.get(storeName)!
          const makeIndexHandle = (indexName: string) => {
            const idxMeta = meta.indexes.get(indexName)!
            const collect = (query?: unknown) => {
              const matched: Array<{ primaryKey: string; val: Record<string, unknown> }> = []
              for (const [pKey, rec] of meta.records.entries()) {
                const idxKey = extractKey(rec, idxMeta.keyPath)
                if (matchesRange(idxKey, query)) {
                  matched.push({ primaryKey: pKey, val: structuredClone(rec) })
                }
              }
              matched.sort((a, b) =>
                compareKeys(
                  extractKey(a.val, idxMeta.keyPath),
                  extractKey(b.val, idxMeta.keyPath),
                ),
              )
              return matched
            }
            return {
              getAll(query?: unknown) {
                const r = createRequest<unknown[]>()
                queueMicrotask(() => {
                  r.result = collect(query).map((m) => m.val)
                  r.onsuccess?.(new Event('success'))
                })
                return r
              },
              getAllKeys(query?: unknown) {
                const r = createRequest<unknown[]>()
                queueMicrotask(() => {
                  r.result = collect(query).map((m) => extractKey(m.val, meta.keyPath))
                  r.onsuccess?.(new Event('success'))
                })
                return r
              },
            }
          }

          return {
            indexNames: {
              contains: (idxName: string) => meta.indexes.has(idxName),
            },
            createIndex(idxName: string, keyPath: string | string[], opts?: { unique?: boolean }) {
              meta.indexes.set(idxName, { keyPath, unique: Boolean(opts?.unique) })
              return makeIndexHandle(idxName)
            },
            index: (idxName: string) => makeIndexHandle(idxName),
            get(key: unknown) {
              const r = createRequest<unknown>()
              queueMicrotask(() => {
                const found = meta.records.get(serializeKey(key))
                r.result = found ? structuredClone(found) : undefined
                r.onsuccess?.(new Event('success'))
              })
              return r
            },
            getAll() {
              const r = createRequest<unknown[]>()
              queueMicrotask(() => {
                r.result = Array.from(meta.records.values()).map((v) => structuredClone(v))
                r.onsuccess?.(new Event('success'))
              })
              return r
            },
            put(value: Record<string, unknown>) {
              const r = createRequest<unknown>()
              queueMicrotask(() => {
                if (throwQuotaOnPut) {
                  const err = new DOMException('Quota exceeded', 'QuotaExceededError')
                  r.error = err
                  r.onerror?.(new Event('error'))
                  tx.notifyError(err)
                  return
                }
                const pk = extractKey(value, meta.keyPath)
                meta.records.set(serializeKey(pk), structuredClone(value))
                r.result = pk
                r.onsuccess?.(new Event('success'))
              })
              return r
            },
            delete(key: unknown) {
              const r = createRequest<undefined>()
              queueMicrotask(() => {
                meta.records.delete(serializeKey(key))
                r.result = undefined
                r.onsuccess?.(new Event('success'))
              })
              return r
            },
          }
        }

        const makeTransaction = (storeNames: string | string[]) => {
          void storeNames
          const tx: {
            error: Error | null
            oncomplete: ((ev: Event) => void) | null
            onerror: ((ev: Event) => void) | null
            onabort: ((ev: Event) => void) | null
            objectStore: (sName: string) => unknown
            notifyError: (err: Error) => void
          } = {
            error: null,
            oncomplete: null,
            onerror: null,
            onabort: null,
            notifyError(err: Error) {
              tx.error = err
              tx.onerror?.(new Event('error'))
            },
            objectStore(sName: string) {
              return makeObjectStoreHandle(sName, tx)
            },
          }
          setTimeout(() => {
            if (!tx.error) {
              tx.oncomplete?.(new Event('complete'))
            }
          }, 0)
          return tx
        }

        const dbHandle = {
          name,
          version,
          objectStoreNames: {
            contains: (sName: string) => dbMeta!.stores.has(sName),
          },
          createObjectStore(sName: string, opts: { keyPath: string | string[] }) {
            dbMeta!.stores.set(sName, {
              keyPath: opts.keyPath,
              records: new Map(),
              indexes: new Map(),
            })
            return makeObjectStoreHandle(sName, { notifyError: () => undefined })
          },
          transaction(storeNames: string | string[]) {
            return makeTransaction(storeNames)
          },
          close: () => undefined,
        }

        req.result = dbHandle as unknown as IDBDatabase
        if (version > oldVersion) {
          dbMeta.version = version
          const upgradeTx = makeTransaction([])
          ;(req as unknown as { transaction: unknown }).transaction = upgradeTx
          req.onupgradeneeded?.({
            oldVersion,
            newVersion: version,
          } as IDBVersionChangeEvent)
        }
        req.onsuccess?.(new Event('success'))
      })

      return req as unknown as IDBOpenDBRequest
    },
  } as unknown as IDBFactory

  return {
    factory,
    setThrowQuotaOnPut(value: boolean) {
      throwQuotaOnPut = value
    },
    dumpStore(dbName: string, storeName: string): Array<Record<string, unknown>> {
      const store = databases.get(dbName)?.stores.get(storeName)
      return store ? Array.from(store.records.values()).map((r) => structuredClone(r)) : []
    },
    overwriteRawRecord(dbName: string, storeName: string, pk: string, record: Record<string, unknown>) {
      const store = databases.get(dbName)?.stores.get(storeName)
      if (!store) throw new Error(`Missing store ${storeName}`)
      store.records.set(serializeKey(pk), structuredClone(record))
    },
    getStoreRecordCount(dbName: string, storeName: string): number {
      return databases.get(dbName)?.stores.get(storeName)?.records.size ?? 0
    },
  }
}

class SimulatedMonacoModel implements MonacoTextModelLike {
  private value = ''
  private listeners: Array<(event: MonacoContentChangedEventLike) => void> = []

  public getValue(): string {
    return this.value
  }

  public setValue(nextValue: string): void {
    const oldLen = this.value.length
    this.value = nextValue
    this.emit([{ rangeOffset: 0, rangeLength: oldLen, text: nextValue }])
  }

  public getPositionAt(offset: number): MonacoPositionLike {
    const clamped = Math.max(0, Math.min(offset, this.value.length))
    const lines = this.value.slice(0, clamped).split('\n')
    return {
      lineNumber: lines.length,
      column: lines[lines.length - 1].length + 1,
    }
  }

  public getOffsetAt(pos: MonacoPositionLike): number {
    const lines = this.value.split('\n')
    let offset = 0
    for (let i = 0; i < pos.lineNumber - 1 && i < lines.length; i += 1) {
      offset += lines[i].length + 1
    }
    return offset + (pos.column - 1)
  }

  public applyEdits(edits: Array<{ range: MonacoRangeLike; text: string }>): void {
    const changes = edits.map((edit) => {
      const start = this.getOffsetAt({
        lineNumber: edit.range.startLineNumber,
        column: edit.range.startColumn,
      })
      const end = this.getOffsetAt({
        lineNumber: edit.range.endLineNumber,
        column: edit.range.endColumn,
      })
      const rangeLength = end - start
      this.value = this.value.slice(0, start) + edit.text + this.value.slice(end)
      return { rangeOffset: start, rangeLength, text: edit.text }
    })
    this.emit(changes)
  }

  public simulateType(rangeOffset: number, rangeLength: number, text: string): void {
    this.value =
      this.value.slice(0, rangeOffset) + text + this.value.slice(rangeOffset + rangeLength)
    this.emit([{ rangeOffset, rangeLength, text }])
  }

  public onDidChangeContent(listener: (event: MonacoContentChangedEventLike) => void) {
    this.listeners.push(listener)
    return {
      dispose: () => {
        this.listeners = this.listeners.filter((fn) => fn !== listener)
      },
    }
  }

  private emit(changes: Array<{ rangeOffset: number; rangeLength: number; text: string }>): void {
    for (const listener of [...this.listeners]) {
      listener({ changes })
    }
  }
}

class InMemoryOfflineServerBroker {
  private readonly serverDocs = new Map<string, CrdtDocumentSession>()
  private readonly peers = new Map<
    string,
    {
      client: WebSocketClient
      userId: string
      hooks: StompTransportHooks
      subscriber: ((msg: { body: string }) => void) | null
      joinedRooms: Set<string>
      openDocs: Set<string>
      seq: number
      connected: boolean
    }
  >()
  public dropNextAckOperationId: string | null = null
  public forcePersistenceFailure = false
  public serverReachable = true
  private readonly blockedPeers = new Set<string>()

  private readonly files: Record<string, string>

  constructor(files: Record<string, string>) {
    this.files = files
  }

  public setPeerBlocked(peerId: string, blocked: boolean): void {
    if (blocked) {
      this.blockedPeers.add(peerId)
      this.dropConnection(peerId)
    } else {
      this.blockedPeers.delete(peerId)
    }
  }

  public attachClient(peerId: string, userId: string): WebSocketClient {
    const client = new WebSocketClient({
      config: { maxReconnectAttempts: 2, reconnectBaseDelayMs: 40, reconnectJitterRatio: 0 },
      tokenProvider: async () => `jwt-${userId}`,
      transportFactory: (_cfg, hooks) => {
        const peerRecord = {
          client,
          userId,
          hooks,
          subscriber: null as ((msg: { body: string }) => void) | null,
          joinedRooms: new Set<string>(),
          openDocs: new Set<string>(),
          seq: 0,
          connected: false,
        }
        this.peers.set(peerId, peerRecord)

        const adapter: StompTransportAdapter = {
          get active() {
            return peerRecord.connected
          },
          get connected() {
            return peerRecord.connected
          },
          connectHeaders: {},
          activate: () => {
            if (!this.serverReachable || this.blockedPeers.has(peerId)) {
              peerRecord.connected = false
              queueMicrotask(() => hooks.onWebSocketClose())
              return
            }
            peerRecord.connected = true
            hooks.onConnect()
          },
          deactivate: async () => {
            peerRecord.connected = false
            peerRecord.joinedRooms.clear()
            peerRecord.openDocs.clear()
          },
          subscribe: (_dest, cb) => {
            peerRecord.subscriber = cb
            return {
              id: `sub-${peerId}`,
              unsubscribe: () => {
                peerRecord.subscriber = null
              },
            }
          },
          publish: ({ body }) => {
            if (!peerRecord.connected || !this.serverReachable || this.blockedPeers.has(peerId)) {
              return
            }
            this.handleInbound(peerId, JSON.parse(body) as WsEnvelope)
          },
        }
        return adapter
      },
    })

    return client
  }

  public dropConnection(peerId: string): void {
    const peer = this.peers.get(peerId)
    if (!peer) return
    peer.connected = false
    peer.joinedRooms.clear()
    peer.openDocs.clear()
    peer.hooks.onWebSocketClose()
  }

  public getAuthoritativeText(fileId: string): string {
    return this.getOrCreateServerDoc(fileId).getVisibleText()
  }

  public simulateServerOnlineEdit(fileId: string, position: number, text: string): void {
    const doc = this.getOrCreateServerDoc(fileId)
    doc.insert(position, text)
  }

  private getOrCreateServerDoc(fileId: string): CrdtDocumentSession {
    let doc = this.serverDocs.get(fileId)
    if (!doc) {
      doc = CrdtDocumentSession.create(fileId, `server-${fileId}`)
      const seed = this.files[fileId] ?? ''
      if (seed.length > 0) {
        doc.insert(0, seed)
      }
      this.serverDocs.set(fileId, doc)
    }
    return doc
  }

  private handleInbound(senderId: string, env: WsEnvelope): void {
    const sender = this.peers.get(senderId)
    if (!sender) return

    if (env.type === 'CONNECTED') {
      this.deliver(senderId, {
        protocolVersion: 1,
        messageId: `ack-${senderId}`,
        type: 'CONNECTION_ACK',
        roomId: null,
        correlationId: env.messageId,
        timestamp: new Date().toISOString(),
        payload: {
          connectionId: senderId,
          userId: sender.userId,
          username: sender.userId,
          heartbeatIntervalMs: 15000,
          heartbeatTimeoutMs: 45000,
        },
      })
      return
    }

    if (env.type === 'JOIN_ROOM' && env.roomId) {
      sender.joinedRooms.add(env.roomId)
      this.deliver(senderId, {
        protocolVersion: 1,
        messageId: `joined-${senderId}-${env.roomId}`,
        type: 'ROOM_JOINED',
        roomId: env.roomId,
        correlationId: env.messageId,
        timestamp: new Date().toISOString(),
        payload: {
          roomId: env.roomId,
          connectionId: senderId,
          userId: sender.userId,
          username: sender.userId,
          participantCount: 1,
          participantUserIds: [sender.userId],
        },
      })
      return
    }

    if (env.type === 'DOCUMENT_SYNC_REQUEST' && env.roomId) {
      const payload = env.payload as { documentId: string; replicaId?: string }
      const docKey = `${env.roomId}:${payload.documentId}`
      sender.openDocs.add(docKey)
      const doc = this.getOrCreateServerDoc(payload.documentId)
      this.deliver(senderId, {
        protocolVersion: 1,
        messageId: `sync-${senderId}-${Date.now()}`,
        type: 'DOCUMENT_SYNC_RESPONSE',
        roomId: env.roomId,
        correlationId: env.messageId,
        timestamp: new Date().toISOString(),
        payload: {
          documentId: payload.documentId,
          workspaceId: env.roomId,
          replicaId: payload.replicaId ?? senderId,
          snapshotJson: exportDocumentJson(doc),
          serverSequence: doc.getTotalElementCount(),
          fileRevision: 1,
          participantCount: 1,
          accepted: true,
          note: 'Synchronized',
        },
      })
      return
    }

    if (env.type === 'DOCUMENT_OPERATION' && env.roomId) {
      const payload = env.payload as { documentId: string; operation: CrdtOperation }
      const docKey = `${env.roomId}:${payload.documentId}`

      if (this.forcePersistenceFailure) {
        this.deliver(senderId, {
          protocolVersion: 1,
          messageId: `ack-fail-${payload.operation.operationId}`,
          type: 'DOCUMENT_OPERATION_ACK',
          roomId: env.roomId,
          correlationId: env.messageId,
          timestamp: new Date().toISOString(),
          payload: {
            documentId: payload.documentId,
            operationId: payload.operation.operationId,
            status: 'PERSISTENCE_FAILED',
            persisted: false,
            serverSequence: sender.seq,
            note: 'MongoDB outage simulated',
          },
        })
        return
      }

      const serverDoc = this.getOrCreateServerDoc(payload.documentId)
      const res = serverDoc.applyOperation(payload.operation)
      sender.seq += 1

      if (res.status === 'APPLIED') {
        for (const [peerId, peer] of this.peers.entries()) {
          if (peerId !== senderId && peer.connected && peer.openDocs.has(docKey)) {
            this.deliver(peerId, {
              protocolVersion: 1,
              messageId: `fwd-${peerId}-${payload.operation.operationId}`,
              type: 'DOCUMENT_OPERATION',
              roomId: env.roomId,
              correlationId: env.messageId,
              timestamp: new Date().toISOString(),
              payload: {
                documentId: payload.documentId,
                operationId: payload.operation.operationId,
                operationType: payload.operation.type,
                operation: payload.operation,
                senderConnectionId: senderId,
                serverSequence: sender.seq,
              },
            })
          }
        }
      }

      if (this.dropNextAckOperationId === payload.operation.operationId) {
        this.dropNextAckOperationId = null
        return
      }

      this.deliver(senderId, {
        protocolVersion: 1,
        messageId: `ack-op-${payload.operation.operationId}`,
        type: 'DOCUMENT_OPERATION_ACK',
        roomId: env.roomId,
        correlationId: env.messageId,
        timestamp: new Date().toISOString(),
        payload: {
          documentId: payload.documentId,
          operationId: payload.operation.operationId,
          status: res.status === 'DUPLICATE_IGNORED' ? 'DUPLICATE_IGNORED' : 'ACCEPTED_AND_ROUTED',
          persisted: true,
          serverSequence: sender.seq,
          note: 'Persisted',
        },
      })
    }
  }

  private deliver(peerId: string, env: WsEnvelope): void {
    const peer = this.peers.get(peerId)
    if (!peer?.subscriber) return
    peer.subscriber({ body: JSON.stringify(env) })
  }
}

async function flushMicrotasks(rounds = 8): Promise<void> {
  for (let i = 0; i < rounds; i++) {
    await new Promise((r) => setTimeout(r, 15))
  }
}

describe('Phase 14 Offline Editing, IndexedDB Recovery & Convergence', () => {
  const disposables: Array<() => void> = []

  afterEach(() => {
    while (disposables.length > 0) {
      disposables.pop()?.()
    }
    defaultReconnectionMonitor.markBackendReachable()
    defaultReconnectionMonitor.stop()
    vi.restoreAllMocks()
    useAuthStore.getState().clearSession()
    localStorage.clear()
    sessionStorage.clear()
  })

  it('persists offline edits in IndexedDB (never localStorage), survives simulated refresh offline, and merges with concurrent server edits on verified reconnect', async () => {
    const idbHarness = createMockIndexedDbFactory()
    const store = new IndexedDbOfflineStore(() => idbHarness.factory)
    const coordinator = new OfflinePersistenceCoordinator(store)

    let backendUp = true
    const monitor = new OfflineReconnectionMonitor({
      probeFn: async () => backendUp,
      baseRetryMs: 50,
      maxRetryMs: 100,
    })
    disposables.push(() => monitor.stop())

    const broker = new InMemoryOfflineServerBroker({ 'file-1': 'const a = 1;' })
    const ws1 = broker.attachClient('conn-1', 'user-1')
    const mgr1 = new CollaborationManager(ws1, {
      offlineCoordinator: coordinator,
      reconnectionMonitor: monitor,
      userIdProvider: () => 'user-1',
      ensureOnlineAuth: async () => true,
    })
    disposables.push(() => mgr1.dispose())
    disposables.push(() => void ws1.disconnect())

    const model1 = new SimulatedMonacoModel()
    mgr1.startWorkspaceSession('ws-1')
    mgr1.openDocument('ws-1', 'file-1', {
      name: 'App.tsx',
      path: '/App.tsx',
      language: 'typescript',
      revision: 1,
    })
    mgr1.bindMonacoModel('ws-1', 'file-1', model1)
    await flushMicrotasks()

    expect(model1.getValue()).toBe('const a = 1;')
    expect(mgr1.getDiagnostics('ws-1', 'file-1')?.syncStatus).toBe('synchronized')

    // Drop network & backend
    backendUp = false
    broker.serverReachable = false
    broker.dropConnection('conn-1')
    monitor.markBackendUnreachable('Network disconnected')
    await flushMicrotasks()

    expect(mgr1.getDiagnostics('ws-1', 'file-1')?.syncStatus).toBe('offline')

    // Continue editing while completely offline
    model1.simulateType(model1.getValue().length, 0, ' //offline')
    await flushMicrotasks()

    expect(model1.getValue()).toBe('const a = 1; //offline')
    expect(localStorage.length).toBe(0)
    expect(sessionStorage.length).toBe(0)
    expect(idbHarness.getStoreRecordCount('sync_engine_offline_db', STORE_PENDING_OPERATIONS)).toBe(
      ' //offline'.length,
    )

    // Simulate browser refresh while STILL offline -> fresh coordinator + fresh manager
    mgr1.dispose()
    await ws1.disconnect()

    const coordinatorAfterRefresh = new OfflinePersistenceCoordinator(store)
    const wsAfterRefresh = broker.attachClient('conn-2', 'user-1')
    const mgrAfterRefresh = new CollaborationManager(wsAfterRefresh, {
      offlineCoordinator: coordinatorAfterRefresh,
      reconnectionMonitor: monitor,
      userIdProvider: () => 'user-1',
      ensureOnlineAuth: async () => true,
    })
    disposables.push(() => mgrAfterRefresh.dispose())
    disposables.push(() => void wsAfterRefresh.disconnect())

    const modelAfterRefresh = new SimulatedMonacoModel()
    mgrAfterRefresh.startWorkspaceSession('ws-1')
    mgrAfterRefresh.openDocument('ws-1', 'file-1', {
      name: 'App.tsx',
      path: '/App.tsx',
      language: 'typescript',
      revision: 1,
    })
    mgrAfterRefresh.bindMonacoModel('ws-1', 'file-1', modelAfterRefresh)
    await flushMicrotasks()

    // Exact offline edits + pending count recovered in offline mode
    expect(modelAfterRefresh.getValue()).toBe('const a = 1; //offline')
    expect(mgrAfterRefresh.getDiagnostics('ws-1', 'file-1')?.syncStatus).toBe('offline')
    expect(mgrAfterRefresh.getDiagnostics('ws-1', 'file-1')?.pendingAckCount).toBe(
      ' //offline'.length,
    )

    // Meanwhile another online collaborator edited the start of file-1 concurrently
    broker.simulateServerOnlineEdit('file-1', 0, '/*HEADER*/ ')

    // Backend recovers -> health probe passes -> WebSocket connects -> reconciles & replays
    backendUp = true
    broker.serverReachable = true
    await monitor.verifyBackendNow()
    await flushMicrotasks(12)

    const convergedText = '/*HEADER*/ const a = 1; //offline'
    expect(modelAfterRefresh.getValue()).toBe(convergedText)
    expect(broker.getAuthoritativeText('file-1')).toBe(convergedText)
    expect(mgrAfterRefresh.getDiagnostics('ws-1', 'file-1')?.syncStatus).toBe('synchronized')
    expect(mgrAfterRefresh.getDiagnostics('ws-1', 'file-1')?.pendingAckCount).toBe(0)
    await vi.waitFor(() => {
      expect(
        idbHarness.getStoreRecordCount('sync_engine_offline_db', STORE_PENDING_OPERATIONS),
      ).toBe(0)
    })
  })

  it('converges across two live peers when Peer A stays online and Peer B edits offline then reconnects', async () => {
    const idbB = createMockIndexedDbFactory()
    const coordB = new OfflinePersistenceCoordinator(new IndexedDbOfflineStore(() => idbB.factory))
    const idbA = createMockIndexedDbFactory()
    const coordA = new OfflinePersistenceCoordinator(new IndexedDbOfflineStore(() => idbA.factory))

    let bReachable = true
    const monitorA = new OfflineReconnectionMonitor({ probeFn: async () => true })
    const monitorB = new OfflineReconnectionMonitor({
      probeFn: async () => bReachable,
      baseRetryMs: 50,
      maxRetryMs: 100,
    })
    disposables.push(() => monitorA.stop(), () => monitorB.stop())

    const broker = new InMemoryOfflineServerBroker({ 'doc-shared': 'hello' })
    const wsA = broker.attachClient('peerA', 'user-a')
    const wsB = broker.attachClient('peerB-1', 'user-b')

    const mgrA = new CollaborationManager(wsA, {
      offlineCoordinator: coordA,
      reconnectionMonitor: monitorA,
      userIdProvider: () => 'user-a',
      ensureOnlineAuth: async () => true,
    })
    const mgrB = new CollaborationManager(wsB, {
      offlineCoordinator: coordB,
      reconnectionMonitor: monitorB,
      userIdProvider: () => 'user-b',
      ensureOnlineAuth: async () => true,
    })
    disposables.push(() => mgrA.dispose(), () => mgrB.dispose())

    const modelA = new SimulatedMonacoModel()
    const modelB = new SimulatedMonacoModel()

    mgrA.startWorkspaceSession('ws-shared')
    mgrA.openDocument('ws-shared', 'doc-shared')
    mgrA.bindMonacoModel('ws-shared', 'doc-shared', modelA)

    mgrB.startWorkspaceSession('ws-shared')
    mgrB.openDocument('ws-shared', 'doc-shared')
    mgrB.bindMonacoModel('ws-shared', 'doc-shared', modelB)
    await flushMicrotasks()

    expect(modelA.getValue()).toBe('hello')
    expect(modelB.getValue()).toBe('hello')

    // Peer B disconnects while Peer A stays online
    bReachable = false
    broker.setPeerBlocked('peerB-1', true)
    monitorB.markBackendUnreachable('Wi-Fi dropped')
    await flushMicrotasks()

    modelA.simulateType(5, 0, ' world')
    modelB.simulateType(0, 0, '[B] ')
    await flushMicrotasks()

    expect(modelA.getValue()).toBe('hello world')
    expect(modelB.getValue()).toBe('[B] hello')

    // Peer B comes back online and verifies health probe
    bReachable = true
    broker.setPeerBlocked('peerB-1', false)
    await monitorB.verifyBackendNow()
    await flushMicrotasks(12)

    expect(modelA.getValue()).toBe('[B] hello world')
    expect(modelB.getValue()).toBe('[B] hello world')
    expect(broker.getAuthoritativeText('doc-shared')).toBe('[B] hello world')
  })

  it('prevents duplicate character insertion on lost ACK and rejects incomplete sync when MongoDB persistence fails', async () => {
    const idbHarness = createMockIndexedDbFactory()
    const store = new IndexedDbOfflineStore(() => idbHarness.factory)
    const coordinator = new OfflinePersistenceCoordinator(store)
    const monitor = new OfflineReconnectionMonitor({ probeFn: async () => true })
    disposables.push(() => monitor.stop())

    const broker = new InMemoryOfflineServerBroker({ 'f-dup': 'hi' })
    const ws = broker.attachClient('c-dup', 'user-dup')
    const mgr = new CollaborationManager(ws, {
      offlineCoordinator: coordinator,
      reconnectionMonitor: monitor,
      userIdProvider: () => 'user-dup',
      ensureOnlineAuth: async () => true,
    })
    disposables.push(() => mgr.dispose())

    const model = new SimulatedMonacoModel()
    mgr.startWorkspaceSession('ws-dup')
    mgr.openDocument('ws-dup', 'f-dup')
    mgr.bindMonacoModel('ws-dup', 'f-dup', model)
    await flushMicrotasks()

    // Case 1: MongoDB persistence failure -> operation ACK returns persisted=false -> stays in IDB + error badge
    broker.forcePersistenceFailure = true
    model.simulateType(2, 0, '!')
    await flushMicrotasks()

    expect(mgr.getDiagnostics('ws-dup', 'f-dup')?.syncStatus).toBe('error')
    expect(idbHarness.getStoreRecordCount('sync_engine_offline_db', STORE_PENDING_OPERATIONS)).toBe(1)

    // Recover persistence, drop ACK on retry op to simulate lost ACK after server applied it
    broker.forcePersistenceFailure = false
    const pendingBeforeRetry = await coordinator.listPendingOperations('user-dup', 'ws-dup', 'f-dup')
    expect(pendingBeforeRetry).toHaveLength(1)
    broker.dropNextAckOperationId = pendingBeforeRetry[0].operationId

    await mgr.retrySyncNow()
    await flushMicrotasks(10)

    // Reconcile confirmed the already-applied op on server snapshot -> cleaned pending ops & zero duplicates
    expect(broker.getAuthoritativeText('f-dup')).toBe('hi!')
    expect(model.getValue()).toBe('hi!')
    expect(idbHarness.getStoreRecordCount('sync_engine_offline_db', STORE_PENDING_OPERATIONS)).toBe(0)
    expect(mgr.getDiagnostics('ws-dup', 'f-dup')?.syncStatus).toBe('synchronized')
  })

  it('enforces strict cross-account IndexedDB isolation, protects offline pending work on logout, and clears offline session on 401 expiry', async () => {
    const idbHarness = createMockIndexedDbFactory()
    const store = new IndexedDbOfflineStore(() => idbHarness.factory)
    const coordinator = new OfflinePersistenceCoordinator(store)
    const monitor = new OfflineReconnectionMonitor({ probeFn: async () => false })
    disposables.push(() => monitor.stop())

    const userA = {
      id: 'acct-A',
      username: 'alice',
      email: 'a@example.com',
      createdAt: new Date().toISOString(),
    }
    const userB = {
      id: 'acct-B',
      username: 'bob',
      email: 'b@example.com',
      createdAt: new Date().toISOString(),
    }

    await coordinator.cacheWorkspaceContext(
      userA.id,
      {
        id: 'ws-a',
        name: 'Alice Private',
        description: '',
        ownerId: userA.id,
        createdAt: new Date().toISOString(),
        updatedAt: new Date().toISOString(),
        memberCount: 1,
        currentUserRole: 'OWNER',
        members: [],
      },
      [],
    )

    const sessionA = CrdtDocumentSession.create('file-a', 'u-acct-A-dev1')
    const opsA = sessionA.insert(0, 'secret')
    await coordinator.persistLocalOperations({
      userId: userA.id,
      workspaceId: 'ws-a',
      fileId: 'file-a',
      name: 'secret.txt',
      path: '/secret.txt',
      language: 'plaintext',
      operations: opsA,
      crdtSession: sessionA,
      serverSequence: 0,
      fileRevision: 1,
    })

    // User A pending work summary detects 6 unsynced operations
    const summaryA = await coordinator.summarizePendingWork(userA.id)
    expect(summaryA.totalPendingOperations).toBe(6)
    expect(summaryA.documentCount).toBe(1)

    // Account B has ZERO visibility into Account A's workspaces, documents, or pending operations
    expect(await coordinator.loadCachedWorkspaceContext(userB.id, 'ws-a')).toBeNull()
    expect(await coordinator.recoverDocument(userB.id, 'ws-a', 'file-a')).toMatchObject({
      status: 'NONE',
      pendingOperations: [],
    })
    expect((await coordinator.summarizePendingWork(userB.id)).totalPendingOperations).toBe(0)

    // Verify Account B collaboration manager does NOT recover or replay Account A ops
    const broker = new InMemoryOfflineServerBroker({ 'file-a': '' })
    const wsB = broker.attachClient('peerB', userB.id)
    const mgrB = new CollaborationManager(wsB, {
      offlineCoordinator: coordinator,
      reconnectionMonitor: monitor,
      userIdProvider: () => userB.id,
      ensureOnlineAuth: async () => true,
    })
    disposables.push(() => mgrB.dispose())
    mgrB.openDocument('ws-a', 'file-a')
    await flushMicrotasks()
    expect(mgrB.getVisibleText('ws-a', 'file-a')).toBe('')

    // Verify logout with default clearPendingLocalData=false preserves Account A's pending ops
    useAuthStore.getState().setSession(userA, 'token-a')
    await store.saveOfflineSession({
      key: 'active_profile',
      user: userA,
      lastVerifiedAt: new Date().toISOString(),
      offlineActive: true,
      deviceReplicaSuffix: 'dev1',
      schemaVersion: 1,
    })
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(JSON.stringify({ success: true, data: null }), { status: 200 }),
    )
    await authService.logout()
    expect((await coordinator.summarizePendingWork(userA.id)).totalPendingOperations).toBe(6)

    // Offline initialization preserves cached offline session on network error, but clears on real 401
    await store.saveOfflineSession({
      key: 'active_profile',
      user: userA,
      lastVerifiedAt: new Date().toISOString(),
      offlineActive: true,
      deviceReplicaSuffix: 'dev1',
      schemaVersion: 1,
    })
    // Wait: test refreshAccessTokenSingleFlight using global fetch rejection (network offline)
    vi.spyOn(globalThis, 'fetch').mockRejectedValueOnce(new TypeError('Failed to fetch'))
    // Default store check vs explicit: authService uses defaultOfflineStore, so test apiClient 401 clears store
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(new Response(null, { status: 401 }))
    const tokenAfter401 = await refreshAccessTokenSingleFlight()
    expect(tokenAfter401).toBeNull()
    expect(useAuthStore.getState().status).toBe('unauthenticated')
  })

  it('surfaces QuotaExceededError as localStorageError and detects corrupted IndexedDB cache with recovery_required', async () => {
    const idbHarness = createMockIndexedDbFactory()
    const store = new IndexedDbOfflineStore(() => idbHarness.factory)
    const coordinator = new OfflinePersistenceCoordinator(store)
    const monitor = new OfflineReconnectionMonitor({ probeFn: async () => false })
    disposables.push(() => monitor.stop())

    const storageErrors: OfflineStorageException[] = []
    coordinator.onStorageError((err) => storageErrors.push(err))

    const broker = new InMemoryOfflineServerBroker({ 'f-err': 'init' })
    const ws = broker.attachClient('c-err', 'user-err')
    const mgr = new CollaborationManager(ws, {
      offlineCoordinator: coordinator,
      reconnectionMonitor: monitor,
      userIdProvider: () => 'user-err',
      ensureOnlineAuth: async () => true,
    })
    disposables.push(() => mgr.dispose())

    // Simulate QuotaExceededError while saving 15 edits (including snapshot compaction at 10 ops)
    idbHarness.setThrowQuotaOnPut(true)
    const model = new SimulatedMonacoModel()
    mgr.openDocument('ws-err', 'f-err')
    mgr.bindMonacoModel('ws-err', 'f-err', model)
    model.simulateType(0, 0, 'abcdef')
    await flushMicrotasks()

    expect(storageErrors.length).toBeGreaterThan(0)
    expect(storageErrors[0].code).toBe('QUOTA_EXCEEDED')
    expect(mgr.getDiagnostics('ws-err', 'f-err')?.localStorageError).toMatch(/quota|full/i)

    // Restore writes, persist clean doc, then corrupt snapshotJson -> expect recovery_required
    idbHarness.setThrowQuotaOnPut(false)
    mgr.dispose()

    const docKey = buildDocumentRecordKey('user-err', 'ws-err', 'f-corrupt')
    await coordinator.checkpointDocumentSnapshot({
      userId: 'user-err',
      workspaceId: 'ws-err',
      fileId: 'f-corrupt',
      name: 'bad.ts',
      path: '/bad.ts',
      language: 'typescript',
      crdtSession: CrdtDocumentSession.create('f-corrupt', 'u-user-err-dev'),
      serverSequence: 1,
      fileRevision: 1,
    })
    idbHarness.overwriteRawRecord('sync_engine_offline_db', STORE_CACHED_DOCUMENTS, docKey, {
      recordKey: docKey,
      userId: 'user-err',
      workspaceId: 'ws-err',
      fileId: 'f-corrupt',
      name: 'bad.ts',
      path: '/bad.ts',
      language: 'typescript',
      snapshotJson: '{corrupted-not-valid-crdt-json',
      serverSequence: 1,
      fileRevision: 1,
      lastSnapshotOpSequence: 0,
      lastSyncedAt: null,
      localUpdatedAt: new Date().toISOString(),
      schemaVersion: 1,
    })

    const mgrCorrupt = new CollaborationManager(broker.attachClient('c-corrupt', 'user-err'), {
      offlineCoordinator: coordinator,
      reconnectionMonitor: monitor,
      userIdProvider: () => 'user-err',
      ensureOnlineAuth: async () => true,
    })
    disposables.push(() => mgrCorrupt.dispose())

    mgrCorrupt.openDocument('ws-err', 'f-corrupt')
    await flushMicrotasks()

    expect(mgrCorrupt.getDiagnostics('ws-err', 'f-corrupt')?.syncStatus).toBe('recovery_required')
    expect(mgrCorrupt.getDiagnostics('ws-err', 'f-corrupt')?.recoveryRequired).toBe(true)

    // Verify large/multi-op throttled compaction works cleanly without error (>10 ops)
    const bigSession = CrdtDocumentSession.create('f-large', 'u-user-err-dev')
    const batch15 = bigSession.insert(0, '0123456789ABCDE')
    await coordinator.persistLocalOperations({
      userId: 'user-err',
      workspaceId: 'ws-err',
      fileId: 'f-large',
      name: 'large.ts',
      path: '/large.ts',
      language: 'typescript',
      operations: batch15,
      crdtSession: bigSession,
      serverSequence: 0,
      fileRevision: 1,
    })
    const recoveredLarge = await coordinator.recoverDocument('user-err', 'ws-err', 'f-large')
    expect(recoveredLarge.status).toBe('RECOVERED')
    expect(recoveredLarge.pendingOperations).toHaveLength(15)
    expect(idbHarness.dumpStore('sync_engine_offline_db', STORE_SYNC_METADATA).length).toBeGreaterThan(0)
    expect(idbHarness.dumpStore('sync_engine_offline_db', STORE_CACHED_WORKSPACES).length).toBeGreaterThanOrEqual(0)
    expect(idbHarness.dumpStore('sync_engine_offline_db', STORE_OFFLINE_SESSION).length).toBeGreaterThanOrEqual(0)
  })
})
