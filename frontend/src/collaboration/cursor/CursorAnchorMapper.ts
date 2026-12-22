import * as Y from 'yjs'
import type {
  CrdtAnchor,
  MonacoPositionLike,
  MonacoRangeLike,
  MonacoTextModelLike,
  RgaDocument,
} from '../../crdt'
import { base64ToUint8Array, uint8ArrayToBase64 } from '../../utils/base64'

const YJS_REL_PREFIX = 'yrel:'

export interface YjsAnchorSource {
  ydoc: Y.Doc
  ytext: Y.Text
}

export type AnchorDocumentSource = RgaDocument | YjsAnchorSource

function isYjsAnchorSource(doc: AnchorDocumentSource): doc is YjsAnchorSource {
  return (
    typeof (doc as YjsAnchorSource).ydoc === 'object' &&
    typeof (doc as YjsAnchorSource).ytext === 'object'
  )
}

function createYjsAnchorAtOffset(
  source: YjsAnchorSource,
  offset: number,
  bias: 'AFTER_LEFT' | 'BEFORE_RIGHT',
): CrdtAnchor {
  const clamped = Math.max(0, Math.min(offset, source.ytext.length))
  const assoc = bias === 'AFTER_LEFT' ? -1 : 0
  const relPos = Y.createRelativePositionFromTypeIndex(source.ytext, clamped, assoc)
  const encoded = uint8ArrayToBase64(Y.encodeRelativePosition(relPos))
  const marker = {
    counter: Math.max(1, clamped + 1),
    replicaId: `${YJS_REL_PREFIX}${encoded}`,
  }
  return bias === 'AFTER_LEFT'
    ? { leftElementId: marker, rightElementId: null, bias }
    : { leftElementId: null, rightElementId: marker, bias }
}

function resolveYjsAnchorToOffset(
  source: YjsAnchorSource,
  anchor: CrdtAnchor,
): { status: 'RESOLVED' | 'PENDING_ELEMENT'; offset: number } {
  const marker = anchor.leftElementId ?? anchor.rightElementId
  if (!marker) {
    return { status: 'RESOLVED', offset: 0 }
  }
  if (!marker.replicaId.startsWith(YJS_REL_PREFIX)) {
    return { status: 'PENDING_ELEMENT', offset: 0 }
  }
  try {
    const bytes = base64ToUint8Array(marker.replicaId.slice(YJS_REL_PREFIX.length))
    const relPos = Y.decodeRelativePosition(bytes)
    const absPos = Y.createAbsolutePositionFromRelativePosition(relPos, source.ydoc)
    if (!absPos || absPos.type !== source.ytext) {
      return { status: 'PENDING_ELEMENT', offset: 0 }
    }
    return {
      status: 'RESOLVED',
      offset: Math.max(0, Math.min(absPos.index, source.ytext.length)),
    }
  } catch {
    return { status: 'PENDING_ELEMENT', offset: 0 }
  }
}

export interface ModelPositionCapable extends MonacoTextModelLike {
  getOffsetAt?(position: MonacoPositionLike): number
}

export interface MonacoSelectionLike {
  selectionStartLineNumber: number
  selectionStartColumn: number
  positionLineNumber: number
  positionColumn: number
}

export interface AnchorResolveOutcome {
  status: 'RESOLVED' | 'PENDING_ELEMENT'
  position: MonacoPositionLike
  offset: number
}

export interface SelectionResolveOutcome {
  status: 'RESOLVED' | 'PENDING_ELEMENT'
  range: MonacoRangeLike
  empty: boolean
  isBackward: boolean
}

export function getOffsetAtSafe(
  model: ModelPositionCapable,
  position: MonacoPositionLike,
): number {
  if (typeof model.getOffsetAt === 'function') {
    return model.getOffsetAt(position)
  }
  const lines = model.getValue().split('\n')
  let offset = 0
  for (let i = 0; i < position.lineNumber - 1 && i < lines.length; i += 1) {
    offset += lines[i].length + 1
  }
  return Math.max(0, offset + Math.max(0, position.column - 1))
}

