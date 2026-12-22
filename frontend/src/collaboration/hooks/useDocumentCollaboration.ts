import { useCallback, useEffect, useRef, useState } from 'react'
import type { MonacoTextModelLike } from '../../crdt'
import { defaultReconnectionMonitor } from '../../offline'
import { useWebSocket, webSocketManager, type WebSocketClient } from '../../websocket'
import type { CollaborativeEditorLike } from '../CollaborationManager'
import type { DocumentDiagnosticsSnapshot } from '../CollaborationTypes'
import {
  YjsCollaborationManager,
  type YjsOpenDocumentMetadata,
} from '../YjsCollaborationManager'

/**
 * React hook integrating workspace file sessions, Phase 7 Yjs CRDT documents,
 * and Phase 9 WebSockets safely without triggering duplicate connections on re-renders.
 */
export function useDocumentCollaboration(
  workspaceId: string,
  options: {
    clientOverride?: WebSocketClient
    onDiagnosticsChange?: (snapshot: DocumentDiagnosticsSnapshot) => void
    isPresenceDocumentReady?: (fileId: string) => boolean
  } = {},
) {
  const wsClient = options.clientOverride ?? webSocketManager.getClient()
  const wsSnapshot = useWebSocket(wsClient)
  const managerRef = useRef<YjsCollaborationManager | null>(null)
  const onDiagnosticsRef = useRef(options.onDiagnosticsChange)
  const isPresenceReadyRef = useRef(options.isPresenceDocumentReady)
  const [activeDiagnostics, setActiveDiagnostics] =
    useState<DocumentDiagnosticsSnapshot | null>(null)
  const [connectivity, setConnectivity] = useState(() =>
    defaultReconnectionMonitor.getSnapshot(),
  )

  useEffect(() => {
    onDiagnosticsRef.current = options.onDiagnosticsChange
  }, [options.onDiagnosticsChange])

  useEffect(() => {
    isPresenceReadyRef.current = options.isPresenceDocumentReady
  }, [options.isPresenceDocumentReady])

  useEffect(() => {
    defaultReconnectionMonitor.start()
    return defaultReconnectionMonitor.subscribe((next) => {
      setConnectivity(next)
    })
  }, [])

  useEffect(() => {
    if (!workspaceId) {
      return
    }
    const manager = new YjsCollaborationManager(wsClient, {
      onDiagnosticsChange: (snap) => {
        onDiagnosticsRef.current?.(snap)
      },
      isPresenceDocumentReady: (fileId) =>
        isPresenceReadyRef.current ? isPresenceReadyRef.current(fileId) : true,
    })
    managerRef.current = manager
    const unsubscribe = manager.subscribeActiveDiagnostics((snap) => {
      setActiveDiagnostics(snap)
    })
    manager.startWorkspaceSession(workspaceId)

    return () => {
      unsubscribe()
      manager.dispose()
      managerRef.current = null
      setActiveDiagnostics(null)
    }
  }, [workspaceId, wsClient])

  const openDocument = useCallback(
    (fileId: string, fileMeta?: YjsOpenDocumentMetadata) => {
      if (!workspaceId || !managerRef.current) return null
      managerRef.current.openDocument(workspaceId, fileId, fileMeta)
      return null
    },
    [workspaceId],
  )

  const setActiveDocument = useCallback(
    (fileId: string | null) => {
      if (!workspaceId || !managerRef.current) return
      managerRef.current.setActiveDocument(workspaceId, fileId)
    },
    [workspaceId],
  )

  const bindMonacoModel = useCallback(
    (fileId: string, model: MonacoTextModelLike, editor?: CollaborativeEditorLike) => {
      if (!workspaceId || !managerRef.current) return null
      return managerRef.current.bindMonacoModel(workspaceId, fileId, model, editor)
    },
    [workspaceId],
  )

  const unbindMonacoModel = useCallback(
    (fileId: string) => {
      if (!workspaceId || !managerRef.current) return
      managerRef.current.unbindMonacoModel(workspaceId, fileId)
    },
    [workspaceId],
  )

  const closeDocument = useCallback(
    (fileId: string) => {
      if (!workspaceId || !managerRef.current) return
      managerRef.current.closeDocument(workspaceId, fileId)
    },
    [workspaceId],
  )

  const getVisibleText = useCallback(
    (fileId: string) => {
      if (!workspaceId || !managerRef.current) return null
      return managerRef.current.getVisibleText(workspaceId, fileId)
    },
    [workspaceId],
  )

  const getDiagnostics = useCallback(
    (fileId: string) => {
      if (!workspaceId || !managerRef.current) return null
      return managerRef.current.getDiagnostics(workspaceId, fileId)
    },
    [workspaceId],
  )

  const subscribeDocumentDiagnostics = useCallback(
    (fileId: string, listener: (snap: DocumentDiagnosticsSnapshot) => void) => {
      if (!workspaceId || !managerRef.current) return () => {}
      return managerRef.current.subscribeDocumentDiagnostics(workspaceId, fileId, listener)
    },
    [workspaceId],
  )

  const reconnect = useCallback(() => {
    if (managerRef.current) {
      void managerRef.current.retrySyncNow()
      return
    }
    wsClient.connect()
  }, [wsClient])

  const retrySyncNow = useCallback(async () => {
    if (managerRef.current) {
      await managerRef.current.retrySyncNow()
      return
    }
    wsClient.connect()
  }, [wsClient])

  const applyRestoredContent = useCallback(
    (fileId: string, restoredContent: string) => {
      if (!workspaceId || !managerRef.current) return
      managerRef.current.applyRestoredContent(workspaceId, fileId, restoredContent)
    },
    [workspaceId],
  )

  return {
    connectionState: wsSnapshot.connectionState,
    connectionError: wsSnapshot.lastError?.message ?? null,
    browserOnline: connectivity.browserOnline,
    backendReachable: connectivity.backendReachable,
    activeDiagnostics,
    openDocument,
    setActiveDocument,
    bindMonacoModel,
    unbindMonacoModel,
    closeDocument,
    getVisibleText,
    getDiagnostics,
    subscribeDocumentDiagnostics,
    applyRestoredContent,
    reconnect,
    retrySyncNow,
  }
}
