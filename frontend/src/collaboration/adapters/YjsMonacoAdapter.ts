import type * as monaco from 'monaco-editor'
import { MonacoBinding } from 'y-monaco'
import type * as Y from 'yjs'
import type { MonacoTextModelLike } from '../../crdt'
import { getOffsetAtSafe } from '../cursor/CursorAnchorMapper'

export interface YjsMonacoAdapterOptions {
  ydoc: Y.Doc
  ytext: Y.Text
  model: MonacoTextModelLike
  editor?: monaco.editor.IStandaloneCodeEditor | null
  readOnly?: boolean
  onLocalTextChange?: () => void
  onRemoteTextChange?: () => void
}

type BindableMonacoModel = monaco.editor.ITextModel

function ensureBindableModel(model: MonacoTextModelLike): {
  bindable: BindableMonacoModel
  fireWillDispose: () => void
} {
  const candidate = model as unknown as Partial<BindableMonacoModel> & {
    getValue: () => string
    setValue: (value: string) => void
    getPositionAt: (offset: number) => { lineNumber: number; column: number }
    onDidChangeContent: MonacoTextModelLike['onDidChangeContent']
  }

  if (
    typeof candidate.onWillDispose === 'function' &&
    typeof candidate.getOffsetAt === 'function' &&
    typeof candidate.applyEdits === 'function'
  ) {
    return {
      bindable: candidate as BindableMonacoModel,
      fireWillDispose: () => {},
    }
  }

  // Fallback shim strictly for minimal test doubles missing Monaco ITextModel lifecycle methods
  const disposeListeners = new Set<() => void>()
  const shim = {
    getValue: () => candidate.getValue(),
    setValue: (value: string) => candidate.setValue(value),
    getPositionAt: (offset: number) => candidate.getPositionAt(offset),
    getOffsetAt: (pos: { lineNumber: number; column: number }) =>
      typeof candidate.getOffsetAt === 'function'
        ? candidate.getOffsetAt(pos)
        : getOffsetAtSafe(model, pos),
    applyEdits: (edits: monaco.editor.IIdentifiedSingleEditOperation[]) => {
      if (typeof candidate.applyEdits === 'function') {
        return candidate.applyEdits(edits)
      }
      let value = candidate.getValue()
      const sorted = [...edits].sort((a, b) => {
        const aStart = getOffsetAtSafe(model, {
          lineNumber: a.range.startLineNumber,
          column: a.range.startColumn,
        })
        const bStart = getOffsetAtSafe(model, {
          lineNumber: b.range.startLineNumber,
          column: b.range.startColumn,
        })
        return bStart - aStart
      })
      for (const edit of sorted) {
        const start = getOffsetAtSafe(model, {
          lineNumber: edit.range.startLineNumber,
          column: edit.range.startColumn,
        })
        const end = getOffsetAtSafe(model, {
          lineNumber: edit.range.endLineNumber,
          column: edit.range.endColumn,
        })
        value = value.slice(0, start) + (edit.text ?? '') + value.slice(end)
      }
      candidate.setValue(value)
      return []
    },
    onDidChangeContent: (
      listener: (event: monaco.editor.IModelContentChangedEvent) => void,
    ) =>
      candidate.onDidChangeContent((rawEvent) => {
        listener(rawEvent as unknown as monaco.editor.IModelContentChangedEvent)
      }),
    onWillDispose: (listener: () => void) => {
      disposeListeners.add(listener)
      return {
        dispose: () => {
          disposeListeners.delete(listener)
        },
      }
    },
  }

  return {
    bindable: shim as unknown as BindableMonacoModel,
    fireWillDispose: () => {
      for (const listener of Array.from(disposeListeners)) {
        listener()
      }
      disposeListeners.clear()
    },
  }
}

/**
 * Production Yjs <-> Monaco binding wrapping `y-monaco`'s {@link MonacoBinding},
 * handling safe read-only seeding, cursor reconciliation hooks, and deterministic disposal.
 */
export class YjsMonacoAdapter {
  private readonly ydoc: Y.Doc
  private readonly ytext: Y.Text
  private readonly binding: MonacoBinding
  private readonly fireWillDispose: () => void
  private readonly onLocalTextChange?: () => void
  private readonly onRemoteTextChange?: () => void
  private disposed = false

  private readonly handleYTextAfterTransaction = (
    _event: Y.YTextEvent,
    transaction: Y.Transaction,
  ) => {
    if (this.disposed) return
    if (
      transaction.origin === 'remote' ||
      transaction.origin === 'sync' ||
      transaction.origin === 'restore' ||
      transaction.origin === 'seed'
    ) {
      this.onRemoteTextChange?.()
    } else {
      this.onLocalTextChange?.()
    }
  }

  constructor(options: YjsMonacoAdapterOptions) {
    this.ydoc = options.ydoc
    this.ytext = options.ytext
    this.onLocalTextChange = options.onLocalTextChange
    this.onRemoteTextChange = options.onRemoteTextChange

    const { bindable, fireWillDispose } = ensureBindableModel(options.model)
    this.fireWillDispose = fireWillDispose

    const editors = new Set<monaco.editor.IStandaloneCodeEditor>()
    if (
      options.editor &&
      typeof options.editor.getSelection === 'function' &&
      typeof options.editor.getModel === 'function' &&
      typeof options.editor.setSelection === 'function'
    ) {
      editors.add(options.editor)
    }

    // MonacoBinding automatically reconciles initial model value with ytext.toString() without emitting a local edit
    this.binding = new MonacoBinding(this.ytext, bindable, editors)
    this.ytext.observe(this.handleYTextAfterTransaction)
  }

  public getDoc(): Y.Doc {
    return this.ydoc
  }

  public getYText(): Y.Text {
    return this.ytext
  }

  public dispose(): void {
    if (this.disposed) {
      return
    }
    this.disposed = true
    this.ytext.unobserve(this.handleYTextAfterTransaction)
    try {
      this.binding.destroy()
    } catch {
      // Ignore if Monaco already disposed model before adapter teardown
    }
    this.fireWillDispose()
  }
}
