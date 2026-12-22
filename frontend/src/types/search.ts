export interface WorkspaceSearchResult {
  id: string
  name: string
  description: string
  role: string
  memberCount: number
  updatedAt: string
}

export interface FileSearchResult {
  id: string
  workspaceId: string
  workspaceName: string
  name: string
  path: string
  language: string | null
  updatedAt: string
}

export interface FolderSearchResult {
  id: string
  workspaceId: string
  workspaceName: string
  name: string
  path: string
  updatedAt: string
}

export interface CollaboratorSearchResult {
  userId: string
  username: string
  workspaceId: string
  workspaceName: string
  role: string
}

export interface GlobalSearchResponse {
  query: string
  workspaces: WorkspaceSearchResult[]
  files: FileSearchResult[]
  folders: FolderSearchResult[]
  collaborators: CollaboratorSearchResult[]
  totalResults: number
}