export function createCursorAnchor(
  document: AnchorDocumentSource,
  model: ModelPositionCapable,
  position: MonacoPositionLike,
): CrdtAnchor {
  const offset = getOffsetAtSafe(model, position)
  if (isYjsAnchorSource(document)) {
    return createYjsAnchorAtOffset(document, offset, 'AFTER_LEFT')
  }
  return document.createAnchorAtOffset(offset, 'AFTER_LEFT')
}

export function resolveCursorAnchor(
  document: AnchorDocumentSource,
  model: ModelPositionCapable,
  anchor: CrdtAnchor,
): AnchorResolveOutcome {
  const res = isYjsAnchorSource(document)
    ? resolveYjsAnchorToOffset(document, anchor)
    : document.resolveAnchorToOffset(anchor)
  const position = model.getPositionAt(res.offset)
  return {
    status: res.status,
    position,
    offset: res.offset,
  }
}

export function createSelectionAnchors(
  document: AnchorDocumentSource,
  model: ModelPositionCapable,
  selection: MonacoSelectionLike,
): { anchor: CrdtAnchor; head: CrdtAnchor; empty: boolean } {
  const startOffset = getOffsetAtSafe(model, {
    lineNumber: selection.selectionStartLineNumber,
    column: selection.selectionStartColumn,
  })
  const headOffset = getOffsetAtSafe(model, {
    lineNumber: selection.positionLineNumber,
    column: selection.positionColumn,
  })

  if (startOffset === headOffset) {
    const sameAnchor = isYjsAnchorSource(document)
      ? createYjsAnchorAtOffset(document, startOffset, 'AFTER_LEFT')
      : document.createAnchorAtOffset(startOffset, 'AFTER_LEFT')
    return { anchor: sameAnchor, head: sameAnchor, empty: true }
  }

  const isBackward = headOffset < startOffset
  return {
    anchor: isYjsAnchorSource(document)
      ? createYjsAnchorAtOffset(document, startOffset, isBackward ? 'AFTER_LEFT' : 'BEFORE_RIGHT')
      : document.createAnchorAtOffset(startOffset, isBackward ? 'AFTER_LEFT' : 'BEFORE_RIGHT'),
    head: isYjsAnchorSource(document)
      ? createYjsAnchorAtOffset(document, headOffset, isBackward ? 'BEFORE_RIGHT' : 'AFTER_LEFT')
      : document.createAnchorAtOffset(headOffset, isBackward ? 'BEFORE_RIGHT' : 'AFTER_LEFT'),
    empty: false,
  }
}

export function resolveSelectionAnchors(
  document: AnchorDocumentSource,
  model: ModelPositionCapable,
  anchor: CrdtAnchor,
  head: CrdtAnchor,
): SelectionResolveOutcome {
  const aRes = isYjsAnchorSource(document)
    ? resolveYjsAnchorToOffset(document, anchor)
    : document.resolveAnchorToOffset(anchor)
  const hRes = isYjsAnchorSource(document)
    ? resolveYjsAnchorToOffset(document, head)
    : document.resolveAnchorToOffset(head)
  const status =
    aRes.status === 'PENDING_ELEMENT' || hRes.status === 'PENDING_ELEMENT'
      ? 'PENDING_ELEMENT'
      : 'RESOLVED'

  const startOffset = Math.min(aRes.offset, hRes.offset)
  const endOffset = Math.max(aRes.offset, hRes.offset)
  const startPos = model.getPositionAt(startOffset)
  const endPos = model.getPositionAt(endOffset)

  return {
    status,
    empty: startOffset === endOffset,
    isBackward: hRes.offset < aRes.offset,
    range: {
      startLineNumber: startPos.lineNumber,
      startColumn: startPos.column,
      endLineNumber: endPos.lineNumber,
      endColumn: endPos.column,
    },
  }
}

export function anchorsEqual(a: CrdtAnchor | null, b: CrdtAnchor | null): boolean {
  if (a === b) return true
  if (!a || !b) return false
  return (
    a.bias === b.bias &&
    a.leftElementId?.counter === b.leftElementId?.counter &&
    a.leftElementId?.replicaId === b.leftElementId?.replicaId &&
    a.rightElementId?.counter === b.rightElementId?.counter &&
    a.rightElementId?.replicaId === b.rightElementId?.replicaId
  )
}
