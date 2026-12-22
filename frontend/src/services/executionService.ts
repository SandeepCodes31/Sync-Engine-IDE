import type { ApiResponse } from '../types/api'
import type {
  ExecutionCapabilities,
  ExecutionHistoryItem,
  ExecutionResult,
  ExecutionStatusPoll,
  SubmitExecutionPayload,
} from '../types/execution'
import { apiRequest } from './apiClient'

export const executionService = {
  async getCapabilities(refresh = false): Promise<ExecutionCapabilities> {
    const query = refresh ? '?refresh=true' : ''
    const result = await apiRequest<ApiResponse<ExecutionCapabilities>>(
      `/executions/capabilities${query}`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async getHistory(workspaceId: string): Promise<ExecutionHistoryItem[]> {
    const result = await apiRequest<ApiResponse<ExecutionHistoryItem[]>>(
      `/executions/history?workspaceId=${encodeURIComponent(workspaceId)}`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async submitExecution(payload: SubmitExecutionPayload): Promise<ExecutionResult> {
    const result = await apiRequest<ApiResponse<ExecutionResult>>('/executions', {
      method: 'POST',
      body: JSON.stringify(payload),
      authenticated: true,
    })
    return result.data
  },

  async sendStdin(
    executionId: string,
    input: string,
    eof = false,
  ): Promise<{ accepted: boolean }> {
    const result = await apiRequest<ApiResponse<{ accepted: boolean }>>(
      `/executions/${encodeURIComponent(executionId)}/stdin`,
      {
        method: 'POST',
        body: JSON.stringify({ input, eof }),
        authenticated: true,
      },
    )
    return result.data
  },

  async getExecutionResult(executionId: string): Promise<ExecutionResult> {
    const result = await apiRequest<ApiResponse<ExecutionResult>>(
      `/executions/${encodeURIComponent(executionId)}`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async getExecutionStatus(executionId: string): Promise<ExecutionStatusPoll> {
    const result = await apiRequest<ApiResponse<ExecutionStatusPoll>>(
      `/executions/${encodeURIComponent(executionId)}/status`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },

  async cancelExecution(executionId: string): Promise<ExecutionResult> {
    const result = await apiRequest<ApiResponse<ExecutionResult>>(
      `/executions/${encodeURIComponent(executionId)}/cancel`,
      {
        method: 'POST',
        authenticated: true,
      },
    )
    return result.data
  },
}
