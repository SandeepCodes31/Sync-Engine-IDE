import type { ApiResponse } from '../types/api'
import type {
  ChatHistoryPage,
  ChatMessageItem,
  ChatMessageType,
  ChatUnreadSummary,
} from '../types/chat'
import { apiRequest } from './apiClient'

export const chatService = {
  async listMessages(
    workspaceId: string,
    options: {
      beforeCreatedAt?: string | null
      beforeMessageId?: string | null
      limit?: number
    } = {},
  ): Promise<ChatHistoryPage> {
    const query = new URLSearchParams()
    if (options.beforeCreatedAt) {
      query.set('beforeCreatedAt', options.beforeCreatedAt)
    }
    if (options.beforeMessageId) {
      query.set('beforeMessageId', options.beforeMessageId)
    }
    if (typeof options.limit === 'number') {
      query.set('limit', String(options.limit))
    }
    const qs = query.toString()
    const path = `/workspaces/${encodeURIComponent(workspaceId)}/chat/messages${qs ? `?${qs}` : ''}`
    const result = await apiRequest<ApiResponse<ChatHistoryPage>>(path, {
      method: 'GET',
      authenticated: true,
    })
    return result.data
  },

  async sendMessage(
    workspaceId: string,
    payload: {
      content: string
      messageType?: ChatMessageType
      language?: string | null
      parentMessageId?: string | null
      clientMessageId?: string | null
    },
  ): Promise<ChatMessageItem> {
    const result = await apiRequest<ApiResponse<ChatMessageItem>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/chat/messages`,
      {
        method: 'POST',
        body: JSON.stringify(payload),
        authenticated: true,
      },
    )
    return result.data
  },

  async editMessage(
    workspaceId: string,
    messageId: string,
    content: string,
  ): Promise<ChatMessageItem> {
    const result = await apiRequest<ApiResponse<ChatMessageItem>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/chat/messages/${encodeURIComponent(messageId)}`,
      {
        method: 'PATCH',
        body: JSON.stringify({ content }),
        authenticated: true,
      },
    )
    return result.data
  },

  async deleteMessage(
    workspaceId: string,
    messageId: string,
  ): Promise<ChatMessageItem> {
    const result = await apiRequest<ApiResponse<ChatMessageItem>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/chat/messages/${encodeURIComponent(messageId)}`,
      {
        method: 'DELETE',
        authenticated: true,
      },
    )
    return result.data
  },

  async markAsRead(
    workspaceId: string,
    lastReadMessageId: string,
  ): Promise<ChatUnreadSummary> {
    const result = await apiRequest<ApiResponse<ChatUnreadSummary>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/chat/read`,
      {
        method: 'POST',
        body: JSON.stringify({ lastReadMessageId }),
        authenticated: true,
      },
    )
    return result.data
  },

  async getUnreadSummary(workspaceId: string): Promise<ChatUnreadSummary> {
    const result = await apiRequest<ApiResponse<ChatUnreadSummary>>(
      `/workspaces/${encodeURIComponent(workspaceId)}/chat/unread`,
      {
        method: 'GET',
        authenticated: true,
      },
    )
    return result.data
  },
}
