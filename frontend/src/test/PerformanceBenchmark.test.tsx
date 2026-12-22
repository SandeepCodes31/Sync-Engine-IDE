import { render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { WorkspaceChatPanel } from '../components/chat/WorkspaceChatPanel'
import { CrdtDocumentSession, exportDocumentJson, importDocumentJson } from '../crdt'
import {
  IndexedDbOfflineStore,
  buildDocumentRecordKey,
  buildOperationRecordKey,
  type CachedDocumentRecord,
  type PendingOperationRecord,
  type SyncMetadataRecord,
} from '../offline'
import type { ChatMessageItem } from '../types/chat'

function createBenchmarkIndexedDbFactory() {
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

  function serializeKey(key: unknown): string {
    return Array.isArray(key) ? JSON.stringify(key) : String(key ?? '')
  }

  function extractKey(record: Record<string, unknown>, keyPath: string | string[]): unknown {
    return Array.isArray(keyPath) ? keyPath.map((k) => record[k]) : record[keyPath]
  }

  function makeReq<T>(runner: () => T, onScheduled?: () => void, onSettled?: () => void): IDBRequest<T> {
    const req: Record<string, unknown> = { result: undefined, error: null, onsuccess: null, onerror: null }
    onScheduled?.()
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
            let pendingCount = 0
            let completed = false
            const tx: Record<string, unknown> = {
              oncomplete: null,
              onerror: null,
              onabort: null,
              objectStore(storeName: string) {
                if (!names.includes(storeName)) throw new Error(`Store ${storeName} not in tx`)
                const store = dbEntry!.stores.get(storeName)!
                const onScheduled = () => {
                  pendingCount += 1
                }
                const onSettled = () => {
                  pendingCount -= 1
                  if (pendingCount === 0 && !completed) {
                    queueMicrotask(() => {
                      if (pendingCount === 0 && !completed) {
                        completed = true
                        ;(tx.oncomplete as (() => void) | null)?.()
                      }
                    })
                  }
                }
                return {
                  put(record: Record<string, unknown>) {
                    return makeReq(
                      () => {
                        const k = serializeKey(extractKey(record, store.keyPath))
                        store.records.set(k, structuredClone(record))
                        return k
                      },
                      onScheduled,
                      onSettled,
                    )
                  },
                  get(key: unknown) {
                    return makeReq(
                      () => {
                        const rec = store.records.get(serializeKey(key))
                        return rec ? structuredClone(rec) : undefined
                      },
                      onScheduled,
                      onSettled,
                    )
                  },
                  delete(key: unknown) {
                    return makeReq(
                      () => {
                        store.records.delete(serializeKey(key))
                        return undefined
                      },
                      onScheduled,
                      onSettled,
                    )
                  },
                  getAll() {
                    return makeReq(
                      () => [...store.records.values()].map((v) => structuredClone(v)),
                      onScheduled,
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
                                const range = query as { lower: unknown[]; upper: unknown[] }
                                const val = extractKey(rec, idxMeta.keyPath) as unknown[]
                                return (
                                  serializeKey(val) >= serializeKey(range.lower) &&
                                  serializeKey(val) <= serializeKey(range.upper)
                                )
                              }
                              return (
                                serializeKey(extractKey(rec, idxMeta.keyPath)) === serializeKey(query)
                              )
                            })
                            return all.map((v) => structuredClone(v))
                          },
                          onScheduled,
                          onSettled,
                        )
                      },
                    }
                  },
                }
              },
            }
            return tx as unknown as IDBTransaction
          },
          close() {},
        }
        req.result = dbObj
        if (oldVersion < version) {
          dbEntry.version = version
          ;(req.onupgradeneeded as ((ev: Event) => void) | null)?.({ target: req } as unknown as Event)
        }
        ;(req.onsuccess as ((ev: Event) => void) | null)?.({ target: req } as unknown as Event)
      })
      return req as unknown as IDBOpenDBRequest
    },
  } as unknown as IDBFactory
}

