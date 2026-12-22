import type { DocumentDiagnosticsSnapshot } from './CollaborationTypes'

export type DiagnosticsListener = (snapshot: DocumentDiagnosticsSnapshot) => void
export type ActiveDocumentListener = (activeDiagnostics: DocumentDiagnosticsSnapshot | null) => void

/**
 * Lightweight typed event hub propagating document synchronization state and diagnostics
 * to React hooks and subscribers cleanly.
 */
export class CollaborationEventHub {
  private readonly documentListeners = new Map<string, Set<DiagnosticsListener>>()
  private readonly activeListeners = new Set<ActiveDocumentListener>()

  public onDocumentDiagnostics(
    documentKey: string,
    listener: DiagnosticsListener,
  ): () => void {
    let listeners = this.documentListeners.get(documentKey)
    if (!listeners) {
      listeners = new Set<DiagnosticsListener>()
      this.documentListeners.set(documentKey, listeners)
    }
    listeners.add(listener)
    return () => {
      listeners.delete(listener)
      if (listeners.size === 0) {
        this.documentListeners.delete(documentKey)
      }
    }
  }

  public onActiveDiagnostics(listener: ActiveDocumentListener): () => void {
    this.activeListeners.add(listener)
    return () => {
      this.activeListeners.delete(listener)
    }
  }

  public emitDocument(snapshot: DocumentDiagnosticsSnapshot): void {
    const listeners = this.documentListeners.get(snapshot.documentKey)
    if (listeners) {
      for (const listener of Array.from(listeners)) {
        listener(snapshot)
      }
    }
  }

  public emitActive(snapshot: DocumentDiagnosticsSnapshot | null): void {
    for (const listener of Array.from(this.activeListeners)) {
      listener(snapshot)
    }
  }
}
