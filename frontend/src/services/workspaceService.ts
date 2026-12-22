import type { ApiResponse } from '../types/api'
import type { SharedWorkspacesOverview } from '../types/sharing'
import type {
  AddWorkspaceMemberPayload,
  CreateWorkspacePayload,
  UpdateMemberRolePayload,
  UpdateWorkspacePayload,
  WorkspaceDetail,
  WorkspaceMember,
  WorkspaceSummary,
} from '../types/workspace'
import { apiRequest } from './apiClient'

export const workspaceService = {
  async listWorkspaces(): Promise<WorkspaceSummary[]> {
    const result = await apiRequest<ApiResponse<WorkspaceSummary[]>>(
      '/workspaces',
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async listSharedWorkspaces(params?: {
    search?: string
    role?: string
    sort?: string
  }): Promise<SharedWorkspacesOverview> {
    const searchParams = new URLSearchParams()
    if (params?.search?.trim()) {
      searchParams.set('search', params.search.trim())
    }
    if (params?.role && params.role !== 'ALL') {
      searchParams.set('role', params.role)
    }
    if (params?.sort) {
      searchParams.set('sort', params.sort)
    }
    const qs = searchParams.toString()
    const path = qs ? `/workspaces/shared?${qs}` : '/workspaces/shared'
    const result = await apiRequest<ApiResponse<SharedWorkspacesOverview>>(
      path,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async getWorkspace(workspaceId: string): Promise<WorkspaceDetail> {
    const result = await apiRequest<ApiResponse<WorkspaceDetail>>(
      `/workspaces/${encodeURIComponent(workspaceId)}`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async createWorkspace(
    payload: CreateWorkspacePayload,
  ): Promise<WorkspaceDetail> {
    const result = await apiRequest<ApiResponse<WorkspaceDetail>>(
      '/workspaces',
      {
        method: 'POST',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async updateWorkspace(
    workspaceId: string,
    payload: UpdateWorkspacePayload,
  ): Promise<WorkspaceDetail> {
    const result = await apiRequest<ApiResponse<WorkspaceDetail>>(
      `/workspaces/${encodeURIComponent(workspaceId)}`,
      {
        method: 'PUT',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async deleteWorkspace(workspaceId: string): Promise<void> {
    await apiRequest<ApiResponse<null>>(
      `/workspaces/${encodeURIComponent(workspaceId)}`,
      {
        method: 'DELETE',
        authenticated: true,
      },
    )
  },

  async listMembers(workspaceId: string): Promise<WorkspaceMember[]> {
    const result = await apiRequest<ApiResponse<WorkspaceMember[]>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/members`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async addMember(
    workspaceId: string,
    payload: AddWorkspaceMemberPayload,
  ): Promise<WorkspaceMember> {
    const result = await apiRequest<ApiResponse<WorkspaceMember>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/members`,
      {
        method: 'POST',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async updateMemberRole(
    workspaceId: string,
    userId: string,
    payload: UpdateMemberRolePayload,
  ): Promise<WorkspaceMember> {
    const result = await apiRequest<ApiResponse<WorkspaceMember>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/members/${encodeURIComponent(userId)}/role`,
      {
        method: 'PUT',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async removeMember(workspaceId: string, userId: string): Promise<void> {
    await apiRequest<ApiResponse<null>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/members/${encodeURIComponent(userId)}`,
      {
        method: 'DELETE',
        authenticated: true,
      },
    )
  },

  async leaveWorkspace(workspaceId: string): Promise<void> {
    await apiRequest<ApiResponse<null>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/members/me`,
      {
        method: 'DELETE',
        authenticated: true,
      },
    )
  },
}
