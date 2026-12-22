import { describe, expect, it } from 'vitest'
import {
  CrdtDocumentSession,
  CrdtEngineService,
  type CrdtOperation,
} from '../index'

function createSeededRng(seed: number): () => number {
  let state = seed >>> 0
  return () => {
    state = (1664525 * state + 1013904223) >>> 0
    return state / 0x100000000
  }
}

describe('Custom RGA CRDT Engine (TypeScript)', () => {
  it('supports single-replica inserts, deletes, Unicode, newlines, and tombstones', () => {
    const doc = CrdtDocumentSession.create('doc-1', 'replica-ts-a')

    doc.insert(0, 'world')
    doc.insert(0, 'Hello, ')
    doc.insert(doc.getVisibleLength(), '!\nLine2\t😀')
    expect(doc.getVisibleText()).toBe('Hello, world!\nLine2\t😀')

    doc.delete(7, 5)
    expect(doc.getVisibleText()).toBe('Hello, !\nLine2\t😀')

    doc.insert(7, 'RGA')
    expect(doc.getVisibleText()).toBe('Hello, RGA!\nLine2\t😀')

    expect(doc.getTotalElementCount()).toBe(doc.getVisibleLength() + 5)
  })

  it('converges deterministically across concurrent two- and three-replica edits', () => {
    const rA = CrdtDocumentSession.create('doc-multi', 'replica-a')
    const rB = CrdtDocumentSession.create('doc-multi', 'replica-b')
    const rC = CrdtDocumentSession.create('doc-multi', 'replica-c')

    const baseOps = rA.insert(0, 'function sum(a, b) { return a + b; }')
    rB.applyOperations(baseOps)
    rC.applyOperations(baseOps)

    const opsA = [
      ...rA.insert(0, '// A\n'),
      ...rA.insert(rA.getVisibleLength(), '\n// end'),
    ]
    const opsB = [
      ...rB.insert(13, 'c, '),
      ...rB.delete(0, 8), // remove 'function'
    ]
    const opsC = [
      ...rC.insert(0, '// C\n'),
      ...rC.insert(13, 'z, '),
    ]

    rA.applyOperations([...opsB, ...opsC])
    rB.applyOperations([...opsC, ...opsA])
    rC.applyOperations([...opsA, ...opsB])

    expect(rA.getVisibleText()).toBe(rB.getVisibleText())
    expect(rB.getVisibleText()).toBe(rC.getVisibleText())
    expect(rA.getDocumentState()).toEqual(rB.getDocumentState())
    expect(rB.getDocumentState()).toEqual(rC.getDocumentState())
  })

  it('handles duplicate operations idempotently and buffers out-of-order dependencies', () => {
    const rA = CrdtDocumentSession.create('doc-ooo', 'A')
    const rB = CrdtDocumentSession.create('doc-ooo', 'B')

    const inserts = rA.insert(0, 'abc')
    const deletes = rA.delete(1, 1) // 'ac'

    // Deliver reversed: delete('b'), insert('c'), insert('b') before root insert('a')
    expect(rB.applyOperation(deletes[0]).status).toBe('PENDING_DEPENDENCY')
    expect(rB.applyOperation(inserts[2]).status).toBe('PENDING_DEPENDENCY')
    expect(rB.applyOperation(inserts[1]).status).toBe('PENDING_DEPENDENCY')
    expect(rB.getPendingOperations()).toHaveLength(3)

    const rootResult = rB.applyOperation(inserts[0])
    expect(rootResult.status).toBe('APPLIED')
    expect(rootResult.cascadedPendingApplied).toBe(3)
    expect(rB.getPendingOperations()).toHaveLength(0)
    expect(rB.getVisibleText()).toBe('ac')

    // Replaying duplicate operations must be ignored cleanly
    const replay = rB.applyOperations([...inserts, ...deletes])
    expect(replay.every((r) => r.status === 'DUPLICATE_IGNORED')).toBe(true)
    expect(rB.getVisibleText()).toBe('ac')
  })

  it('exports and imports JSON state with tombstones and supports continued editing', () => {
    const service = new CrdtEngineService()
    service.createDocument('doc-ser', 'replica-1')
    service.insert('doc-ser', 0, 'hello crdt')
    service.delete('doc-ser', 5, 1) // 'hellocrdt'

    const exported = service.exportDocument('doc-ser')

    const restoredService = new CrdtEngineService()
    const restoredSession = restoredService.importDocument(exported)
    const mirrorSession = restoredService.importDocument(exported)
    // Make mirror a separate service check via CrdtEngineService isolated import
    expect(restoredSession.getVisibleText()).toBe('hellocrdt')
    expect(restoredSession.getTotalElementCount()).toBe(10)

    const followUp = restoredService.insert('doc-ser', 5, ' custom ')
    expect(restoredService.getVisibleText('doc-ser')).toBe('hello custom crdt')

    // Ensure deserialized mirror applies followUp cleanly too
    mirrorSession.applyOperations(followUp)
    expect(mirrorSession.getVisibleText()).toBe('hello custom crdt')
  })

  it('converges across seeded randomized multi-replica waves with reordering and duplicates', () => {
    const alphabet = 'abcXYZ012\n '
    for (let seed = 1; seed <= 10; seed += 1) {
      const rng = createSeededRng(seed * 9173)
      const replicas = [
        CrdtDocumentSession.create(`doc-rand-${seed}`, 'r1'),
        CrdtDocumentSession.create(`doc-rand-${seed}`, 'r2'),
        CrdtDocumentSession.create(`doc-rand-${seed}`, 'r3'),
      ]
      const allOps: CrdtOperation[] = []

      for (let wave = 0; wave < 3; wave += 1) {
        const waveOps: CrdtOperation[] = []
        for (const replica of replicas) {
          for (let step = 0; step < 10; step += 1) {
            const len = replica.getVisibleLength()
            if (len > 0 && rng() < 0.25) {
              const delStart = Math.floor(rng() * len)
              const delLen = 1 + Math.floor(rng() * Math.min(3, len - delStart))
              waveOps.push(...replica.delete(delStart, delLen))
            } else {
              const insPos = len === 0 ? 0 : Math.floor(rng() * (len + 1))
              const snipLen = 1 + Math.floor(rng() * 3)
              let snippet = ''
              for (let c = 0; c < snipLen; c += 1) {
                snippet += alphabet.charAt(Math.floor(rng() * alphabet.length))
              }
              waveOps.push(...replica.insert(insPos, snippet))
            }
          }
        }
        allOps.push(...waveOps)

        for (const replica of replicas) {
          const delivered = [...waveOps, ...waveOps.slice(0, Math.max(1, Math.floor(waveOps.length / 4)))]
          for (let i = delivered.length - 1; i > 0; i -= 1) {
            const j = Math.floor(rng() * (i + 1))
            const tmp = delivered[i]
            delivered[i] = delivered[j]
            delivered[j] = tmp
          }
          replica.applyOperations(delivered)
        }
      }

      const expected = replicas[0].getVisibleText()
      for (let i = 1; i < replicas.length; i += 1) {
        expect(replicas[i].getVisibleText()).toBe(expected)
        expect(replicas[i].getDocumentState()).toEqual(replicas[0].getDocumentState())
        expect(replicas[i].getPendingOperations()).toEqual([])
      }

      const lateObserver = CrdtDocumentSession.create(`doc-rand-${seed}`, 'late-observer')
      lateObserver.applyOperations([...allOps].reverse())
      expect(lateObserver.getPendingOperations()).toEqual([])
      expect(lateObserver.getVisibleText()).toBe(expected)
    }
  })
})
