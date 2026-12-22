import { useCallback, useEffect, useRef, useState } from 'react'
import { chatService } from '../services/chatService'
import type {
  ChatMessageItem,
  ChatMessageType,
  ChatNotificationItem,
  ChatTypingUser,
} from '../types/chat'
import {
  webSocketManager,
  type ChatDeliveryAckPayload,
  type ChatReadReceiptWsPayload,
  type ChatTypingWsPayload,
  type ChatWsEventPayload,
  type ConnectionState,
  type WebSocketClient,
  type WsEnvelope,
  type WsErrorPayload,
} from '../websocket'

const PAGE_SIZE = 50
const TYPING_EMIT_THROTTLE_MS = 1_500
const TYPING_IDLE_STOP_MS = 3_500
const TYPING_ENTRY_TTL_MS = 5_000
const ACK_TIMEOUT_MS = 12_000

function generateClientMessageId(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return `chat-${crypto.randomUUID()}`
  }
  return `chat-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
}

function mergeOrderedMessages(
  existing: ChatMessageItem[],
  incoming: ChatMessageItem[],
): ChatMessageItem[] {
  const byId = new Map<string, ChatMessageItem>()
  const pendingByClientId = new Map<string, ChatMessageItem>()

  for (const msg of existing) {
    if (msg.deliveryState === 'SENDING' || msg.deliveryState === 'FAILED') {
      if (msg.clientMessageId) {
        pendingByClientId.set(msg.clientMessageId, msg)
      } else {
        byId.set(msg.id, msg)
      }
    } else {
      byId.set(msg.id, msg)
    }
  }

  for (const msg of incoming) {
    if (msg.clientMessageId && pendingByClientId.has(msg.clientMessageId)) {
      pendingByClientId.delete(msg.clientMessageId)
    }
    byId.set(msg.id, { ...msg, deliveryState: 'PERSISTED', deliveryError: null })
  }

  const combined = [...byId.values(), ...pendingByClientId.values()]
  combined.sort((a, b) => {
    const timeDiff = Date.parse(a.createdAt) - Date.parse(b.createdAt)
    if (timeDiff !== 0) return timeDiff
    return a.id.localeCompare(b.id)
  })
  return combined
}

export interface UseWorkspaceChatOptions {
  workspaceId: string
  currentUserId: string | null
  currentUsername: string | null
  chatOpen: boolean
  isNearBottom: boolean
  wsClient?: WebSocketClient
}

export function useWorkspaceChat({
  workspaceId,
  currentUserId,
  currentUsername,
  chatOpen,
  isNearBottom,
  wsClient,
}: UseWorkspaceChatOptions) {
  const activeWsClient = wsClient ?? webSocketManager.getClient()

  const [messages, setMessages] = useState<ChatMessageItem[]>([])
  const [hasMore, setHasMore] = useState(false)
  const [nextCursorCreatedAt, setNextCursorCreatedAt] = useState<string | null>(null)
  const [nextCursorMessageId, setNextCursorMessageId] = useState<string | null>(null)
  const [isLoadingInitial, setIsLoadingInitial] = useState(false)
  const [isLoadingOlder, setIsLoadingOlder] = useState(false)
  const [historyError, setHistoryError] = useState<string | null>(null)
  const [unreadCount, setUnreadCount] = useState(0)
  const [typingUsers, setTypingUsers] = useState<ChatTypingUser[]>([])
  const [notification, setNotification] = useState<ChatNotificationItem | null>(null)
  const [actionError, setActionError] = useState<string | null>(null)

  const chatOpenRef = useRef(chatOpen)
  const isNearBottomRef = useRef(isNearBottom)
  const messagesRef = useRef(messages)
  const ackTimersRef = useRef<Map<string, ReturnType<typeof setTimeout>>>(new Map())
  const lastTypingSentMsRef = useRef(0)
  const typingStopTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null)
  const prevWsStateRef = useRef<ConnectionState>(activeWsClient.getSnapshot().connectionState)
  const lastMarkedReadIdRef = useRef<string | null>(null)

  useEffect(() => {
    chatOpenRef.current = chatOpen
  }, [chatOpen])

  useEffect(() => {
    isNearBottomRef.current = isNearBottom
  }, [isNearBottom])

  useEffect(() => {
    messagesRef.current = messages
  }, [messages])

  const clearAckTimer = useCallback((clientMessageId: string) => {
    const timer = ackTimersRef.current.get(clientMessageId)
    if (timer) {
      clearTimeout(timer)
      ackTimersRef.current.delete(clientMessageId)
    }
  }, [])

  const loadLatestHistory = useCallback(
    async (replaceExisting = false) => {
      if (!workspaceId) return
      setIsLoadingInitial(true)
      setHistoryError(null)
      try {
        const page = await chatService.listMessages(workspaceId, { limit: PAGE_SIZE })
        setMessages((prev) =>
          replaceExisting ? mergeOrderedMessages([], page.messages) : mergeOrderedMessages(prev, page.messages),
        )
        setHasMore(page.hasMore)
        setNextCursorCreatedAt(page.nextCursorCreatedAt)
        setNextCursorMessageId(page.nextCursorMessageId)
        setUnreadCount(page.unreadCount)
        if (page.lastReadMessageId) {
          lastMarkedReadIdRef.current = page.lastReadMessageId
        }
      } catch (err) {
        setHistoryError(err instanceof Error ? err.message : 'Unable to load chat messages')
      } finally {
        setIsLoadingInitial(false)
      }
    },
    [workspaceId],
  )

  const loadOlderMessages = useCallback(async () => {
    if (!workspaceId || !hasMore || isLoadingOlder || !nextCursorCreatedAt) return
    setIsLoadingOlder(true)
    try {
      const page = await chatService.listMessages(workspaceId, {
        beforeCreatedAt: nextCursorCreatedAt,
        beforeMessageId: nextCursorMessageId,
        limit: PAGE_SIZE,
      })
      setMessages((prev) => mergeOrderedMessages(prev, page.messages))
      setHasMore(page.hasMore)
      setNextCursorCreatedAt(page.nextCursorCreatedAt)
      setNextCursorMessageId(page.nextCursorMessageId)
    } catch (err) {
      setActionError(err instanceof Error ? err.message : 'Failed to load older messages')
    } finally {
      setIsLoadingOlder(false)
    }
  }, [workspaceId, hasMore, isLoadingOlder, nextCursorCreatedAt, nextCursorMessageId])

  const markLatestAsRead = useCallback(
    async (explicitMessageId?: string) => {
      if (!workspaceId) return
      const persistedMessages = messagesRef.current.filter(
        (m) => m.deliveryState !== 'SENDING' && m.deliveryState !== 'FAILED',
      )
      const latest = explicitMessageId
        ? persistedMessages.find((m) => m.id === explicitMessageId)
        : persistedMessages[persistedMessages.length - 1]
      if (!latest || latest.id === lastMarkedReadIdRef.current) {
        return
      }
      lastMarkedReadIdRef.current = latest.id
      setUnreadCount(0)

      const wsSnap = activeWsClient.getSnapshot()
      if (wsSnap.connectionState === 'CONNECTED' && wsSnap.joinedRooms.includes(workspaceId)) {
        activeWsClient.sendEnvelope('CHAT_READ_RECEIPT', workspaceId, {
          lastReadMessageId: latest.id,
        })
        return
      }
      try {
        await chatService.markAsRead(workspaceId, latest.id)
      } catch {
        // Ignore non-fatal offline read receipt sync; next open/reconnect retries
      }
    },
    [workspaceId, activeWsClient],
  )

  useEffect(() => {
    const ackTimers = ackTimersRef.current
    let cancelled = false
    lastMarkedReadIdRef.current = null
    if (workspaceId) {
      void Promise.resolve().then(() => {
        if (!cancelled) {
          setMessages([])
          setHasMore(false)
          setNextCursorCreatedAt(null)
          setNextCursorMessageId(null)
          setUnreadCount(0)
          setTypingUsers([])
          setNotification(null)
          setActionError(null)
          void loadLatestHistory(true)
        }
      })
    }
    return () => {
      cancelled = true
      for (const timer of ackTimers.values()) {
        clearTimeout(timer)
      }
      ackTimers.clear()
      if (typingStopTimerRef.current) {
        clearTimeout(typingStopTimerRef.current)
        typingStopTimerRef.current = null
      }
    }
  }, [workspaceId, loadLatestHistory])

  // Clear unread counter when user opens chat at bottom
  useEffect(() => {
    if (!chatOpen || !isNearBottom) return
    const timer = setTimeout(() => {
      setNotification(null)
      if (unreadCount > 0 || messagesRef.current.length > 0) {
        void markLatestAsRead()
      }
    }, 0)
    return () => clearTimeout(timer)
  }, [chatOpen, isNearBottom, unreadCount, markLatestAsRead])

  // Prune expired typing users periodically without extra WS traffic
  useEffect(() => {
    if (typingUsers.length === 0) return
    const timer = setInterval(() => {
      const now = Date.now()
      setTypingUsers((prev) => prev.filter((u) => u.expiresAtMs > now))
    }, 1000)
    return () => clearInterval(timer)
  }, [typingUsers.length])

  // Subscribe cleanly to existing STOMP WebSocket client events
  useEffect(() => {
    if (!workspaceId) return

    const unsubCreated = activeWsClient.subscribeMessageType('CHAT_MESSAGE_CREATED', (env: WsEnvelope) => {
      const payload = env.payload as unknown as ChatWsEventPayload | undefined
      if (!payload || payload.workspaceId !== workspaceId || !payload.message) return
      const msg = payload.message
      if (msg.clientMessageId) {
        clearAckTimer(msg.clientMessageId)
      }
      const alreadyPresent = messagesRef.current.some((m) => m.id === msg.id)
      setMessages((prev) => mergeOrderedMessages(prev, [msg]))

      const fromOther = Boolean(currentUserId && msg.senderId !== currentUserId)
      if (fromOther && !alreadyPresent && !msg.deleted) {
        if (chatOpenRef.current && isNearBottomRef.current) {
          void markLatestAsRead(msg.id)
        } else {
          setUnreadCount((c) => c + 1)
          if (!chatOpenRef.current) {
            const rawPreview = msg.content.replace(/\s+/g, ' ').trim()
            setNotification({
              id: msg.id,
              senderName: msg.senderName,
              preview:
                msg.messageType === 'CODE_SNIPPET'
                  ? `Shared a ${msg.language ?? 'code'} snippet`
                  : rawPreview.length > 80
                    ? `${rawPreview.slice(0, 80)}...`
                    : rawPreview,
              messageType: msg.messageType,
              createdAt: msg.createdAt,
            })
          }
        }
      }
    })

    const unsubUpdated = activeWsClient.subscribeMessageType('CHAT_MESSAGE_UPDATED', (env: WsEnvelope) => {
      const payload = env.payload as unknown as ChatWsEventPayload | undefined
      if (!payload || payload.workspaceId !== workspaceId || !payload.message) return
      const updated = payload.message
      setMessages((prev) =>
        prev.map((m) =>
          m.id === updated.id
            ? { ...updated, deliveryState: 'PERSISTED', deliveryError: null }
            : m,
        ),
      )
    })

    const unsubDeleted = activeWsClient.subscribeMessageType('CHAT_MESSAGE_DELETED', (env: WsEnvelope) => {
      const payload = env.payload as unknown as ChatWsEventPayload | undefined
      if (!payload || payload.workspaceId !== workspaceId || !payload.message) return
      const deletedMsg = payload.message
      setMessages((prev) =>
        prev.map((m) =>
          m.id === deletedMsg.id
            ? { ...deletedMsg, deliveryState: 'PERSISTED', deliveryError: null }
            : m,
        ),
      )
    })

    const unsubAck = activeWsClient.subscribeMessageType('CHAT_DELIVERY_ACK', (env: WsEnvelope) => {
      const ack = env.payload as unknown as ChatDeliveryAckPayload | undefined
      if (!ack || ack.workspaceId !== workspaceId || !ack.clientMessageId) return
      clearAckTimer(ack.clientMessageId)
      if (ack.persisted && ack.message) {
        setMessages((prev) => mergeOrderedMessages(prev, [ack.message!]))
      } else if (!ack.persisted) {
        const errMsg = ack.note || 'Failed to persist message in MongoDB'
        setMessages((prev) =>
          prev.map((m) =>
            m.clientMessageId === ack.clientMessageId
              ? { ...m, deliveryState: 'FAILED', deliveryError: errMsg }
              : m,
          ),
        )
      }
    })

    const unsubTyping = activeWsClient.subscribeMessageType('CHAT_TYPING', (env: WsEnvelope) => {
      const payload = env.payload as unknown as ChatTypingWsPayload | undefined
      if (!payload || payload.workspaceId !== workspaceId || !payload.userId) return
      if (currentUserId && payload.userId === currentUserId) return
      const expiresAtMs = Date.now() + TYPING_ENTRY_TTL_MS
      setTypingUsers((prev) => {
        const filtered = prev.filter((u) => u.userId !== payload.userId)
        if (!payload.typing) return filtered
        return [...filtered, { userId: payload.userId, username: payload.username, expiresAtMs }]
      })
    })

    const unsubRead = activeWsClient.subscribeMessageType('CHAT_READ_RECEIPT', (env: WsEnvelope) => {
      const payload = env.payload as unknown as ChatReadReceiptWsPayload | undefined
      if (!payload || payload.workspaceId !== workspaceId) return
      if (currentUserId && payload.userId === currentUserId) {
        setUnreadCount(payload.unreadCount)
        if (payload.lastReadMessageId) {
          lastMarkedReadIdRef.current = payload.lastReadMessageId
        }
      }
    })

    const unsubRoomErr = activeWsClient.subscribeMessageType('ROOM_ERROR', (env: WsEnvelope) => {
      const err = env.payload as unknown as WsErrorPayload | undefined
      if (!err?.relatedMessageId) return
      clearAckTimer(err.relatedMessageId)
      setMessages((prev) =>
        prev.map((m) =>
          m.clientMessageId === err.relatedMessageId
            ? { ...m, deliveryState: 'FAILED', deliveryError: err.message }
            : m,
        ),
      )
    })

    const unsubSnap = activeWsClient.subscribeSnapshot((snap) => {
      const prevState = prevWsStateRef.current
      prevWsStateRef.current = snap.connectionState
      if (snap.connectionState === 'CONNECTED' && prevState !== 'CONNECTED') {
        void loadLatestHistory(false)
      }
    })

    return () => {
      unsubCreated()
      unsubUpdated()
      unsubDeleted()
      unsubAck()
      unsubTyping()
      unsubRead()
      unsubRoomErr()
      unsubSnap()
    }
  }, [workspaceId, currentUserId, activeWsClient, clearAckTimer, loadLatestHistory, markLatestAsRead])

  const emitTypingStatus = useCallback(
    (typing: boolean) => {
      if (!workspaceId) return
      const wsSnap = activeWsClient.getSnapshot()
      if (wsSnap.connectionState !== 'CONNECTED' || !wsSnap.joinedRooms.includes(workspaceId)) {
        return
      }
      if (typing) {
        const now = Date.now()
        if (now - lastTypingSentMsRef.current >= TYPING_EMIT_THROTTLE_MS) {
          lastTypingSentMsRef.current = now
          activeWsClient.sendEnvelope('CHAT_TYPING', workspaceId, { typing: true })
        }
        if (typingStopTimerRef.current) {
          clearTimeout(typingStopTimerRef.current)
        }
        typingStopTimerRef.current = setTimeout(() => {
          activeWsClient.sendEnvelope('CHAT_TYPING', workspaceId, { typing: false })
        }, TYPING_IDLE_STOP_MS)
      } else {
        if (typingStopTimerRef.current) {
          clearTimeout(typingStopTimerRef.current)
          typingStopTimerRef.current = null
        }
        activeWsClient.sendEnvelope('CHAT_TYPING', workspaceId, { typing: false })
      }
    },
    [workspaceId, activeWsClient],
  )

  const dispatchMessageOverWsOrFail = useCallback(
    (pendingItem: ChatMessageItem) => {
      const clientMsgId = pendingItem.clientMessageId!
      const wsSnap = activeWsClient.getSnapshot()
      if (wsSnap.connectionState !== 'CONNECTED' || !wsSnap.joinedRooms.includes(workspaceId)) {
        setMessages((prev) =>
          prev.map((m) =>
            m.clientMessageId === clientMsgId
              ? {
                  ...m,
                  deliveryState: 'FAILED',
                  deliveryError: 'WebSocket disconnected — click Retry once reconnected',
                }
              : m,
          ),
        )
        return
      }

      const sent = activeWsClient.sendEnvelope('CHAT_MESSAGE', workspaceId, {
        content: pendingItem.content,
        messageType: pendingItem.messageType,
        language: pendingItem.language,
        parentMessageId: pendingItem.parentMessageId,
        clientMessageId: clientMsgId,
      })

      if (!sent) {
        setMessages((prev) =>
          prev.map((m) =>
            m.clientMessageId === clientMsgId
              ? {
                  ...m,
                  deliveryState: 'FAILED',
                  deliveryError: 'Failed to transmit message — click Retry',
                }
              : m,
          ),
        )
        return
      }

      const timer = setTimeout(() => {
        ackTimersRef.current.delete(clientMsgId)
        setMessages((prev) =>
          prev.map((m) =>
            m.clientMessageId === clientMsgId && m.deliveryState === 'SENDING'
              ? {
                  ...m,
                  deliveryState: 'FAILED',
                  deliveryError: 'Delivery confirmation timed out — click Retry',
                }
              : m,
          ),
        )
      }, ACK_TIMEOUT_MS)
      ackTimersRef.current.set(clientMsgId, timer)
    },
    [workspaceId, activeWsClient],
  )

  const sendMessage = useCallback(
    (params: {
      content: string
      messageType: ChatMessageType
      language: string | null
      parentMessage: ChatMessageItem | null
    }) => {
      if (!workspaceId || !currentUserId) return
      setActionError(null)
      emitTypingStatus(false)

      const clientMessageId = generateClientMessageId()
      const nowIso = new Date().toISOString()
      const optimistic: ChatMessageItem = {
        id: clientMessageId,
        workspaceId,
        senderId: currentUserId,
        senderName: currentUsername || 'You',
        content: params.content,
        messageType: params.messageType,
        language: params.messageType === 'CODE_SNIPPET' ? (params.language ?? 'plaintext') : null,
        parentMessageId: params.parentMessage?.id ?? null,
        parentPreviewSender: params.parentMessage?.senderName ?? null,
        parentPreviewSnippet: params.parentMessage
          ? params.parentMessage.deleted
            ? 'This message was deleted'
            : params.parentMessage.content.slice(0, 120)
          : null,
        clientMessageId,
        createdAt: nowIso,
        updatedAt: nowIso,
        edited: false,
        deleted: false,
        deliveryState: 'SENDING',
        deliveryError: null,
      }

      setMessages((prev) => [...prev, optimistic])
      dispatchMessageOverWsOrFail(optimistic)
    },
    [workspaceId, currentUserId, currentUsername, emitTypingStatus, dispatchMessageOverWsOrFail],
  )

  const retryMessage = useCallback(
    (clientMessageId: string) => {
      const target = messagesRef.current.find((m) => m.clientMessageId === clientMessageId)
      if (!target) return
      setActionError(null)
      const reset: ChatMessageItem = {
        ...target,
        deliveryState: 'SENDING',
        deliveryError: null,
      }
      setMessages((prev) =>
        prev.map((m) => (m.clientMessageId === clientMessageId ? reset : m)),
      )
      dispatchMessageOverWsOrFail(reset)
    },
    [dispatchMessageOverWsOrFail],
  )

  const editMessage = useCallback(
    async (messageId: string, updatedContent: string) => {
      if (!workspaceId) return
      setActionError(null)
      try {
        const updated = await chatService.editMessage(workspaceId, messageId, updatedContent)
        setMessages((prev) =>
          prev.map((m) =>
            m.id === updated.id
              ? { ...updated, deliveryState: 'PERSISTED', deliveryError: null }
              : m,
          ),
        )
      } catch (err) {
        setActionError(err instanceof Error ? err.message : 'Failed to edit message')
        throw err
      }
    },
    [workspaceId],
  )

  const deleteMessage = useCallback(
    async (messageId: string) => {
      if (!workspaceId) return
      setActionError(null)
      try {
        const deleted = await chatService.deleteMessage(workspaceId, messageId)
        setMessages((prev) =>
          prev.map((m) =>
            m.id === deleted.id
              ? { ...deleted, deliveryState: 'PERSISTED', deliveryError: null }
              : m,
          ),
        )
      } catch (err) {
        setActionError(err instanceof Error ? err.message : 'Failed to delete message')
        throw err
      }
    },
    [workspaceId],
  )

  return {
    messages,
    hasMore,
    isLoadingInitial,
    isLoadingOlder,
    historyError,
    actionError,
    unreadCount,
    typingUsers,
    notification: chatOpen ? null : notification,
    dismissNotification: () => setNotification(null),
    reloadHistory: () => loadLatestHistory(false),
    loadOlderMessages,
    sendMessage,
    retryMessage,
    editMessage,
    deleteMessage,
    emitTypingStatus,
    markLatestAsRead,
  }
}
