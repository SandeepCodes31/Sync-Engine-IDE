import type { MonacoPositionLike, MonacoRangeLike } from '../../crdt'

export interface MonacoDecorationSpec {
  range: MonacoRangeLike
  options: {
    className?: string
    beforeContentClassName?: string
    afterContentClassName?: string
    hoverMessage?: { value: string }
    stickiness?: number
  }
}

export interface MonacoDecorationsCollectionLike {
  set(newDecorations: MonacoDecorationSpec[]): string[]
  clear(): void
}

export interface MonacoDecorationCapableEditor {
  createDecorationsCollection?(
    decorations?: MonacoDecorationSpec[],
  ): MonacoDecorationsCollectionLike
  deltaDecorations?(
    oldDecorations: string[],
    newDecorations: MonacoDecorationSpec[],
  ): string[]
}

export interface RenderedRemoteCursor {
  connectionId: string
  userId: string
  displayName: string
  cursorColor: string
  position: MonacoPositionLike
}

const STYLE_ELEMENT_ID = 'sync-engine-remote-cursor-styles'
const HEX_COLOR_RE = /^#[0-9a-fA-F]{6}$/

function sanitizeClassToken(raw: string): string {
  return raw.replace(/[^a-zA-Z0-9_-]/g, '_')
}

function sanitizeColor(raw: string): string {
  return HEX_COLOR_RE.test(raw) ? raw : '#38BDF8'
}

function escapeCssContentString(raw: string): string {
  const clean = Array.from(raw.slice(0, 32), (ch) => {
    const code = ch.charCodeAt(0)
    return code < 32 || code === 127 ? ' ' : ch
  }).join('')
  return clean.replace(/\\/g, '\\\\').replace(/"/g, '\\"')
}

/**
 * Renders non-intrusive remote carets and user name tags inside Monaco using official
 * decoration collections without manipulating internal Monaco DOM nodes.
 */
export class RemoteCursorRenderer {
  private readonly editor: MonacoDecorationCapableEditor
  private collection: MonacoDecorationsCollectionLike | null = null
  private legacyDecorationIds: string[] = []
  private readonly registeredStyles = new Map<string, string>()

  constructor(editor: MonacoDecorationCapableEditor) {
    this.editor = editor
    if (typeof editor.createDecorationsCollection === 'function') {
      this.collection = editor.createDecorationsCollection([])
    }
  }

  public render(cursors: readonly RenderedRemoteCursor[]): void {
    const activeTokens = new Set<string>()
    let stylesDirty = false
    const decorations: MonacoDecorationSpec[] = cursors.map((cursor) => {
      const token = sanitizeClassToken(`${cursor.userId}_${cursor.connectionId}`)
      activeTokens.add(token)
      const color = sanitizeColor(cursor.cursorColor)
      const label = escapeCssContentString(cursor.displayName)
      const caretClass = `se-remote-caret-${token}`
      const tagClass = `se-remote-tag-${token}`
      if (this.recordStyleRule(token, color, label)) {
        stylesDirty = true
      }

      return {
        range: {
          startLineNumber: cursor.position.lineNumber,
          startColumn: cursor.position.column,
          endLineNumber: cursor.position.lineNumber,
          endColumn: cursor.position.column,
        },
        options: {
          className: caretClass,
          afterContentClassName: tagClass,
          hoverMessage: { value: `**${cursor.displayName}** (line ${cursor.position.lineNumber}, col ${cursor.position.column})` },
          stickiness: 1,
        },
      }
    })

    for (const existingToken of Array.from(this.registeredStyles.keys())) {
      if (!activeTokens.has(existingToken)) {
        this.registeredStyles.delete(existingToken)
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
    if (this.registeredStyles.size > 0) {
      this.registeredStyles.clear()
      this.flushStyleSheet()
    } else if (typeof document !== 'undefined') {
      document.getElementById(STYLE_ELEMENT_ID)?.remove()
    }
  }

  private recordStyleRule(
    token: string,
    color: string,
    escapedName: string,
  ): boolean {
    const signature = `${color}|${escapedName}`
    if (this.registeredStyles.get(token) === signature) {
      return false
    }
    this.registeredStyles.set(token, signature)
    return true
  }

  private flushStyleSheet(): void {
    if (typeof document === 'undefined') {
      return
    }
    let styleEl = document.getElementById(STYLE_ELEMENT_ID) as HTMLStyleElement | null
    if (this.registeredStyles.size === 0) {
      styleEl?.remove()
      return
    }
    if (!styleEl) {
      styleEl = document.createElement('style')
      styleEl.id = STYLE_ELEMENT_ID
      document.head.appendChild(styleEl)
    }
    const rules: string[] = []
    for (const [token, signature] of this.registeredStyles.entries()) {
      const splitIdx = signature.indexOf('|')
      const color = signature.slice(0, splitIdx)
      const label = signature.slice(splitIdx + 1)
      rules.push(
        `.se-remote-caret-${token} { border-left: 2px solid ${color}; margin-left: -1px; pointer-events: none; }`,
        `.se-remote-tag-${token}::after { content: " ${label} "; background: ${color}; color: #0b0d11; font-size: 10px; font-weight: 600; line-height: 1.2; border-radius: 3px; padding: 0 3px; margin-left: 1px; pointer-events: none; user-select: none; }`,
      )
    }
    styleEl.textContent = rules.join('\n')
  }
}