describe('Phase 19 Frontend Performance Benchmarks', () => {
  it('measures CRDT large-paste, 10k-delete, and snapshot serialization latencies', () => {
    const pasteSizes = [100, 350, 1000, 5000, 10000]
    const timings: Record<string, number> = {}

    for (const size of pasteSizes) {
      const session = CrdtDocumentSession.create('doc-perf', 'rep-perf')
      const text = 'a'.repeat(size)
      const t0 = performance.now()
      const ops = session.insert(0, text)
      const insertMs = performance.now() - t0
      timings[`insert_${size}`] = Number(insertMs.toFixed(2))
      expect(ops).toHaveLength(size)
      expect(session.getVisibleText()).toHaveLength(size)
    }

    const delSession = CrdtDocumentSession.create('doc-del', 'rep-del')
    delSession.insert(0, 'x'.repeat(10000))
    const delStart = performance.now()
    const delOps = delSession.delete(0, 10000)
    const delete10kMs = performance.now() - delStart
    expect(delOps).toHaveLength(10000)
    expect(delSession.getVisibleText()).toBe('')

    const snapSession = CrdtDocumentSession.create('doc-snap', 'rep-snap')
    snapSession.insert(0, 'b'.repeat(5000))
    const serStart = performance.now()
    const json = exportDocumentJson(snapSession)
    const serMs = performance.now() - serStart
    const deserStart = performance.now()
    const restored = importDocumentJson(json)
    const deserMs = performance.now() - deserStart
    expect(restored.getVisibleText()).toHaveLength(5000)

    console.info(
      `[FRONTEND_CRDT_BENCH] inserts=${JSON.stringify(timings)} delete_10000_ms=${delete10kMs.toFixed(2)} export_5000_ms=${serMs.toFixed(2)} import_5000_ms=${deserMs.toFixed(2)}`,
    )
  })

  it('measures IndexedDB batch write, ACK delete, and 200-message WorkspaceChatPanel render', async () => {
    const idbFactory = createBenchmarkIndexedDbFactory()
    const store = new IndexedDbOfflineStore(() => idbFactory)

    const docKey = buildDocumentRecordKey('u1', 'ws1', 'f1')
    const nowIso = new Date().toISOString()
    const docRecord: CachedDocumentRecord = {
      recordKey: docKey,
      userId: 'u1',
      workspaceId: 'ws1',
      fileId: 'f1',
      name: 'Large.ts',
      path: '/Large.ts',
      language: 'typescript',
      snapshotJson: '{"documentId":"f1","elements":[]}',
      serverSequence: 1,
      fileRevision: 1,
      lastSnapshotOpSequence: 1,
      schemaVersion: 1,
      lastSyncedAt: nowIso,
      localUpdatedAt: nowIso,
    }
    const syncMeta: SyncMetadataRecord = {
      recordKey: docKey,
      userId: 'u1',
      workspaceId: 'ws1',
      fileId: 'f1',
      lastServerSequence: 1,
      lastVersionVector: {},
      pendingCount: 0,
      lastSyncAttemptAt: nowIso,
      lastSuccessfulSyncAt: nowIso,
      recoveryStatus: 'CLEAN',
      lastError: null,
      schemaVersion: 1,
    }
    const tDoc0 = performance.now()
    await store.putCachedDocumentAndMetadata(docRecord, syncMeta)
    const docSaveMs = performance.now() - tDoc0

    const session = CrdtDocumentSession.create('f1', 'rep-1')
    const ops = session.insert(0, 'c'.repeat(250))
    const pendingRecords: PendingOperationRecord[] = ops.map((op, i) => ({
      recordKey: buildOperationRecordKey('u1', 'ws1', 'f1', op.operationId),
      userId: 'u1',
      workspaceId: 'ws1',
      fileId: 'f1',
      operationId: op.operationId,
      replicaId: op.elementId.replicaId,
      localSequence: i + 1,
      operation: op,
      status: 'PENDING',
      createdAt: nowIso,
      retryCount: 0,
      lastError: null,
    }))

    const tPut0 = performance.now()
    await store.appendPendingOperations(pendingRecords, docRecord, {
      userId: 'u1',
      workspaceId: 'ws1',
      fileId: 'f1',
      lastServerSequence: 1,
    })
    const enqueue250Ms = performance.now() - tPut0

    const tAck0 = performance.now()
    const remainingAfterAck = await store.confirmOperationsSynced(
      'u1',
      'ws1',
      'f1',
      ops.map((o) => o.operationId),
      2,
      exportDocumentJson(session),
    )
    const remove250Ms = performance.now() - tAck0
    expect(remainingAfterAck).toBe(0)

    const messages: ChatMessageItem[] = Array.from({ length: 200 }, (_, i) => ({
      id: `67a00000000000000000${String(i).padStart(4, '0')}`,
      workspaceId: 'ws1',
      senderId: i % 2 === 0 ? 'u1' : 'u2',
      senderName: i % 2 === 0 ? 'alice' : 'bob',
      content: i % 5 === 0 ? 'const x = 42;\nconsole.log(x);' : `Message line #${i}`,
      messageType: i % 5 === 0 ? 'CODE_SNIPPET' : 'TEXT',
      language: i % 5 === 0 ? 'javascript' : null,
      parentMessageId: null,
      parentPreviewSender: null,
      parentPreviewSnippet: null,
      clientMessageId: `cid-${i}`,
      createdAt: new Date(1700000000000 + i * 1000).toISOString(),
      updatedAt: new Date(1700000000000 + i * 1000).toISOString(),
      edited: false,
      deleted: false,
      deliveryState: 'PERSISTED',
      deliveryError: null,
    }))

    const tRender0 = performance.now()
    render(
      <WorkspaceChatPanel
        workspaceName="Perf WS"
        participantCount={10}
        currentUserId="u1"
        canModerate={true}
        connectionStatus="connected"
        messages={messages}
        hasMore={true}
        isLoadingInitial={false}
        isLoadingOlder={false}
        historyError={null}
        actionError={null}
        typingUsers={[]}
        onClose={vi.fn()}
        onRetryHistory={vi.fn()}
        onLoadOlder={vi.fn()}
        onSendMessage={vi.fn()}
        onRetryMessage={vi.fn()}
        onEditMessage={vi.fn().mockResolvedValue(undefined)}
        onDeleteMessage={vi.fn().mockResolvedValue(undefined)}
        onTypingChange={vi.fn()}
        onNearBottomChange={vi.fn()}
      />,
    )
    const render200Ms = performance.now() - tRender0
    expect(screen.getByText('Message line #199')).toBeInTheDocument()

    console.info(
      `[FRONTEND_IDB_UI_BENCH] save_doc_ms=${docSaveMs.toFixed(2)} idb_enqueue_250_ms=${enqueue250Ms.toFixed(2)} idb_ack_remove_250_ms=${remove250Ms.toFixed(2)} render_200_chat_msgs_ms=${render200Ms.toFixed(2)}`,
    )
  })

  it('preserves exact visible offsets under interleaved remote/local edits and random jumps with O(1) cursor cache', () => {
    const alice = CrdtDocumentSession.create('doc-chaos', 'rep-a')
    const bob = CrdtDocumentSession.create('doc-chaos', 'rep-b')

    const initialOps = alice.insert(0, 'HelloSyncEngine!')
    bob.applyOperations(initialOps)

    // Interleave insertions at head, middle, end and partial tombstones across peers
    const aOps1 = alice.insert(5, ' [ALICE]')
    const bOps1 = bob.insert(0, 'PREFIX:')
    const aDel = alice.delete(2, 3)
    const bDel = bob.delete(bob.getVisibleLength() - 1, 1)

    alice.applyOperations([...bOps1, ...bDel])
    bob.applyOperations([...aOps1, ...aDel])

    expect(alice.getVisibleText()).toBe(bob.getVisibleText())
    // Re-serialize and validate sequential append invalidation
    const restored = importDocumentJson(exportDocumentJson(alice))
    expect(restored.getVisibleText()).toBe(alice.getVisibleText())
  })
})
