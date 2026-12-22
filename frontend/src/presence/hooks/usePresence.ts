import { useCallback, useEffect, useMemo, useSyncExternalStore } from 'react'
import { webSocketManager, type WebSocketClient } from '../../websocket'
import { PresenceManager } from '../PresenceManager'
import type { WorkspacePresenceSnapshot } from '../PresenceTypes'

export function usePresence(
  workspaceId: string,
  clientOverride?: WebSocketClient,
) {
  const wsClient = clientOverride ?? webSocketManager.getClient()
  const manager = useMemo(() => new PresenceManager(wsClient), [wsClient])

  useEffect(() => {
    return () => {
      manager.dispose()
    }
  }, [manager])

  const subscribe = useCallback(
    (listener: () => void) => manager.subscribe(listener),
    [manager],
  )
  const getSnapshot = useCallback((): WorkspacePresenceSnapshot => manager.getSnapshot(), [manager])
  const snapshot = useSyncExternalStore(subscribe, getSnapshot, getSnapshot)

  useEffect(() => {
    if (!workspaceId) {
      return
    }
    manager.enterWorkspace(workspaceId)
    return () => {
      manager.leaveWorkspace()
    }
  }, [manager, workspaceId])

  const setActiveDocument = useCallback(
    (documentId: string | null) => manager.setActiveDocument(documentId),
    [manager],
  )

  const recordUserActivity = useCallback(() => manager.recordUserActivity(), [manager])

  return {
    presenceManager: manager,
    ...snapshot,
    setActiveDocument,
    recordUserActivity,
  }
}
