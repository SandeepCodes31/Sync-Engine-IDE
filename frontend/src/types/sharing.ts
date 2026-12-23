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

export type WorkspaceInvitationType = 'DIRECT_USER' | 'EMAIL' | 'LINK'

export interface WorkspaceInvitation {
  id: string
  workspaceId: string
  workspaceName: string
  inviterUserId: string
  inviterUsername: string
  inviteeUserId: string | null
  inviteeUsername: string | null
  inviteeEmail?: string | null
  invitationType?: WorkspaceInvitationType
  role: WorkspaceRole
  status: WorkspaceInvitationStatus
  personalMessage?: string | null
  reusable?: boolean
  useCount?: number
  emailSent?: boolean
  emailSentAt?: string | null
  emailDeliveryStatus?: string | null
  emailError?: string | null
  resendCount?: number
  lastSentAt?: string | null
  createdAt: string
  expiresAt: string | null
  respondedAt: string | null
}

export interface CreateInvitationPayload {
  userId?: string
  email?: string
  identifier?: string
  role: 'ADMIN' | 'MEMBER' | 'VIEWER'
  personalMessage?: string
}

export interface CreateInvitationLinkPayload {
  role: 'ADMIN' | 'MEMBER' | 'VIEWER'
  expiresInHours?: number
}

export interface WorkspaceInvitationLink {
  invitation: WorkspaceInvitation
  inviteUrl: string
}

export interface ResolvedInvitation {
  invitationId: string
  invitationType: WorkspaceInvitationType
  workspaceId: string
  workspaceName: string
  inviterUsername: string
  role: WorkspaceRole
  status: WorkspaceInvitationStatus
  expiresAt: string | null
  valid: boolean
  requiresEmailMatch: boolean
  maskedInviteeEmail: string | null
  reason: string | null
}

export interface AcceptInvitationTokenResult {
  workspaceId: string
  workspaceName: string
  role: WorkspaceRole
  alreadyMember: boolean
  invitation: WorkspaceInvitation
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
