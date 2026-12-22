import { describe, expect, it, vi } from 'vitest'
import * as Y from 'yjs'
import { YjsDocumentManager } from '../services/yjsDocumentManager'
import { base64ToUint8Array, uint8ArrayToBase64 } from '../utils/base64'

const WS_ID = '675000000000000000000010'
const FILE_ID = '675000000000000000000020'

describe('Phase 7 Yjs CRDT Convergence & DocumentManager', () => {
  it('converges concurrent insertions at different locations and at the exact same position', () => {
    const docA = new Y.Doc()
    const docB = new Y.Doc()
    const textA = docA.getText('content')
    const textB = docB.getText('content')

    // Shared initial state
    textA.insert(0, 'hello world')
    Y.applyUpdate(docB, Y.encodeStateAsUpdate(docA))
    expect(textB.toString()).toBe('hello world')

    // Concurrent insertions at different offsets + same offset (index 0)
    const updatesA: Uint8Array[] = []
    const updatesB: Uint8Array[] = []
    docA.on('update', (u: Uint8Array) => updatesA.push(u))
    docB.on('update', (u: Uint8Array) => updatesB.push(u))

    docA.transact(() => {
      textA.insert(0, '[A]')
      textA.insert(textA.length, '!')
    })
    docB.transact(() => {
      textB.insert(0, '[B]')
      textB.delete(textB.toString().indexOf('world'), 5)
      textB.insert(textB.toString().length, 'yjs')
    })

    for (const u of updatesA) Y.applyUpdate(docB, u)
    for (const u of updatesB) Y.applyUpdate(docA, u)

    expect(textA.toString()).toBe(textB.toString())
    expect(textA.toString()).toContain('[A]')
    expect(textA.toString()).toContain('[B]')
    expect(textA.toString()).toContain('yjs')

    docA.destroy()
    docB.destroy()
  })

  it('handles duplicate and out-of-order updates idempotently', () => {
    const docSource = new Y.Doc()
    const sourceText = docSource.getText('content')
    const captured: Uint8Array[] = []
    docSource.on('update', (u: Uint8Array) => captured.push(u))

    sourceText.insert(0, 'line1\n')
    sourceText.insert(sourceText.length, 'line2\n')
    sourceText.insert(sourceText.length, 'line3')

    const docReplica = new Y.Doc()
    // Apply updates out of order (3, 1, 2) and with duplicates
    Y.applyUpdate(docReplica, captured[2])
    Y.applyUpdate(docReplica, captured[0])
    Y.applyUpdate(docReplica, captured[0]) // duplicate
    Y.applyUpdate(docReplica, captured[1])
    Y.applyUpdate(docReplica, captured[2]) // duplicate

    expect(docReplica.getText('content').toString()).toBe('line1\nline2\nline3')

    docSource.destroy()
    docReplica.destroy()
  })

  it('recovers from snapshot + update log and synchronizes disconnected peers via state vectors', () => {
    const docA = new Y.Doc()
    const docB = new Y.Doc()
    docA.getText('content').insert(0, 'const base = 1;\n')
    Y.applyUpdate(docB, Y.encodeStateAsUpdate(docA))

    // Snapshot captured at base + update
    const snapshotB64 = uint8ArrayToBase64(Y.encodeStateAsUpdate(docA))

    // Additional updates occur while Client C is offline
    const trailingUpdates: Array<{
      sequence: number
      updateId: string
      updatePayloadBase64: string
    }> = []
    docA.on('update', (u: Uint8Array) => {
      trailingUpdates.push({
        sequence: trailingUpdates.length + 1,
        updateId: `u-${trailingUpdates.length + 1}`,
        updatePayloadBase64: uint8ArrayToBase64(u),
      })
    })
    docA.getText('content').insert(docA.getText('content').length, 'const a = 2;\n')

    // Late joiner C initializes via YjsDocumentManager recovery (snapshot + trailing log)
    const onBatchedUpdate = vi.fn()
    const onPendingCountChange = vi.fn()
    const managerC = new YjsDocumentManager({
      onBatchedUpdate,
      onPendingCountChange,
    })

    const recovered = managerC.applyRecoverySync({
      messageType: 'DOCUMENT_SYNC_RESPONSE',
      documentId: `${WS_ID}:${FILE_ID}`,
      workspaceId: WS_ID,
      fileId: FILE_ID,
      senderId: null,
      senderUsername: null,
      clientSessionId: null,
      targetClientSessionId: 'sess-c',
      updateId: null,
      sequence: 1,
      updatePayloadBase64: null,
      stateVectorBase64: null,
      snapshotBase64: snapshotB64,
      snapshotVersion: 1,
      snapshotBaseSequence: 0,
      updates: trailingUpdates,
      requiresSeedFromContent: null,
      persisted: true,
      snapshotRecommended: false,
      errorCode: null,
      message: null,
      timestamp: '2026-12-02T04:00:00Z',
    })

    expect(recovered.latestSequence).toBe(1)
    expect(recovered.snapshotVersion).toBe(1)
    expect(managerC.getTextContent(FILE_ID)).toBe('const base = 1;\nconst a = 2;\n')

    // Disconnected Client B also edited locally; state vector exchange converges B and C
    docB.getText('content').insert(docB.getText('content').length, 'const b = 3;\n')
    const stateVectorC = managerC.encodeStateVectorBase64(FILE_ID)
    const diffFromB = Y.encodeStateAsUpdate(docB, base64ToUint8Array(stateVectorC))
    managerC.applyRemoteUpdateBase64(
      WS_ID,
      FILE_ID,
      uint8ArrayToBase64(diffFromB),
      2,
    )

    const diffForB = managerC.encodeDiffForStateVectorBase64(
      FILE_ID,
      uint8ArrayToBase64(Y.encodeStateVector(docB)),
    )
    expect(diffForB).not.toBeNull()
    Y.applyUpdate(docB, base64ToUint8Array(diffForB!))

    expect(managerC.getTextContent(FILE_ID)).toBe(docB.getText('content').toString())
    expect(managerC.getTextContent(FILE_ID)).toContain('const a = 2;')
    expect(managerC.getTextContent(FILE_ID)).toContain('const b = 3;')

    // Recovery seeding must not trigger outbound local update echoes
    expect(onBatchedUpdate).not.toHaveBeenCalled()

    managerC.disposeAll()
    docA.destroy()
    docB.destroy()
  })

  it('batches local edits, retains unacknowledged updates for retry, and clears on ack', async () => {
    vi.useFakeTimers()
    const onBatchedUpdate = vi.fn()
    const onPendingCountChange = vi.fn()
    const manager = new YjsDocumentManager({
      onBatchedUpdate,
      onPendingCountChange,
    })

    const managed = manager.getOrCreateDocument(WS_ID, FILE_ID)
    managed.ytext.insert(0, 'a')
    managed.ytext.insert(1, 'b')

    expect(onBatchedUpdate).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(100)

    expect(onBatchedUpdate).toHaveBeenCalledTimes(1)
    const [calledFileId, updateId] = onBatchedUpdate.mock.calls[0]
    expect(calledFileId).toBe(FILE_ID)
    expect(manager.hasUnacknowledgedUpdates(FILE_ID)).toBe(true)
    expect(manager.getPendingRetries(FILE_ID)).toHaveLength(1)

    // Ack clears retry buffer cleanly
    const remaining = manager.markUpdateAcknowledged(FILE_ID, updateId, 1, 0)
    expect(remaining).toBe(0)
    expect(manager.hasUnacknowledgedUpdates(FILE_ID)).toBe(false)

    manager.disposeAll()
    vi.useRealTimers()
  })
})
