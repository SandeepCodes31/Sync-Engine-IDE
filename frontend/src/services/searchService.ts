import type { ApiResponse } from '../types/api'
import type { GlobalSearchResponse } from '../types/search'
import { apiRequest } from './apiClient'

export const searchService = {
  async globalSearch(
    query: string,
    limit = 8,
    signal?: AbortSignal,
  ): Promise<GlobalSearchResponse> {
    const params = new URLSearchParams({
      q: query.trim(),
      limit: String(limit),
    })
    const result = await apiRequest<ApiResponse<GlobalSearchResponse>>(
      `/search?${params.toString()}`,
      {
        method: 'GET',
        authenticated: true,
        signal,
      },
    )
    return result.data
  },
}
