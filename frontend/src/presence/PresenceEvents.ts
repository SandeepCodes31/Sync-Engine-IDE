import type { WorkspacePresenceSnapshot } from './PresenceTypes'

export type PresenceSnapshotListener = (snapshot: WorkspacePresenceSnapshot) => void

export class PresenceEventHub {
  private readonly listeners = new Set<PresenceSnapshotListener>()

  public subscribe(listener: PresenceSnapshotListener): () => void {
    this.listeners.add(listener)
    return () => {
      this.listeners.delete(listener)
    }
  }

  public emit(snapshot: WorkspacePresenceSnapshot): void {
    for (const listener of Array.from(this.listeners)) {
      listener(snapshot)
    }
  }
}
