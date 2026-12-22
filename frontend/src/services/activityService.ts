import type {
  ActivityItem,
  ActivityPage,
  ActivitySummary,
} from '../types/activity'
import type { ApiResponse } from '../types/api'
import { apiRequest } from './apiClient'

export interface ActivityQueryParams {
  workspaceId?: string
  actorId?: string
  eventType?: string
  category?: string
  dateRange?: string
  from?: string
  to?: string
  search?: string
  sort?: 'newest' | 'oldest'
  page?: number
  size?: number
}

function buildSearchParams(params: ActivityQueryParams): string {
  const query = new URLSearchParams()
  if (params.workspaceId) query.set('workspaceId', params.workspaceId)
  if (params.actorId) query.set('actorId', params.actorId)
  if (params.eventType) query.set('eventType', params.eventType)
  if (params.category && params.category !== 'ALL') {
    query.set('category', params.category)
  }
  if (params.dateRange && params.dateRange !== 'all' && params.dateRange !== 'custom') {
    query.set('dateRange', params.dateRange)
  }
  if (params.from) query.set('from', params.from)
  if (params.to) query.set('to', params.to)
  if (params.search?.trim()) query.set('search', params.search.trim())
  if (params.sort) query.set('sort', params.sort)
  query.set('page', String(params.page ?? 0))
  query.set('size', String(params.size ?? 20))
  return query.toString()
}

export const activityService = {
  async listActivities(params: ActivityQueryParams = {}): Promise<ActivityPage> {
    const qs = buildSearchParams(params)
    const result = await apiRequest<ApiResponse<ActivityPage>>(`/activity?${qs}`, {
      method: 'GET',
      authenticated: true,
    })
    return result.data
  },

  async listWorkspaceActivities(
    workspaceId: string,
    params: Omit<ActivityQueryParams, 'workspaceId'> = {},
  ): Promise<ActivityPage> {
    const qs = buildSearchParams(params)
    const result = await apiRequest<ApiResponse<ActivityPage>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/activity?${qs}`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async getSummary(workspaceId?: string): Promise<ActivitySummary> {
    const qs = workspaceId
      ? `?workspaceId=${encodeURIComponent(workspaceId)}`
      : ''
    const result = await apiRequest<ApiResponse<ActivitySummary>>(
      `/activity/summary${qs}`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async getDetail(activityId: string): Promise<ActivityItem> {
    const result = await apiRequest<ApiResponse<ActivityItem>>(
      `/activity/${encodeURIComponent(activityId)}`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },
}
