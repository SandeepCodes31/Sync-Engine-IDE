export type WorkspaceActivityCategory =
  | 'WORKSPACE'
  | 'FILE'
  | 'DOCUMENT'
  | 'REVISION'
  | 'SHARING'
  | 'COLLABORATION'

export type WorkspaceActivityType =
  | 'WORKSPACE_CREATED'
  | 'WORKSPACE_UPDATED'
  | 'WORKSPACE_RENAMED'
  | 'WORKSPACE_DELETED'
  | 'FILE_CREATED'
  | 'FILE_UPDATED'
  | 'FILE_RENAMED'
  | 'FILE_DELETED'
  | 'FILE_MOVED'
  | 'FOLDER_CREATED'
  | 'FOLDER_RENAMED'
  | 'FOLDER_DELETED'
  | 'FOLDER_MOVED'
  | 'DOCUMENT_EDITED'
  | 'DOCUMENT_SAVED'
  | 'REVISION_CREATED'
  | 'REVISION_RESTORED'
  | 'MEMBER_ADDED'
  | 'MEMBER_REMOVED'
  | 'MEMBER_ROLE_CHANGED'
  | 'MEMBER_LEFT'
  | 'INVITATION_SENT'
  | 'INVITATION_ACCEPTED'
  | 'INVITATION_REJECTED'
  | 'INVITATION_REVOKED'
  | 'COLLABORATOR_JOINED'
  | 'COLLABORATOR_LEFT'

export interface ActivityItem {
  id: string
  activityId: string
  workspaceId: string
  workspaceName: string
  actorUserId: string
  actorDisplayName: string
  actorAvatarInitials: string
  eventType: WorkspaceActivityType
  category: WorkspaceActivityCategory
  action: string
  description: string
  resourceType: string | null
  resourceId: string | null
  resourceName: string | null
  previousResourceName: string | null
  targetUserId: string | null
  targetDisplayName: string | null
  metadata: Record<string, unknown>
  createdAt: string
  updatedAt: string
}

export interface ActivityWorkspaceFilterOption {
  workspaceId: string
  workspaceName: string
}

export interface ActivityActorFilterOption {
  userId: string
  displayName: string
  avatarInitials: string
}

export interface ActivitySummary {
  totalActivities: number
  activitiesToday: number
  activeWorkspaces: number
  collaboratorActivities: number
  categoryCounts: Record<string, number>
  availableWorkspaces: ActivityWorkspaceFilterOption[]
  availableActors: ActivityActorFilterOption[]
}

export interface ActivityPage {
  activities: ActivityItem[]
  page: number
  size: number
  totalElements: number
  totalPages: number
  hasNext: boolean
}

export type ActivityDateRangePreset = 'all' | 'today' | '7d' | '30d' | 'custom'
export type ActivitySortOrder = 'newest' | 'oldest'

export interface ActivityFilterState {
  search: string
  workspaceId: string
  category: string
  actorId: string
  dateRange: ActivityDateRangePreset
  fromDate: string
  toDate: string
  sort: ActivitySortOrder
}
