export type ChatMessageType = 'TEXT' | 'CODE_SNIPPET'

export type ChatCodeLanguage =
  | 'java'
  | 'python'
  | 'cpp'
  | 'javascript'
  | 'plaintext'

export type ChatMessageDeliveryState = 'PERSISTED' | 'SENDING' | 'FAILED'

export interface ChatMessageItem {
  id: string
  workspaceId: string
  senderId: string
  senderName: string
  content: string
  messageType: ChatMessageType
  language: string | null
  parentMessageId: string | null
  parentPreviewSender: string | null
  parentPreviewSnippet: string | null
  clientMessageId: string | null
  createdAt: string
  updatedAt: string
  edited: boolean
  deleted: boolean
  deliveryState?: ChatMessageDeliveryState
  deliveryError?: string | null
}

export interface ChatHistoryPage {
  workspaceId: string
  messages: ChatMessageItem[]
  hasMore: boolean
  nextCursorCreatedAt: string | null
  nextCursorMessageId: string | null
  unreadCount: number
  lastReadMessageId: string | null
  lastReadCreatedAt: string | null
}

export interface ChatUnreadSummary {
  workspaceId: string
  unreadCount: number
  lastReadMessageId: string | null
  lastReadCreatedAt: string | null
}

export interface ChatTypingUser {
  userId: string
  username: string
  expiresAtMs: number
}

export interface ChatNotificationItem {
  id: string
  senderName: string
  preview: string
  messageType: ChatMessageType
  createdAt: string
}
