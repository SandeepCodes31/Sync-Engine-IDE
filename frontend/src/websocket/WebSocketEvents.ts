import type { WebSocketSnapshot, WsEnvelope, WsMessageType } from './WebSocketTypes'

export type EnvelopeListener = (envelope: WsEnvelope) => void
export type SnapshotListener = (snapshot: WebSocketSnapshot) => void

/**
 * Lightweight typed observer hub decoupling STOMP frame arrival from React UI subscribers.
 */
export class WebSocketEventHub {
  private readonly globalEnvelopeListeners = new Set<EnvelopeListener>()
  private readonly typedEnvelopeListeners = new Map<WsMessageType, Set<EnvelopeListener>>()
  private readonly snapshotListeners = new Set<SnapshotListener>()

  public onEnvelope(listener: EnvelopeListener): () => void {
    this.globalEnvelopeListeners.add(listener)
    return () => {
      this.globalEnvelopeListeners.delete(listener)
    }
  }

  public onMessageType(type: WsMessageType, listener: EnvelopeListener): () => void {
    let listeners = this.typedEnvelopeListeners.get(type)
    if (!listeners) {
      listeners = new Set<EnvelopeListener>()
      this.typedEnvelopeListeners.set(type, listeners)
    }
    listeners.add(listener)
    return () => {
      listeners.delete(listener)
      if (listeners.size === 0) {
        this.typedEnvelopeListeners.delete(type)
      }
    }
  }

  public onSnapshot(listener: SnapshotListener): () => void {
    this.snapshotListeners.add(listener)
    return () => {
      this.snapshotListeners.delete(listener)
    }
  }

  public emitEnvelope(envelope: WsEnvelope): void {
    for (const listener of Array.from(this.globalEnvelopeListeners)) {
      listener(envelope)
    }
    const typed = this.typedEnvelopeListeners.get(envelope.type)
    if (typed) {
      for (const listener of Array.from(typed)) {
        listener(envelope)
      }
    }
  }

  public emitSnapshot(snapshot: WebSocketSnapshot): void {
    for (const listener of Array.from(this.snapshotListeners)) {
      listener(snapshot)
    }
  }
}
