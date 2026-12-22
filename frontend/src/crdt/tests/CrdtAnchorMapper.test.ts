import { describe, expect, it } from 'vitest'
import { CrdtDocumentSession } from '../index'

describe('Phase 11 CRDT Cursor & Selection Anchor Transformations', () => {
  it('keeps cursor anchor accurate across insertions before/after and deletions before', () => {
    const docA = CrdtDocumentSession.create('doc-anchor', 'peer-A')
    const docB = CrdtDocumentSession.create('doc-anchor', 'peer-B')

    const initOps = docA.insert(0, 'Hello World')
    docB.applyOperations(initOps)

    // Place User A cursor right after "Hello" (offset 5)
    const cursorAfterHello = docA.document.createAnchorAtOffset(5, 'AFTER_LEFT')

    // User B inserts "Hey " before "Hello" -> cursor must shift right to index 9 (right after "Hello")
    const prefixOps = docB.insert(0, 'Hey ')
    docA.applyOperations(prefixOps)

    const resolvedAfterPrefixInsert = docA.document.resolveAnchorToOffset(cursorAfterHello)
    expect(resolvedAfterPrefixInsert.status).toBe('RESOLVED')
    expect(resolvedAfterPrefixInsert.offset).toBe(9)
    expect(docA.getVisibleText().slice(0, resolvedAfterPrefixInsert.offset)).toBe('Hey Hello')

    // User B inserts "!!!" after "World" -> cursor after "Hello" remains at 9
    const suffixOps = docB.insert(docB.getVisibleLength(), '!!!')
    docA.applyOperations(suffixOps)
    expect(docA.document.resolveAnchorToOffset(cursorAfterHello).offset).toBe(9)

    // User B deletes "Hey " (indices 0..4) before cursor -> cursor shifts cleanly back to 5
    const delPrefixOps = docB.delete(0, 4)
    docA.applyOperations(delPrefixOps)
    expect(docA.document.resolveAnchorToOffset(cursorAfterHello).offset).toBe(5)
    expect(docA.getVisibleText()).toBe('Hello World!!!')
  })

  it('resolves deterministically even when the anchored left element is tombstoned or messages arrive delayed', () => {
    const docA = CrdtDocumentSession.create('doc-tomb', 'peer-A')
    const docB = CrdtDocumentSession.create('doc-tomb', 'peer-B')

    docB.applyOperations(docA.insert(0, 'abcde'))

    // Anchor right after 'c' (offset 3)
    const anchor = docA.document.createAnchorAtOffset(3, 'AFTER_LEFT')

    // User B deletes 'c' (index 2) AND inserts 'X' before 'a' concurrently
    const delC = docB.delete(2, 1)
    const insPrefix = docB.insert(0, 'X')
    docA.applyOperations([...delC, ...insPrefix])

    // Text is now "Xabde"; 'c' is tombstoned between 'b' and 'd' -> anchor resolves to index 3 (between 'b' and 'd')!
    expect(docA.getVisibleText()).toBe('Xabde')
    const resolved = docA.document.resolveAnchorToOffset(anchor)
    expect(resolved.status).toBe('RESOLVED')
    expect(resolved.offset).toBe(3)
    expect(docA.getVisibleText().slice(0, resolved.offset)).toBe('Xab')

    // Delayed cursor message referencing a not-yet-arrived element returns PENDING_ELEMENT, then resolves once op arrives
    const futureOps = docB.insert(docB.getVisibleLength(), 'YZ')
    const futureAnchor = docB.document.createAnchorAtOffset(docB.getVisibleLength(), 'AFTER_LEFT')

    const pendingResult = docA.document.resolveAnchorToOffset(futureAnchor)
    expect(pendingResult.status).toBe('PENDING_ELEMENT')

    docA.applyOperations(futureOps)
    const resolvedAfterArrival = docA.document.resolveAnchorToOffset(futureAnchor)
    expect(resolvedAfterArrival.status).toBe('RESOLVED')
    expect(resolvedAfterArrival.offset).toBe(docA.getVisibleLength())
  })

  it('transforms forward, backward, and multi-line selections cleanly under concurrent inserts and partial deletes', () => {
    const docA = CrdtDocumentSession.create('doc-sel', 'peer-A')
    const docB = CrdtDocumentSession.create('doc-sel', 'peer-B')

    docB.applyOperations(docA.insert(0, 'line1\nselected\nline3'))

    // Select "selected" ([6..14))
    const selStart = docA.document.createAnchorAtOffset(6, 'BEFORE_RIGHT')
    const selEnd = docA.document.createAnchorAtOffset(14, 'AFTER_LEFT')

    // Peer B inserts "XX" inside "selected" after "sel" (offset 9 -> "selXXected")
    docA.applyOperations(docB.insert(9, 'XX'))

    const s1 = docA.document.resolveAnchorToOffset(selStart).offset
    const e1 = docA.document.resolveAnchorToOffset(selEnd).offset
    expect(docA.getVisibleText().slice(s1, e1)).toBe('selXXected')

    // Peer B deletes "XXec" from inside the selection (offsets 9..13) -> remaining selection is "selted"
    docA.applyOperations(docB.delete(9, 4))
    const s2 = docA.document.resolveAnchorToOffset(selStart).offset
    const e2 = docA.document.resolveAnchorToOffset(selEnd).offset
    expect(docA.getVisibleText().slice(s2, e2)).toBe('selted')
  })
})
