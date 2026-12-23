import type { ApiResponse } from '../types/api'
import type {
  AcceptInvitationTokenResult,
  CreateInvitationLinkPayload,
  CreateInvitationPayload,
  NotificationItem,
  NotificationPage,
  ResolvedInvitation,
  UnreadNotificationCount,
  UserSearchResult,
  WorkspaceInvitation,
  WorkspaceInvitationLink,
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

  async resendInvitation(
    workspaceId: string,
    invitationId: string,
  ): Promise<WorkspaceInvitation> {
    const result = await apiRequest<ApiResponse<WorkspaceInvitation>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/invitations/${encodeURIComponent(invitationId)}/resend`,
      {
        method: 'POST',
        authenticated: true,
      },
    )
    return result.data
  },

  async createInvitationLink(
    workspaceId: string,
    payload: CreateInvitationLinkPayload,
  ): Promise<WorkspaceInvitationLink> {
    const result = await apiRequest<ApiResponse<WorkspaceInvitationLink>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/invitation-links`,
      {
        method: 'POST',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async listInvitationLinks(
    workspaceId: string,
  ): Promise<WorkspaceInvitation[]> {
    const result = await apiRequest<ApiResponse<WorkspaceInvitation[]>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/invitation-links`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async regenerateInvitationLink(
    workspaceId: string,
    invitationId: string,
    payload?: CreateInvitationLinkPayload,
  ): Promise<WorkspaceInvitationLink> {
    const result = await apiRequest<ApiResponse<WorkspaceInvitationLink>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/invitation-links/${encodeURIComponent(invitationId)}/regenerate`,
      {
        method: 'POST',
        body: JSON.stringify(payload ?? {}),
        authenticated: true,
      },
    )
    return result.data
  },

  async revokeInvitationLink(
    workspaceId: string,
    invitationId: string,
  ): Promise<WorkspaceInvitation> {
    const result = await apiRequest<ApiResponse<WorkspaceInvitation>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/invitation-links/${encodeURIComponent(invitationId)}`,
      {
        method: 'DELETE',
        authenticated: true,
      },
    )
    return result.data
  },

  async resolveInvitationToken(token: string): Promise<ResolvedInvitation> {
    const params = new URLSearchParams({ token })
    const result = await apiRequest<ApiResponse<ResolvedInvitation>>(
      `/invitations/resolve?${params.toString()}`,
      {
        method: 'GET',
        authenticated: false,
      },
    )
    return result.data
  },

  async acceptInvitationToken(token: string): Promise<AcceptInvitationTokenResult> {
    const result = await apiRequest<ApiResponse<AcceptInvitationTokenResult>>(
      '/invitations/accept-token',
      {
        method: 'POST',
        body: JSON.stringify({ token }),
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
