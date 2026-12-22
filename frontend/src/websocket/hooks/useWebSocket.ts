import { useCallback, useEffect, useState, useSyncExternalStore } from 'react'
import { webSocketManager } from '../WebSocketManager'
import type { WebSocketSnapshot, WsEnvelope, WsMessageType } from '../WebSocketTypes'

const MAX_RECENT_MESSAGES = 100

/**
 * React hook subscribing safely to the singleton Phase 9 WebSocket client without
 * triggering duplicate connections across renders.
 */
export function useWebSocket(clientOverride = webSocketManager.getClient()) {
  const subscribe = useCallback(
    (onStoreChange: () => void) => clientOverride.subscribeSnapshot(onStoreChange),
    [clientOverride],
  )
  const getSnapshot = useCallback(() => clientOverride.getSnapshot(), [clientOverride])

  const snapshot: WebSocketSnapshot = useSyncExternalStore(subscribe, getSnapshot, getSnapshot)
  const [recentMessages, setRecentMessages] = useState<WsEnvelope[]>([])

  useEffect(() => {
    const unsubscribe = clientOverride.subscribeMessages((envelope) => {
      setRecentMessages((prev) => [envelope, ...prev].slice(0, MAX_RECENT_MESSAGES))
    })
    return unsubscribe
  }, [clientOverride])

  const connect = useCallback(() => clientOverride.connect(), [clientOverride])
  const disconnect = useCallback(() => clientOverride.disconnect(), [clientOverride])
  const joinRoom = useCallback(
    (roomId: string) => clientOverride.joinRoom(roomId),
    [clientOverride],
  )
  const leaveRoom = useCallback(
    (roomId: string) => clientOverride.leaveRoom(roomId),
    [clientOverride],
  )
  const sendMessage = useCallback(
    (roomId: string, content: string, metadata?: Record<string, unknown>) =>
      clientOverride.sendRoomMessage(roomId, content, metadata),
    [clientOverride],
  )
  const sendPing = useCallback(() => clientOverride.sendPing(), [clientOverride])
  const subscribeMessageType = useCallback(
    (type: WsMessageType, listener: (envelope: WsEnvelope) => void) =>
      clientOverride.subscribeMessageType(type, listener),
    [clientOverride],
  )
  const clearMessages = useCallback(() => setRecentMessages([]), [])

  return {
    ...snapshot,
    recentMessages,
    connect,
    disconnect,
    joinRoom,
    leaveRoom,
    sendMessage,
    sendPing,
    subscribeMessageType,
    clearMessages,
  }
}
