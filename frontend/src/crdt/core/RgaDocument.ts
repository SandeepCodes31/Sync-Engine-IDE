import type {
  AnchorBias,
  CrdtAnchor,
  CrdtElement,
  ElementId,
  ResolvedAnchorResult,
} from '../types/crdt'

export const MAX_REPLICA_ID_LENGTH = 128

interface RgaNode {
  id: ElementId
  predecessorId: ElementId | null
  value: string
  deleted: boolean
  prev: RgaNode | null
  next: RgaNode | null
}

export function elementIdKey(id: ElementId): string {
  return `${id.counter}:${id.replicaId}`
}

export function assertValidElementId(id: ElementId): void {
  if (!id || !Number.isInteger(id.counter) || id.counter <= 0) {
    throw new Error(`ElementId counter must be a positive integer, got: ${String(id?.counter)}`)
  }
  if (!id.replicaId || id.replicaId.trim().length === 0) {
    throw new Error('ElementId replicaId must not be blank')
  }
  if (id.replicaId.length > MAX_REPLICA_ID_LENGTH) {
    throw new Error(`ElementId replicaId exceeds max length of ${MAX_REPLICA_ID_LENGTH}`)
  }
}

/**
 * Total ordering on ElementId matching Java ElementId.compareTo bit-for-bit
 * (numeric counter ascending, UTF-16 lexicographic replicaId tie-breaker).
 */
export function compareElementIds(a: ElementId, b: ElementId): number {
  if (a.counter !== b.counter) {
    return a.counter < b.counter ? -1 : 1
  }
  if (a.replicaId === b.replicaId) {
    return 0
  }
  return a.replicaId < b.replicaId ? -1 : 1
}

/**
 * In-memory RGA (Replicated Growable Array) sequence CRDT document.
 * Preserves deleted elements as tombstones for concurrent causal stability.
 */
export class RgaDocument {
  public readonly documentId: string
  private readonly head: RgaNode
  private readonly tail: RgaNode
  private readonly indexById = new Map<string, RgaNode>()
  private visibleLength = 0
  private cachedCursorNode: RgaNode | null = null
  private cachedCursorVisibleOffset = 0

  constructor(documentId: string) {
    if (!documentId || documentId.trim().length === 0) {
      throw new Error('documentId must not be blank')
    }
    this.documentId = documentId

    const sentinelId: ElementId = { counter: 0, replicaId: '__sentinel__' }
    this.head = { id: sentinelId, predecessorId: null, value: '', deleted: false, prev: null, next: null }
    this.tail = { id: sentinelId, predecessorId: null, value: '', deleted: false, prev: null, next: null }
    this.head.next = this.tail
    this.tail.prev = this.head
  }

  public containsElement(id: ElementId | null): boolean {
    if (!id) {
      return false
    }
    return this.indexById.has(elementIdKey(id))
  }

  public getVisibleLength(): number {
    return this.visibleLength
  }

  public getTotalElementCount(): number {
    return this.indexById.size
  }

  public findPredecessorIdAtVisibleIndex(visibleIndex: number): ElementId | null {
    if (visibleIndex < 0 || visibleIndex > this.visibleLength) {
      throw new RangeError(
        `Insert index ${visibleIndex} out of bounds for visible length ${this.visibleLength}`,
      )
    }
    if (visibleIndex === 0) {
      return null
    }
    let seen = 0
    for (let cursor = this.head.next; cursor && cursor !== this.tail; cursor = cursor.next) {
      if (!cursor.deleted) {
        seen += 1
        if (seen === visibleIndex) {
          return { ...cursor.id }
        }
      }
    }
    throw new Error(`Inconsistent visibleLength state for document ${this.documentId}`)
  }

  public findVisibleElementIds(visibleIndex: number, length: number): ElementId[] {
    if (visibleIndex < 0 || length < 0 || visibleIndex + length > this.visibleLength) {
      throw new RangeError(
        `Delete range [${visibleIndex}, ${visibleIndex + length}) out of bounds for visible length ${this.visibleLength}`,
      )
    }
    const targets: ElementId[] = []
    if (length === 0) {
      return targets
    }
    let seen = 0
    for (let cursor = this.head.next; cursor && cursor !== this.tail && targets.length < length; cursor = cursor.next) {
      if (!cursor.deleted) {
        if (seen >= visibleIndex) {
          targets.push({ ...cursor.id })
        }
        seen += 1
      }
    }
    return targets
  }

