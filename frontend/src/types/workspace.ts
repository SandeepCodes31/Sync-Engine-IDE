export type WorkspaceRole = 'OWNER' | 'ADMIN' | 'MEMBER' | 'VIEWER'

export interface WorkspaceMember {
  userId: string
  username: string
  email: string
  role: WorkspaceRole
  joinedAt: string
}

export interface WorkspaceSummary {
  id: string
  name: string
  description: string
  ownerId: string
  currentUserRole: WorkspaceRole
  memberCount: number
  createdAt: string
  updatedAt: string
}

export interface WorkspaceDetail {
  id: string
  name: string
  description: string
  ownerId: string
  currentUserRole: WorkspaceRole
  memberCount: number
  members: WorkspaceMember[]
  createdAt: string
  updatedAt: string
}

export interface CreateWorkspacePayload {
  name: string
  description?: string
}

export interface UpdateWorkspacePayload {
  name: string
  description?: string
}

export interface AddWorkspaceMemberPayload {
  userId?: string
  email?: string
  identifier?: string
  role?: 'ADMIN' | 'MEMBER' | 'VIEWER'
}

export interface UpdateMemberRolePayload {
  role: 'ADMIN' | 'MEMBER' | 'VIEWER'
}
