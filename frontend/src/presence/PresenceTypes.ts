import type {
  CollaboratorPresenceView,
  DocumentViewerView,
  ServerPresenceStatus,
} from '../websocket'

export interface WorkspacePresenceSnapshot {
  workspaceId: string | null
  activeDocumentId: string | null
  selfStatus: ServerPresenceStatus
  collaborators: CollaboratorPresenceView[]
  documentViewers: DocumentViewerView[]
  distributedDegraded?: boolean
  lastError: string | null
}
