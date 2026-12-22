import type { WorkspaceRole } from './workspace'

export interface UserSearchResult {
  id: string
  username: string
  maskedEmail: string
  avatarInitials: string
  alreadyMember: boolean
  pendingInvitation: boolean
}

export interface SharedWorkspaceSummary {
  id: string
  name: string
  description: string
  ownerId: string
  ownerUsername: string
  ownerInitials: string
  currentUserRole: WorkspaceRole
  memberCount: number
  fileCount: number
  languages: string[]
  sharedAt: string
  createdAt: string
  updatedAt: string
}

export interface SharedWorkspacesSummaryStats {
  totalShared: number
  recentlySharedCount: number
  pendingInvitationsCount: number
  editableCount: number
  viewerCount: number
}

export interface SharedWorkspacesOverview {
  workspaces: SharedWorkspaceSummary[]
  summary: SharedWorkspacesSummaryStats
}

export type WorkspaceInvitationStatus =
  | 'PENDING'
  | 'ACCEPTED'
  | 'REJECTED'
  | 'REVOKED'
  | 'EXPIRED'

export interface WorkspaceInvitation {
  id: string
  workspaceId: string
  workspaceName: string
  inviterUserId: string
  inviterUsername: string
  inviteeUserId: string
  inviteeUsername: string
  role: WorkspaceRole
  status: WorkspaceInvitationStatus
  createdAt: string
  expiresAt: string | null
  respondedAt: string | null
}

export interface CreateInvitationPayload {
  userId?: string
  email?: string
  identifier?: string
  role: 'ADMIN' | 'MEMBER' | 'VIEWER'
}

export type NotificationType =
  | 'WORKSPACE_SHARED'
  | 'WORKSPACE_INVITATION_RECEIVED'
  | 'WORKSPACE_INVITATION_ACCEPTED'
  | 'WORKSPACE_INVITATION_REJECTED'
  | 'WORKSPACE_INVITATION_REVOKED'
  | 'WORKSPACE_MEMBER_ADDED'
  | 'WORKSPACE_MEMBER_REMOVED'
  | 'WORKSPACE_MEMBER_ROLE_CHANGED'
  | 'WORKSPACE_MEMBER_LEFT'
  | 'WORKSPACE_DELETED'
  | 'CHAT_MESSAGE_RECEIVED'

export interface NotificationItem {
  id: string
  type: NotificationType
  title: string
  message: string
  workspaceId: string | null
  workspaceName: string | null
  invitationId: string | null
  actorUserId: string | null
  actorUsername: string | null
  role: WorkspaceRole | null
  read: boolean
  readAt: string | null
  createdAt: string
}

export interface NotificationPage {
  items: NotificationItem[]
  unreadCount: number
  total: number
  page: number
  size: number
  hasNext: boolean
}

export interface UnreadNotificationCount {
  unreadCount: number
}
