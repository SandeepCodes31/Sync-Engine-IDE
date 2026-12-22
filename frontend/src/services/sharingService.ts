import type { ApiResponse } from '../types/api'
import type {
  CreateInvitationPayload,
  NotificationItem,
  NotificationPage,
  UnreadNotificationCount,
  UserSearchResult,
  WorkspaceInvitation,
} from '../types/sharing'
import { apiRequest } from './apiClient'

export const sharingService = {
  async searchUsers(
    query: string,
    workspaceId?: string,
    limit = 8,
  ): Promise<UserSearchResult[]> {
    const params = new URLSearchParams({
      query,
      limit: String(limit),
    })
    if (workspaceId) {
      params.set('workspaceId', workspaceId)
    }
    const result = await apiRequest<ApiResponse<UserSearchResult[]>>(
      `/users/search?${params.toString()}`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async createInvitation(
    workspaceId: string,
    payload: CreateInvitationPayload,
  ): Promise<WorkspaceInvitation> {
    const result = await apiRequest<ApiResponse<WorkspaceInvitation>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/invitations`,
      {
        method: 'POST',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async listWorkspaceInvitations(
    workspaceId: string,
  ): Promise<WorkspaceInvitation[]> {
    const result = await apiRequest<ApiResponse<WorkspaceInvitation[]>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/invitations`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async revokeInvitation(
    workspaceId: string,
    invitationId: string,
  ): Promise<WorkspaceInvitation> {
    const result = await apiRequest<ApiResponse<WorkspaceInvitation>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/invitations/${encodeURIComponent(invitationId)}`,
      {
        method: 'DELETE',
        authenticated: true,
      },
    )
    return result.data
  },

  async listMyInvitations(): Promise<WorkspaceInvitation[]> {
    const result = await apiRequest<ApiResponse<WorkspaceInvitation[]>>(
      '/invitations',
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async acceptInvitation(invitationId: string): Promise<WorkspaceInvitation> {
    const result = await apiRequest<ApiResponse<WorkspaceInvitation>>(
      `/invitations/${encodeURIComponent(invitationId)}/accept`,
      {
        method: 'POST',
        authenticated: true,
      },
    )
    return result.data
  },

  async rejectInvitation(invitationId: string): Promise<WorkspaceInvitation> {
    const result = await apiRequest<ApiResponse<WorkspaceInvitation>>(
      `/invitations/${encodeURIComponent(invitationId)}/reject`,
      {
        method: 'POST',
        authenticated: true,
      },
    )
    return result.data
  },

  async listNotifications(
    page = 0,
    size = 20,
    unreadOnly = false,
  ): Promise<NotificationPage> {
    const params = new URLSearchParams({
      page: String(page),
      size: String(size),
      unreadOnly: String(unreadOnly),
    })
    const result = await apiRequest<ApiResponse<NotificationPage>>(
      `/notifications?${params.toString()}`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async getUnreadCount(): Promise<UnreadNotificationCount> {
    const result = await apiRequest<ApiResponse<UnreadNotificationCount>>(
      '/notifications/unread-count',
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async markNotificationRead(notificationId: string): Promise<NotificationItem> {
    const result = await apiRequest<ApiResponse<NotificationItem>>(
      `/notifications/${encodeURIComponent(notificationId)}/read`,
      {
        method: 'PATCH',
        authenticated: true,
      },
    )
    return result.data
  },

  async markAllNotificationsRead(): Promise<UnreadNotificationCount> {
    const result = await apiRequest<ApiResponse<UnreadNotificationCount>>(
      '/notifications/read-all',
      {
        method: 'POST',
        authenticated: true,
      },
    )
    return result.data
  },
}