  /**
   * Inserts an element using RGA placement and returns the resulting visible offset.
   */
  public insertElement(
    elementId: ElementId,
    predecessorId: ElementId | null,
    value: string,
  ): number {
    assertValidElementId(elementId)
    if (value.length !== 1) {
      throw new Error('Element value must be a single UTF-16 code unit')
    }
    const key = elementIdKey(elementId)
    if (this.indexById.has(key)) {
      throw new Error(`Duplicate ElementId: ${key}`)
    }

    const anchor = this.resolveAnchor(predecessorId)
    let scan = anchor.next!
    while (scan !== this.tail && compareElementIds(scan.id, elementId) > 0) {
      scan = scan.next!
    }

    const node: RgaNode = {
      id: { ...elementId },
      predecessorId: predecessorId ? { ...predecessorId } : null,
      value,
      deleted: false,
      prev: null,
      next: null,
    }
    const offset = this.resolveVisibleOffsetBefore(scan)
    this.spliceBefore(node, scan)
    this.indexById.set(key, node)
    this.visibleLength += 1
    this.cachedCursorNode = node
    this.cachedCursorVisibleOffset = offset
    return offset
  }

  /**
   * Tombstones the target element. Returns its previous visible offset if newly deleted,
   * or null if it was already tombstoned.
   */
  public tombstoneElement(targetId: ElementId): number | null {
    const node = this.indexById.get(elementIdKey(targetId))
    if (!node) {
      throw new Error(`Missing target ElementId for tombstone: ${elementIdKey(targetId)}`)
    }
    if (node.deleted) {
      return null
    }
    const visibleOffset = this.resolveVisibleOffsetBefore(node)
    node.deleted = true
    this.visibleLength -= 1
    this.cachedCursorNode = node
    this.cachedCursorVisibleOffset = visibleOffset
    return visibleOffset
  }

  public appendSerializedElement(element: CrdtElement): void {
    assertValidElementId(element.id)
    if (element.value.length !== 1) {
      throw new Error('CrdtElement value must be a single UTF-16 code unit')
    }
    const key = elementIdKey(element.id)
    if (this.indexById.has(key)) {
      throw new Error(`Serialized snapshot contains duplicate element id: ${key}`)
    }
    const node: RgaNode = {
      id: { ...element.id },
      predecessorId: element.predecessorId ? { ...element.predecessorId } : null,
      value: element.value,
      deleted: Boolean(element.deleted),
      prev: null,
      next: null,
    }
    this.spliceBefore(node, this.tail)
    this.indexById.set(key, node)
    if (!node.deleted) {
      this.visibleLength += 1
    }
    this.cachedCursorNode = null
    this.cachedCursorVisibleOffset = 0
  }

  public validateRestoredStructure(): void {
    for (let cursor = this.head.next; cursor && cursor !== this.tail; cursor = cursor.next) {
      if (cursor.predecessorId && !this.containsElement(cursor.predecessorId)) {
        throw new Error(
          `Serialized element ${elementIdKey(cursor.id)} references missing predecessor ${elementIdKey(cursor.predecessorId)}`,
        )
      }
    }
  }

  public getVisibleText(): string {
    const chunks: string[] = []
    for (let cursor = this.head.next; cursor && cursor !== this.tail; cursor = cursor.next) {
      if (!cursor.deleted) {
        chunks.push(cursor.value)
      }
    }
    return chunks.join('')
  }

  public getElementsSnapshot(): CrdtElement[] {
    const result: CrdtElement[] = []
    for (let cursor = this.head.next; cursor && cursor !== this.tail; cursor = cursor.next) {
      result.push({
        id: { ...cursor.id },
        predecessorId: cursor.predecessorId ? { ...cursor.predecessorId } : null,
        value: cursor.value,
        deleted: cursor.deleted,
      })
    }
    return result
  }

  /**
   * Captures a stable CRDT anchor at {@code visibleOffset} (0..visibleLength) bound to
   * immutable neighboring element identifiers rather than fragile character offsets.
   */
  public createAnchorAtOffset(
    visibleOffset: number,
    bias: AnchorBias = 'AFTER_LEFT',
  ): CrdtAnchor {
    const clamped = Math.max(0, Math.min(visibleOffset, this.visibleLength))
    let leftNode: RgaNode | null = null
    let rightNode: RgaNode | null = null
    let seen = 0

    for (let cursor = this.head.next; cursor && cursor !== this.tail; cursor = cursor.next) {
      if (cursor.deleted) {
        continue
      }
      if (seen === clamped - 1 && clamped > 0) {
        leftNode = cursor
      }
      if (seen === clamped) {
        rightNode = cursor
        break
      }
      seen += 1
    }

    return {
      leftElementId: leftNode ? { ...leftNode.id } : null,
      rightElementId: rightNode ? { ...rightNode.id } : null,
      bias,
    }
  }

