import { describe, expect, it, vi } from 'vitest'
import {
  CrdtDocumentSession,
  MonacoCrdtAdapter,
  type CrdtOperation,
  type MonacoContentChangedEventLike,
  type MonacoPositionLike,
  type MonacoRangeLike,
  type MonacoTextModelLike,
} from '../index'

class MockMonacoTextModel implements MonacoTextModelLike {
  private value: string
  private listeners: Array<(event: MonacoContentChangedEventLike) => void> = []
  public applyEditsCallCount = 0

  constructor(initialValue = '') {
    this.value = initialValue
  }

  public getValue(): string {
    return this.value
  }

  public setValue(newValue: string): void {
    const oldLength = this.value.length
    this.value = newValue
    this.emit([{ rangeOffset: 0, rangeLength: oldLength, text: newValue }])
  }

  public getPositionAt(offset: number): MonacoPositionLike {
    const clamped = Math.max(0, Math.min(offset, this.value.length))
    const slice = this.value.slice(0, clamped)
    const lines = slice.split('\n')
    return {
      lineNumber: lines.length,
      column: lines[lines.length - 1].length + 1,
    }
  }

  public getOffsetAt(position: MonacoPositionLike): number {
    const lines = this.value.split('\n')
    let offset = 0
    for (let i = 0; i < position.lineNumber - 1 && i < lines.length; i += 1) {
      offset += lines[i].length + 1
    }
    return offset + (position.column - 1)
  }

  public applyEdits(edits: Array<{ range: MonacoRangeLike; text: string }>): void {
    this.applyEditsCallCount += 1
    const changes = edits.map((edit) => {
      const startOffset = this.getOffsetAt({
        lineNumber: edit.range.startLineNumber,
        column: edit.range.startColumn,
      })
      const endOffset = this.getOffsetAt({
        lineNumber: edit.range.endLineNumber,
        column: edit.range.endColumn,
      })
      const rangeLength = endOffset - startOffset
      this.value =
        this.value.slice(0, startOffset) + edit.text + this.value.slice(endOffset)
      return {
        rangeOffset: startOffset,
        rangeLength,
        text: edit.text,
      }
    })
    this.emit(changes)
  }

  public simulateUserEdit(rangeOffset: number, rangeLength: number, text: string): void {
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

describe('MonacoCrdtAdapter', () => {
  it('translates local Monaco edits into RGA ops and applies remote ops incrementally without echo loops', () => {
    const sessionA = CrdtDocumentSession.create('doc-monaco', 'peer-A')
    const sessionB = CrdtDocumentSession.create('doc-monaco', 'peer-B')

    const modelA = new MockMonacoTextModel('')
    const modelB = new MockMonacoTextModel('')

    const outboundA: CrdtOperation[] = []
    const outboundB: CrdtOperation[] = []
    const onLocalA = vi.fn((ops: CrdtOperation[]) => {
      outboundA.push(...ops)
    })
    const onLocalB = vi.fn((ops: CrdtOperation[]) => {
      outboundB.push(...ops)
    })

    const adapterA = new MonacoCrdtAdapter(sessionA, modelA, { onLocalOperations: onLocalA })
    const adapterB = new MonacoCrdtAdapter(sessionB, modelB, { onLocalOperations: onLocalB })

    // Local typing in Monaco model A
    modelA.simulateUserEdit(0, 0, 'const val = 1;')
    expect(sessionA.getVisibleText()).toBe('const val = 1;')
    expect(outboundA).toHaveLength(14)

    // Deliver A's operations to B -> B's onLocalOperations must NOT fire (echo suppressed!)
    adapterB.applyRemoteOperations(outboundA)
    expect(modelB.getValue()).toBe('const val = 1;')
    expect(sessionB.getVisibleText()).toBe('const val = 1;')
    expect(onLocalB).not.toHaveBeenCalled()
    expect(modelB.applyEditsCallCount).toBe(14) // incremental applyEdits, never setValue

    // Concurrent local edits: A inserts '// A\n' at 0, B replaces '1' with '42' at offset 12
    const opsFromAStart = outboundA.length
    modelA.simulateUserEdit(0, 0, '// A\n')
    modelB.simulateUserEdit(12, 1, '42')

    const newOpsA = outboundA.slice(opsFromAStart)
    const newOpsB = [...outboundB]

    const countBeforeRemoteA = onLocalA.mock.calls.length
    const countBeforeRemoteB = onLocalB.mock.calls.length

    adapterA.applyRemoteOperations(newOpsB)
    adapterB.applyRemoteOperations(newOpsA)

    expect(onLocalA).toHaveBeenCalledTimes(countBeforeRemoteA)
    expect(onLocalB).toHaveBeenCalledTimes(countBeforeRemoteB)
    expect(modelA.getValue()).toBe('// A\nconst val = 42;')
    expect(modelB.getValue()).toBe('// A\nconst val = 42;')
    expect(sessionA.getVisibleText()).toBe(modelA.getValue())
    expect(sessionB.getVisibleText()).toBe(modelB.getValue())

    adapterA.dispose()
    adapterB.dispose()
  })

  it('syncs model from pre-populated session cleanly without emitting synthetic ops', () => {
    const session = CrdtDocumentSession.create('doc-init', 'peer-init')
    session.insert(0, 'line1\nline2')

    const model = new MockMonacoTextModel('')
    const onLocal = vi.fn()
    const adapter = new MonacoCrdtAdapter(session, model, { onLocalOperations: onLocal })

    adapter.syncModelFromDocument()
    expect(model.getValue()).toBe('line1\nline2')
    expect(onLocal).not.toHaveBeenCalled()

    adapter.dispose()
  })
})
