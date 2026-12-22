import type { ApiResponse } from '../types/api'
import type {
  RestoreRevisionResult,
  RevisionDetail,
  RevisionDiff,
  RevisionPage,
  RevisionSummary,
} from '../types/revision'
import { apiRequest } from './apiClient'

export const revisionService = {
  async listRevisions(
    workspaceId: string,
    fileId: string,
    page = 0,
    size = 20,
  ): Promise<RevisionPage> {
    const query = new URLSearchParams({
      page: String(page),
      size: String(size),
    })
    const result = await apiRequest<ApiResponse<RevisionPage>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files/${encodeURIComponent(fileId)}/revisions?${query.toString()}`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async getRevisionDetail(
    workspaceId: string,
    fileId: string,
    revisionId: string,
  ): Promise<RevisionDetail> {
    const result = await apiRequest<ApiResponse<RevisionDetail>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files/${encodeURIComponent(fileId)}/revisions/${encodeURIComponent(revisionId)}`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async compareRevisions(
    workspaceId: string,
    fileId: string,
    baseRevisionId: string,
    targetRevisionId: string,
  ): Promise<RevisionDiff> {
    const query = new URLSearchParams({
      baseRevisionId,
      targetRevisionId,
    })
    const result = await apiRequest<ApiResponse<RevisionDiff>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files/${encodeURIComponent(fileId)}/revisions/compare?${query.toString()}`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async createManualCheckpoint(
    workspaceId: string,
    fileId: string,
    message?: string,
  ): Promise<RevisionSummary> {
    const result = await apiRequest<ApiResponse<RevisionSummary>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files/${encodeURIComponent(fileId)}/revisions`,
      {
        method: 'POST',
        body: JSON.stringify(message && message.trim() ? { message: message.trim() } : {}),
        authenticated: true,
      },
    )
    return result.data
  },

  async restoreRevision(
    workspaceId: string,
    fileId: string,
    revisionId: string,
    message?: string,
  ): Promise<RestoreRevisionResult> {
    const result = await apiRequest<ApiResponse<RestoreRevisionResult>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/files/${encodeURIComponent(fileId)}/revisions/${encodeURIComponent(revisionId)}/restore`,
      {
        method: 'POST',
        body: JSON.stringify(message && message.trim() ? { message: message.trim() } : {}),
        authenticated: true,
      },
    )
    return result.data
  },
}