  /**
   * Resolves a remote or saved {@link CrdtAnchor} back into the current visible offset,
   * accounting deterministically for remote insertions, deletions, and tombstones.
   */
  public resolveAnchorToOffset(anchor: CrdtAnchor): ResolvedAnchorResult {
    const bias = anchor.bias ?? 'AFTER_LEFT'
    const leftId = anchor.leftElementId
    const rightId = anchor.rightElementId

    if (!leftId && !rightId) {
      return { status: 'RESOLVED', offset: 0 }
    }

    if (bias === 'BEFORE_RIGHT' && rightId) {
      const rightNode = this.indexById.get(elementIdKey(rightId))
      if (rightNode) {
        return {
          status: 'RESOLVED',
          offset: this.resolveVisibleOffsetBefore(rightNode),
        }
      }
    }

    if (leftId) {
      const leftNode = this.indexById.get(elementIdKey(leftId))
      if (leftNode) {
        return {
          status: 'RESOLVED',
          offset: this.resolveVisibleOffsetBefore(leftNode) + (leftNode.deleted ? 0 : 1),
        }
      }
      // Left anchor hasn't arrived yet; check right neighbor fallback while marking pending
      if (rightId) {
        const rightNode = this.indexById.get(elementIdKey(rightId))
        if (rightNode) {
          return {
            status: 'PENDING_ELEMENT',
            offset: this.resolveVisibleOffsetBefore(rightNode),
          }
        }
      }
      return { status: 'PENDING_ELEMENT', offset: 0 }
    }

    if (bias === 'AFTER_LEFT') {
      return { status: 'RESOLVED', offset: 0 }
    }

    if (rightId) {
      const rightNode = this.indexById.get(elementIdKey(rightId))
      if (rightNode) {
        return {
          status: 'RESOLVED',
          offset: this.resolveVisibleOffsetBefore(rightNode),
        }
      }
      return { status: 'PENDING_ELEMENT', offset: 0 }
    }

    return { status: 'RESOLVED', offset: this.visibleLength }
  }

  private resolveAnchor(predecessorId: ElementId | null): RgaNode {
    if (!predecessorId) {
      return this.head
    }
    const anchor = this.indexById.get(elementIdKey(predecessorId))
    if (!anchor) {
      throw new Error(`Missing predecessor ElementId: ${elementIdKey(predecessorId)}`)
    }
    return anchor
  }

  private spliceBefore(newNode: RgaNode, nextNode: RgaNode): void {
    const before = nextNode.prev!
    newNode.prev = before
    newNode.next = nextNode
    before.next = newNode
    nextNode.prev = newNode
  }

  private resolveVisibleOffsetBefore(target: RgaNode): number {
    const cached = this.cachedCursorNode
    if (cached !== null) {
      if (cached === target) {
        return this.cachedCursorVisibleOffset
      }
      const LOCAL_STEP_LIMIT = 64
      let fwd: RgaNode | null = cached
      let fwdOffset = this.cachedCursorVisibleOffset
      for (let step = 0; step < LOCAL_STEP_LIMIT && fwd && fwd !== this.tail; step += 1) {
        if (!fwd.deleted) {
          fwdOffset += 1
        }
        fwd = fwd.next
        if (fwd === target) {
          this.cachedCursorNode = target
          this.cachedCursorVisibleOffset = fwdOffset
          return fwdOffset
        }
      }

      let bwd: RgaNode | null = cached.prev
      let bwdOffset = this.cachedCursorVisibleOffset
      for (let step = 0; step < LOCAL_STEP_LIMIT && bwd && bwd !== this.head; step += 1) {
        if (!bwd.deleted) {
          bwdOffset -= 1
        }
        if (bwd === target) {
          this.cachedCursorNode = target
          this.cachedCursorVisibleOffset = bwdOffset
          return bwdOffset
        }
        bwd = bwd.prev
      }
    }

    const computed = this.computeVisibleOffsetBefore(target)
    this.cachedCursorNode = target
    this.cachedCursorVisibleOffset = computed
    return computed
  }

  private computeVisibleOffsetBefore(target: RgaNode): number {
    let offset = 0
    for (let cursor = this.head.next; cursor && cursor !== target; cursor = cursor.next) {
      if (!cursor.deleted) {
        offset += 1
      }
    }
    return offset
  }
}
