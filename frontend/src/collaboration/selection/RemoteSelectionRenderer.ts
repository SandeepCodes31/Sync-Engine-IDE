import type { MonacoRangeLike } from '../../crdt'
import type {
  MonacoDecorationCapableEditor,
  MonacoDecorationsCollectionLike,
  MonacoDecorationSpec,
} from '../cursor/RemoteCursorRenderer'

export interface RenderedRemoteSelection {
  connectionId: string
  userId: string
  displayName: string
  cursorColor: string
  range: MonacoRangeLike
}

const SELECTION_STYLE_ELEMENT_ID = 'sync-engine-remote-selection-styles'
const HEX_COLOR_RE = /^#[0-9a-fA-F]{6}$/

function sanitizeClassToken(raw: string): string {
  return raw.replace(/[^a-zA-Z0-9_-]/g, '_')
}

function hexToRgba(raw: string, alpha: number): string {
  if (!HEX_COLOR_RE.test(raw)) {
    return `rgba(56, 189, 248, ${alpha})`
  }
  const r = Number.parseInt(raw.slice(1, 3), 16)
  const g = Number.parseInt(raw.slice(3, 5), 16)
  const b = Number.parseInt(raw.slice(5, 7), 16)
  return `rgba(${r}, ${g}, ${b}, ${alpha})`
}

/**
 * Renders collaborator-colored text selection highlights inside Monaco without
 * interfering with local editing or cursor interactions.
 */
export class RemoteSelectionRenderer {
  private readonly editor: MonacoDecorationCapableEditor
  private collection: MonacoDecorationsCollectionLike | null = null
  private legacyDecorationIds: string[] = []
  private readonly colorByToken = new Map<string, string>()

  constructor(editor: MonacoDecorationCapableEditor) {
    this.editor = editor
    if (typeof editor.createDecorationsCollection === 'function') {
      this.collection = editor.createDecorationsCollection([])
    }
  }

  public render(selections: readonly RenderedRemoteSelection[]): void {
    const activeTokens = new Set<string>()
    let stylesDirty = false
    const decorations: MonacoDecorationSpec[] = selections.map((sel) => {
      const token = sanitizeClassToken(sel.userId)
      activeTokens.add(token)
      const selClass = `se-remote-sel-${token}`
      const rgba = hexToRgba(sel.cursorColor, 0.22)
      if (this.colorByToken.get(token) !== rgba) {
        this.colorByToken.set(token, rgba)
        stylesDirty = true
      }

      return {
        range: sel.range,
        options: {
          className: selClass,
          hoverMessage: { value: `Selection by **${sel.displayName}**` },
          stickiness: 1,
        },
      }
    })

    for (const existingToken of Array.from(this.colorByToken.keys())) {
      if (!activeTokens.has(existingToken)) {
        this.colorByToken.delete(existingToken)
        stylesDirty = true
      }
    }
    if (stylesDirty) {
      this.flushStyleSheet()
    }

    if (this.collection) {
      this.collection.set(decorations)
    } else if (typeof this.editor.deltaDecorations === 'function') {
      this.legacyDecorationIds = this.editor.deltaDecorations(
        this.legacyDecorationIds,
        decorations,
      )
    }
  }

  public clear(): void {
    if (this.collection) {
      this.collection.clear()
    } else if (typeof this.editor.deltaDecorations === 'function') {
      this.legacyDecorationIds = this.editor.deltaDecorations(this.legacyDecorationIds, [])
    }
    if (this.colorByToken.size > 0) {
      this.colorByToken.clear()
      this.flushStyleSheet()
    } else if (typeof document !== 'undefined') {
      document.getElementById(SELECTION_STYLE_ELEMENT_ID)?.remove()
    }
  }

  private flushStyleSheet(): void {
    if (typeof document === 'undefined') {
      return
    }
    let styleEl = document.getElementById(SELECTION_STYLE_ELEMENT_ID) as HTMLStyleElement | null
    if (this.colorByToken.size === 0) {
      styleEl?.remove()
      return
    }
    if (!styleEl) {
      styleEl = document.createElement('style')
      styleEl.id = SELECTION_STYLE_ELEMENT_ID
      document.head.appendChild(styleEl)
    }
    const rules: string[] = []
    for (const [key, fill] of this.colorByToken.entries()) {
      rules.push(`.se-remote-sel-${key} { background-color: ${fill}; border-radius: 2px; }`)
    }
    styleEl.textContent = rules.join('\n')
  }
}
