export type WorkspaceFileType = 'FILE' | 'FOLDER'

export interface WorkspaceFileItem {
  id: string
  workspaceId: string
  parentId: string | null
  name: string
  path: string
  type: WorkspaceFileType
  language: string | null
  content: string | null
  revision: number
  createdBy: string
  lastModifiedBy: string
  createdAt: string
  updatedAt: string
}

export interface WorkspaceFileTreeNode {
  id: string
  workspaceId: string
  parentId: string | null
  name: string
  path: string
  type: WorkspaceFileType
  language: string | null
  revision: number
  createdBy: string
  lastModifiedBy: string
  createdAt: string
  updatedAt: string
  children: WorkspaceFileTreeNode[]
}

export interface CreateFilePayload {
  name: string
  parentId?: string | null
  language?: string
  content?: string
}

export interface CreateFolderPayload {
  name: string
  parentId?: string | null
}

export interface RenameItemPayload {
  name: string
}

export interface MoveItemPayload {
  targetParentId: string | null
}

export type ImportConflictStrategy = 'RENAME' | 'SKIP' | 'OVERWRITE'

export interface ImportFileEntryPayload {
  relativePath: string
  content: string
}

export interface ImportFilesPayload {
  targetParentId?: string | null
  conflictStrategy?: ImportConflictStrategy
  entries: ImportFileEntryPayload[]
}

export interface ImportFilesResponse {
  importedFiles: WorkspaceFileItem[]
  createdFolders: WorkspaceFileItem[]
  skippedPaths: string[]
  errors: Array<{ relativePath: string; reason: string }>
}

export interface SaveFileContentPayload {
  content: string
  expectedRevision?: number
}

export interface MaterializeFileContentPayload {
  content: string
  crdtSequence?: number
}

export type SaveStatus = 'saved' | 'saving' | 'unsaved' | 'error'

export type CrdtSyncStatus =
  | 'loading'
  | 'offline'
  | 'reconnecting'
  | 'syncing'
  | 'synchronized'
  | 'error'
  | 'recovery_required'

export type ConnectionStatus =
  | 'connecting'
  | 'connected'
  | 'reconnecting'
  | 'disconnected'
  | 'error'

export interface OpenEditorTab {
  fileId: string
  workspaceId: string
  name: string
  path: string
  language: string
  revision: number
  crdtSequence: number
  snapshotVersion: number
  syncStatus: CrdtSyncStatus
  unacknowledgedCount: number
  isDirty: boolean
  saveStatus: SaveStatus
  saveError: string | null
}

export interface CollaboratorPresence {
  userId: string
  username: string
  joinedAt: string
}

export type CrdtProtocolMessageType =
  | 'DOCUMENT_SYNC_RESPONSE'
  | 'DOCUMENT_SYNC_REQUEST'
  | 'DOCUMENT_UPDATE'
  | 'DOCUMENT_SYNC_COMPLETE'
  | 'SNAPSHOT_SAVED'
  | 'DOCUMENT_RESTORED'
  | 'AWARENESS_UPDATE'
  | 'ERROR'

export interface CrdtSerializedUpdate {
  sequence: number
  updateId: string
  updatePayloadBase64: string
}

export interface CrdtProtocolMessage {
  messageType: CrdtProtocolMessageType
  documentId: string
  workspaceId: string
  fileId: string
  senderId: string | null
  senderUsername: string | null
  clientSessionId: string | null
  targetClientSessionId: string | null
  updateId: string | null
  sequence: number | null
  updatePayloadBase64: string | null
  stateVectorBase64: string | null
  snapshotBase64: string | null
  snapshotVersion: number | null
  snapshotBaseSequence: number | null
  updates: CrdtSerializedUpdate[] | null
  requiresSeedFromContent: string | null
  persisted: boolean | null
  snapshotRecommended: boolean | null
  errorCode: string | null
  message: string | null
  timestamp: string
}

export interface WorkspacePresenceEvent {
  workspaceId: string
  collaborators: CollaboratorPresence[]
  timestamp: string
}

export interface WorkspaceFileEvent {
  eventType:
    | 'FILE_CREATED'
    | 'FOLDER_CREATED'
    | 'FILE_SAVED'
    | 'ITEM_RENAMED'
    | 'ITEM_DELETED'
  workspaceId: string
  fileId: string
  parentId: string | null
  name: string
  path: string
  itemType: WorkspaceFileType
  language: string | null
  revision: number
  affectedIds: string[]
  actorId: string
  actorUsername: string
  timestamp: string
}
