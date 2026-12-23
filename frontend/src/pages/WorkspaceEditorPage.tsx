import { useQueryClient } from '@tanstack/react-query'
import { AlertCircle, ArrowLeft, RefreshCw } from 'lucide-react'
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom'
import {
  useDocumentCollaboration,
  type CollaborativeEditorLike,
  type DocumentDiagnosticsSnapshot,
  type DocumentSyncStatus,
} from '../collaboration'
import { useWorkspaceChat } from '../chat/useWorkspaceChat'
import { WorkspaceChatPanel } from '../components/chat/WorkspaceChatPanel'
import { CollaboratorPanel } from '../components/collaboration/CollaboratorPanel'
import {
  CommandPaletteDialog,
  type IdeCommandAction,
} from '../components/editor/CommandPaletteDialog'
import { EditorTabs } from '../components/editor/EditorTabs'
import { EditorToolbar } from '../components/editor/EditorToolbar'
import { FileExplorer } from '../components/editor/FileExplorer'
import {
  CreateItemDialog,
  RenameItemDialog,
} from '../components/editor/FileDialogs'
import {
  IdeBottomPanel,
  type IdeBottomTab,
} from '../components/editor/IdeBottomPanel'
import { IdeSettingsDialog } from '../components/editor/IdeSettingsDialog'
import type { IntegratedTerminalHandle } from '../components/editor/IntegratedTerminal'
import {
  type CompiledSessionState,
  createEmptyCompiledSessionState,
  findTreeNodeByPath,
  listDirectoryChildren,
  normalizeWorkspacePath,
  parseCompilerDiagnostics,
  resolveFileInWorkspace,
  TERMINAL_HELP_LINES,
  tokenizeCommandArgs,
} from '../components/editor/terminalCommandEngine'
import {
  MonacoEditorPanel,
  type MonacoControllerHandle,
} from '../components/editor/MonacoEditorPanel'
import { RevisionHistoryPanel } from '../components/editor/RevisionHistoryPanel'
import { RevisionPreviewAndDiff } from '../components/editor/RevisionPreviewAndDiff'
import { SaveAsDialog } from '../components/editor/SaveAsDialog'
import { Button } from '../components/ui/Button'
import { Card } from '../components/ui/Card'
import { ConfirmDialog } from '../components/ui/ConfirmDialog'
import { ShareWorkspaceDialog } from '../components/workspace/ShareWorkspaceDialog'
import type { MonacoTextModelLike } from '../crdt'
import { defaultOfflineCoordinator, defaultReconnectionMonitor } from '../offline'
import { usePresence } from '../presence'
import { useRealtimeSharingSync } from '../hooks/useSharing'
import {
  fileQueryKeys,
  useCreateFileMutation,
  useCreateFolderMutation,
  useDeleteItemMutation,
  useDuplicateItemMutation,
  useImportFilesMutation,
  useMoveItemMutation,
  useRenameItemMutation,
  useWorkspaceFileTreeQuery,
} from '../hooks/useWorkspaceFiles'
import { useWorkspaceQuery, workspaceKeys } from '../hooks/useWorkspaces'
import { ApiClientError } from '../services/apiClient'
import { fileService } from '../services/fileService'
import { executionService } from '../services/executionService'
import { revisionService } from '../services/revisionService'
import { useAuthStore } from '../store/authStore'
import { useEditorStore } from '../store/editorStore'
import { useSettingsStore } from '../store/settingsStore'
import { notifyWarning } from '../utils/toast'
import type {
  ConnectionStatus,
  CrdtSyncStatus,
  ImportFileEntryPayload,
  OpenEditorTab,
  WorkspaceFileItem,
  WorkspaceFileTreeNode,
  WorkspaceFileType,
} from '../types/editor'
import {
  isTerminalExecutionStatus,
  type EditorProblemItem,
  type ExecutionCapabilities,
  type ExecutionHistoryItem,
  type ExecutionResult,
  type ExecutionStreamEvent,
} from '../types/execution'
import type {
  RevisionDetail,
  RevisionDiff,
  RevisionSummary,
} from '../types/revision'
import type { WorkspaceDetail } from '../types/workspace'
import { webSocketManager, type ConnectionState } from '../websocket'

const SAVE_DEBOUNCE_MS = 1400
const IDE_LAYOUT_STORAGE_KEY = 'sync_engine_ide_layout_v1'
const WORKSPACE_EXEC_KEY = '__workspace__'

interface IdeLayoutPreferences {
  explorerWidth: number
  explorerCollapsed: boolean
  terminalHeight: number
}

function loadIdeLayoutPreferences(): IdeLayoutPreferences {
  try {
    const raw = window.localStorage.getItem(IDE_LAYOUT_STORAGE_KEY)
    if (raw) {
      const parsed = JSON.parse(raw) as Partial<IdeLayoutPreferences>
      return {
        explorerWidth:
          typeof parsed.explorerWidth === 'number'
            ? Math.max(200, Math.min(480, parsed.explorerWidth))
            : 264,
        explorerCollapsed: Boolean(parsed.explorerCollapsed),
        terminalHeight:
          typeof parsed.terminalHeight === 'number'
            ? Math.max(150, Math.min(540, parsed.terminalHeight))
            : 240,
      }
    }
  } catch {
    // Ignore unavailable localStorage
  }
  return { explorerWidth: 264, explorerCollapsed: false, terminalHeight: 240 }
}

interface CreateModalState {
  itemType: WorkspaceFileType
  parentId: string | null
  parentPath: string | null
}

interface FileExecutionState {
  selectedLanguage: string | null
  bottomTab: IdeBottomTab
  stdin: string
  result: ExecutionResult | null
  errorMessage: string | null
}

const DEFAULT_FILE_EXECUTION_STATE: FileExecutionState = {
  selectedLanguage: null,
  bottomTab: 'terminal',
  stdin: '',
  result: null,
  errorMessage: null,
}

function mapConnectionState(state: ConnectionState): ConnectionStatus {
  switch (state) {
    case 'CONNECTED':
      return 'connected'
    case 'CONNECTING':
      return 'connecting'
    case 'RECONNECTING':
      return 'reconnecting'
    case 'FAILED':
      return 'error'
    default:
      return 'disconnected'
  }
}

function mapSyncStatus(status: DocumentSyncStatus): CrdtSyncStatus {
  switch (status) {
    case 'connecting':
      return 'loading'
    case 'offline':
      return 'offline'
    case 'reconnecting':
      return 'reconnecting'
    case 'synchronizing':
      return 'syncing'
    case 'synchronized':
      return 'synchronized'
    case 'recovery_required':
      return 'recovery_required'
    case 'error':
      return 'error'
    default:
      return 'loading'
  }
}

export function WorkspaceEditorPage() {
  const { workspaceId = '' } = useParams<{ workspaceId: string }>()
  const [searchParams] = useSearchParams()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const currentUser = useAuthStore((s) => s.user)
  const [revokedAccessReason, setRevokedAccessReason] = useState<
    'REMOVED' | 'DELETED' | null
  >(null)
  const [showShareDialog, setShowShareDialog] = useState(false)

  useRealtimeSharingSync({
    onWorkspaceAccessLost: (eventWorkspaceId, reason) => {
      if (eventWorkspaceId === workspaceId) {
        setRevokedAccessReason(reason)
      }
    },
    onWorkspaceRoleChanged: (eventWorkspaceId) => {
      if (eventWorkspaceId === workspaceId) {
        void queryClient.invalidateQueries({
          queryKey: workspaceKeys.detail(workspaceId),
        })
      }
    },
  })

  const {
    data: workspace,
    isLoading: isWorkspaceLoading,
    isError: isWorkspaceError,
    error: workspaceError,
  } = useWorkspaceQuery(workspaceId)

  const {
    data: fileTree = [],
    isLoading: isTreeLoading,
    isError: isTreeError,
    error: treeError,
    refetch: refetchTree,
  } = useWorkspaceFileTreeQuery(workspace ? workspaceId : '')

  const createFileMutation = useCreateFileMutation(workspaceId)
  const createFolderMutation = useCreateFolderMutation(workspaceId)
  const renameItemMutation = useRenameItemMutation(workspaceId)
  const deleteItemMutation = useDeleteItemMutation(workspaceId)
  const moveItemMutation = useMoveItemMutation(workspaceId)
  const duplicateItemMutation = useDuplicateItemMutation(workspaceId)
  const importFilesMutation = useImportFilesMutation(workspaceId)

  const tabs = useEditorStore((s) => s.tabs)
  const recentlyClosedTabs = useEditorStore((s) => s.recentlyClosedTabs)
  const activeFileId = useEditorStore((s) => s.activeFileId)

  const initialLayout = useMemo(() => loadIdeLayoutPreferences(), [])
  const [explorerWidth, setExplorerWidth] = useState(initialLayout.explorerWidth)
  const [explorerCollapsed, setExplorerCollapsed] = useState(initialLayout.explorerCollapsed)
  const [terminalHeight, setTerminalHeight] = useState(initialLayout.terminalHeight)
  const [terminalMaximized, setTerminalMaximized] = useState(false)
  const [revealedNodeId, setRevealedNodeId] = useState<string | null>(null)
  const [importProgressLabel, setImportProgressLabel] = useState<string | null>(null)
  const [paletteState, setPaletteState] = useState<{
    open: boolean
    mode: 'files' | 'commands'
  }>({ open: false, mode: 'files' })
  const [saveAsOpen, setSaveAsOpen] = useState(false)
  const [saveAsError, setSaveAsError] = useState<string | null>(null)
  const [saveAsPending, setSaveAsPending] = useState(false)
  const [ideSettingsOpen, setIdeSettingsOpen] = useState(false)
  const [confirmCloseAllDirty, setConfirmCloseAllDirty] = useState(false)
  const [monacoProblems, setMonacoProblems] = useState<EditorProblemItem[]>([])
  const [executionHistory, setExecutionHistory] = useState<ExecutionHistoryItem[]>([])

  const explorerSearchInputRef = useRef<HTMLInputElement | null>(null)
  const monacoControllerRef = useRef<MonacoControllerHandle | null>(null)
  const terminalRef = useRef<IntegratedTerminalHandle | null>(null)
  const [terminalCwd, setTerminalCwd] = useState('/')
  const compiledTargetsRef = useRef<CompiledSessionState>(
    createEmptyCompiledSessionState(),
  )
  const streamCursorsRef = useRef<
    Map<
      string,
      {
        stdoutPos: number
        stderrPos: number
        stompActive: boolean
        compileOutputShown: boolean
        errorMessageShown: boolean
        eofHintShown: boolean
        finishedBannerShown: boolean
      }
    >
  >(new Map())
  const stdinByFileIdRef = useRef<Map<string, string>>(new Map())
  const execFileMapRef = useRef<Map<string, string>>(new Map())

  const [createModal, setCreateModal] = useState<CreateModalState | null>(null)
  const [renameTarget, setRenameTarget] =
    useState<WorkspaceFileTreeNode | null>(null)
  const [deleteTarget, setDeleteTarget] =
    useState<WorkspaceFileTreeNode | null>(null)
  const [dirtyTabToClose, setDirtyTabToClose] = useState<OpenEditorTab | null>(
    null,
  )
  const [dialogError, setDialogError] = useState<string | null>(null)
  const [editorBannerError, setEditorBannerError] = useState<string | null>(
    null,
  )
  const [showDiagnostics, setShowDiagnostics] = useState(false)
  const [historyOpen, setHistoryOpen] = useState(
    () => searchParams.get('panel') === 'revisions',
  )
  const handledQueryFileRef = useRef<string | null>(null)
  const [chatOpen, setChatOpen] = useState(
    () => searchParams.get('panel') === 'chat',
  )
  const [chatNearBottom, setChatNearBottom] = useState(true)
  const [revisions, setRevisions] = useState<RevisionSummary[]>([])
  const [revisionTotal, setRevisionTotal] = useState(0)
  const [revisionPage, setRevisionPage] = useState(0)
  const [revisionHasNext, setRevisionHasNext] = useState(false)
  const [isHistoryLoading, setIsHistoryLoading] = useState(false)
  const [isHistoryLoadingMore, setIsHistoryLoadingMore] = useState(false)
  const [historyError, setHistoryError] = useState<string | null>(null)
  const [historyUnauthorized, setHistoryUnauthorized] = useState(false)
  const [isCreatingCheckpoint, setIsCreatingCheckpoint] = useState(false)
  const [previewDetail, setPreviewDetail] = useState<RevisionDetail | null>(null)
  const [diffResult, setDiffResult] = useState<RevisionDiff | null>(null)
  const [isInspectLoading, setIsInspectLoading] = useState(false)
  const [inspectError, setInspectError] = useState<string | null>(null)
  const [compareBaseId, setCompareBaseId] = useState<string | null>(null)
  const [compareTargetId, setCompareTargetId] = useState<string | null>(null)
  const [restoreCandidate, setRestoreCandidate] = useState<{
    id: string
    revisionNumber: number
  } | null>(null)
  const [isRestoringRevision, setIsRestoringRevision] = useState(false)
  const [restoreError, setRestoreError] = useState<string | null>(null)
  const [executionCapabilities, setExecutionCapabilities] =
    useState<ExecutionCapabilities | null>(null)
  const [isLoadingCapabilities, setIsLoadingCapabilities] = useState(false)
  const [executionPanelOpen, setExecutionPanelOpen] = useState(false)
  const [executionByFileId, setExecutionByFileId] = useState<
    Record<string, FileExecutionState>
  >({})
  const submittingExecKeysRef = useRef<Set<string>>(new Set())
  const [submittingExecKey, setSubmittingExecKey] = useState<string | null>(null)
  const [cachedContextFallback, setCachedContextFallback] = useState<{
    workspace: WorkspaceDetail
    fileTree: WorkspaceFileTreeNode[]
  } | null>(null)

  const effectiveWorkspace = workspace ?? cachedContextFallback?.workspace ?? null
  const effectiveWorkspaceId = effectiveWorkspace?.id ?? ''
  const effectiveFileTree =
    workspace && !isTreeError ? fileTree : (cachedContextFallback?.fileTree ?? fileTree)
  const canModerateChat = useMemo(() => {
    if (!effectiveWorkspace || !currentUser?.id) return false
    const role = effectiveWorkspace.members.find((m) => m.userId === currentUser.id)?.role
    return role === 'OWNER' || role === 'ADMIN'
  }, [effectiveWorkspace, currentUser?.id])

  const currentMemberRole = effectiveWorkspace?.currentUserRole ?? null
  const isViewerReadOnly = currentMemberRole === 'VIEWER'
  const canShareWorkspace =
    currentMemberRole === 'OWNER' || currentMemberRole === 'ADMIN'

  const chat = useWorkspaceChat({
    workspaceId: effectiveWorkspaceId,
    currentUserId: currentUser?.id ?? null,
    currentUsername: currentUser?.username ?? null,
    chatOpen,
    isNearBottom: chatNearBottom,
  })

  const saveTimersRef = useRef<Map<string, ReturnType<typeof setTimeout>>>(
    new Map(),
  )
  const execPollTimersRef = useRef<Map<string, ReturnType<typeof setInterval>>>(
    new Map(),
  )
  const collabGetVisibleTextRef = useRef<((fileId: string) => string | null) | null>(
    null,
  )
  const recoveredTabsOnMountRef = useRef<string | null>(null)

  const clearSaveTimer = useCallback((fileId: string) => {
    const timer = saveTimersRef.current.get(fileId)
    if (timer) {
      clearTimeout(timer)
      saveTimersRef.current.delete(fileId)
    }
  }, [])

  const saveConvergedDocument = useCallback(
    async (fileId: string, triggerFormatOnSave = false) => {
      if (isViewerReadOnly) {
        return
      }
      if (triggerFormatOnSave && useSettingsStore.getState().editor.formatOnSave) {
        monacoControllerRef.current?.formatDocument()
      }
      const visibleText = collabGetVisibleTextRef.current?.(fileId)
      if (visibleText === null || visibleText === undefined) {
        return
      }
      clearSaveTimer(fileId)

      const store = useEditorStore.getState()
      store.setTabSaveState(fileId, 'saving', null)
      try {
        const saved = await fileService.saveFileContent(workspaceId, fileId, {
          content: visibleText,
        })
        store.markTabSaved(fileId, saved.revision)
        setEditorBannerError(null)
      } catch (err) {
        const message =
          err instanceof Error ? err.message : 'Failed to save file content.'
        store.setTabSaveState(fileId, 'error', message)
        setEditorBannerError(message)
      }
    },
    [clearSaveTimer, isViewerReadOnly, workspaceId],
  )

  const scheduleDebouncedSave = useCallback(
    (fileId: string) => {
      clearSaveTimer(fileId)
      const { autoSaveEnabled, autoSaveDelayMs } = useSettingsStore.getState().editor
      if (!autoSaveEnabled) {
        return
      }
      const effectiveDelay =
        Number.isFinite(autoSaveDelayMs) && autoSaveDelayMs >= 500
          ? autoSaveDelayMs
          : SAVE_DEBOUNCE_MS
      saveTimersRef.current.set(
        fileId,
        setTimeout(() => {
          saveTimersRef.current.delete(fileId)
          void saveConvergedDocument(fileId)
        }, effectiveDelay),
      )
    },
    [clearSaveTimer, saveConvergedDocument],
  )

  const handleDiagnosticsChange = useCallback(
    (snapshot: DocumentDiagnosticsSnapshot) => {
      const store = useEditorStore.getState()
      store.setTabPendingUpdates(snapshot.fileId, snapshot.pendingAckCount)
      store.setTabSyncStatus(
        snapshot.fileId,
        mapSyncStatus(snapshot.syncStatus),
        snapshot.lastServerSequence,
      )
      if (snapshot.localStorageError) {
        setEditorBannerError(snapshot.localStorageError)
      }
      if (snapshot.syncStatus === 'recovery_required') {
        const msg =
          snapshot.lastError ??
          'Local offline document storage is corrupted and requires recovery.'
        store.setTabSaveState(snapshot.fileId, 'error', msg)
        setEditorBannerError(msg)
      } else if (snapshot.syncStatus === 'error') {
        const failureMsg =
          snapshot.lastError ?? 'Failed to persist changes to MongoDB.'
        store.setTabSaveState(snapshot.fileId, 'error', failureMsg)
        setEditorBannerError(failureMsg)
      } else if (snapshot.pendingAckCount > 0 || snapshot.syncStatus === 'offline') {
        store.setTabSaveState(snapshot.fileId, 'unsaved', null)
      } else if (
        snapshot.syncStatus === 'synchronized' &&
        snapshot.appliedOperationCount > 0 &&
        defaultReconnectionMonitor.getSnapshot().backendReachable
      ) {
        if (!snapshot.localStorageError) {
          setEditorBannerError(null)
        }
        const existingTab = store.tabs.find((t) => t.fileId === snapshot.fileId)
        if (existingTab?.isDirty || existingTab?.saveStatus === 'unsaved') {
          scheduleDebouncedSave(snapshot.fileId)
        }
      } else if (snapshot.syncStatus === 'synchronized' && !snapshot.localStorageError) {
        setEditorBannerError(null)
      }
    },
    [scheduleDebouncedSave],
  )

  const presenceManagerRef = useRef<{
    isDocumentViewRegistered: (fileId: string) => boolean
  } | null>(null)

  const collab = useDocumentCollaboration(
    effectiveWorkspace ? effectiveWorkspace.id : '',
    {
      onDiagnosticsChange: handleDiagnosticsChange,
      isPresenceDocumentReady: (fileId) =>
        presenceManagerRef.current
          ? presenceManagerRef.current.isDocumentViewRegistered(fileId)
          : true,
    },
  )
  const presence = usePresence(workspace ? workspace.id : '')
  presenceManagerRef.current = presence.presenceManager
  const {
    bindMonacoModel: collabBindMonacoModel,
    getVisibleText: collabGetVisibleText,
    openDocument: collabOpenDocument,
  } = collab
  const { setActiveDocument: setPresenceActiveDocument, recordUserActivity } = presence

  useEffect(() => {
    collabGetVisibleTextRef.current = collabGetVisibleText
  }, [collabGetVisibleText])

  useEffect(() => {
    setPresenceActiveDocument(activeFileId)
  }, [setPresenceActiveDocument, activeFileId, effectiveWorkspace?.id])

  const openFileRef = useRef<((node: WorkspaceFileTreeNode) => Promise<void>) | null>(
    null,
  )

  useEffect(() => {
    const requestedFileId = searchParams.get('fileId')
    if (!requestedFileId || !effectiveWorkspace?.id || effectiveFileTree.length === 0) {
      return
    }
    const targetKey = `${effectiveWorkspace.id}:${requestedFileId}`
    if (handledQueryFileRef.current === targetKey) {
      return
    }
    const findNodeById = (
      nodes: WorkspaceFileTreeNode[],
      targetId: string,
    ): WorkspaceFileTreeNode | null => {
      for (const n of nodes) {
        if (n.id === targetId && n.type === 'FILE') return n
        if (n.children && n.children.length > 0) {
          const found = findNodeById(n.children, targetId)
          if (found) return found
        }
      }
      return null
    }
    const targetNode = findNodeById(effectiveFileTree, requestedFileId)
    if (!targetNode) return
    handledQueryFileRef.current = targetKey
    if (searchParams.get('panel') === 'revisions') {
      setHistoryOpen(true)
    } else if (searchParams.get('panel') === 'chat') {
      setChatOpen(true)
    }
    void Promise.resolve().then(() => openFileRef.current?.(targetNode))
  }, [effectiveWorkspace?.id, effectiveFileTree, searchParams])

  useEffect(() => {
    if (
      currentUser?.id &&
      workspace &&
      !isWorkspaceError &&
      !isTreeError &&
      defaultOfflineCoordinator.isStorageAvailable()
    ) {
      void defaultOfflineCoordinator.cacheWorkspaceContext(
        currentUser.id,
        workspace,
        fileTree,
      )
    }
  }, [currentUser?.id, workspace, fileTree, isWorkspaceError, isTreeError])

  useEffect(() => {
    if (!currentUser?.id || !workspaceId) return
    if (!isWorkspaceError && !isTreeError) return
    const errObj = workspaceError ?? treeError
    const apiErr = errObj instanceof ApiClientError ? errObj : null
    if (apiErr && [400, 401, 403, 404].includes(apiErr.status)) {
      return
    }
    let cancelled = false
    void defaultOfflineCoordinator
      .loadCachedWorkspaceContext(currentUser.id, workspaceId)
      .then((cached) => {
        if (!cancelled && cached) {
          setCachedContextFallback({
            workspace: cached.workspace,
            fileTree: cached.fileTree,
          })
        }
      })
    return () => {
      cancelled = true
    }
  }, [currentUser?.id, workspaceId, isWorkspaceError, isTreeError, workspaceError, treeError])

  useEffect(() => {
    if (!currentUser?.id || !effectiveWorkspace?.id) return
    if (!defaultOfflineCoordinator.isStorageAvailable()) return
    if (recoveredTabsOnMountRef.current === effectiveWorkspace.id) return
    recoveredTabsOnMountRef.current = effectiveWorkspace.id

    let cancelled = false
    const isOfflineStartup =
      Boolean(isWorkspaceError) || !defaultReconnectionMonitor.getSnapshot().backendReachable

    void defaultOfflineCoordinator
      .listCachedDocumentsForWorkspace(currentUser.id, effectiveWorkspace.id)
      .then(async (cachedDocs) => {
        if (cancelled || cachedDocs.length === 0) return
        for (const cachedDoc of cachedDocs) {
          const recovered = await defaultOfflineCoordinator.recoverDocument(
            currentUser.id,
            effectiveWorkspace.id,
            cachedDoc.fileId,
          )
          if (cancelled) return
          const hasPending = recovered.pendingOperations.length > 0
          const isMostRecentOffline = isOfflineStartup && cachedDoc.fileId === cachedDocs[0].fileId
          if (!hasPending && !isMostRecentOffline && recovered.status !== 'CORRUPTED') {
            continue
          }
          const syntheticFile: WorkspaceFileItem = {
            id: cachedDoc.fileId,
            workspaceId: effectiveWorkspace.id,
            parentId: null,
            name: cachedDoc.name,
            path: cachedDoc.path,
            type: 'FILE',
            language: cachedDoc.language,
            content: null,
            revision: cachedDoc.fileRevision,
            createdBy: currentUser.id,
            lastModifiedBy: currentUser.id,
            createdAt: cachedDoc.localUpdatedAt,
            updatedAt: cachedDoc.localUpdatedAt,
          }
          useEditorStore.getState().openFileTab(syntheticFile)
          collabOpenDocument(cachedDoc.fileId, {
            name: cachedDoc.name,
            path: cachedDoc.path,
            language: cachedDoc.language,
            revision: cachedDoc.fileRevision,
            readOnly: isViewerReadOnly,
          })
        }
      })

    return () => {
      cancelled = true
    }
  }, [currentUser?.id, effectiveWorkspace?.id, isWorkspaceError, collabOpenDocument, isViewerReadOnly])

  const toolbarCollaborators = useMemo(
    () =>
      presence.collaborators.map((c) => ({
        userId: c.userId,
        username: c.displayName,
        joinedAt: c.lastActivityAt,
      })),
    [presence.collaborators],
  )

  const activeTab = useMemo(
    () => tabs.find((tab) => tab.fileId === activeFileId) ?? null,
    [tabs, activeFileId],
  )

  const dirtyFileIds = useMemo(
    () =>
      new Set(
        tabs
          .filter((t) => t.isDirty || t.unacknowledgedCount > 0)
          .map((t) => t.fileId),
      ),
    [tabs],
  )

  useEffect(() => {
    if (!workspaceId) return
    useEditorStore.getState().initWorkspace(workspaceId)
    setTerminalCwd('/')
    compiledTargetsRef.current = createEmptyCompiledSessionState()
    return () => {
      useEditorStore.getState().resetWorkspace()
    }
  }, [workspaceId])

  useEffect(() => {
    document.title = 'Sync Engine'
  }, [])

  useEffect(() => {
    const timers = saveTimersRef.current
    const pollTimers = execPollTimersRef.current
    return () => {
      timers.forEach((timer) => clearTimeout(timer))
      timers.clear()
      pollTimers.forEach((timer) => clearInterval(timer))
      pollTimers.clear()
    }
  }, [])

  useEffect(() => {
    const hasUnsaved = tabs.some(
      (t) => t.isDirty || t.unacknowledgedCount > 0,
    )
    if (!hasUnsaved) return

    const handleBeforeUnload = (e: BeforeUnloadEvent) => {
      e.preventDefault()
      e.returnValue = ''
    }
    window.addEventListener('beforeunload', handleBeforeUnload)
    return () => window.removeEventListener('beforeunload', handleBeforeUnload)
  }, [tabs])

  useEffect(() => {
    try {
      window.localStorage.setItem(
        IDE_LAYOUT_STORAGE_KEY,
        JSON.stringify({ explorerWidth, explorerCollapsed, terminalHeight }),
      )
    } catch {
      // Ignore storage failures in restricted contexts
    }
  }, [explorerWidth, explorerCollapsed, terminalHeight])

  const loadExecutionHistory = useCallback(async () => {
    if (!effectiveWorkspaceId) return
    try {
      const list = await executionService.getHistory(effectiveWorkspaceId)
      setExecutionHistory(list)
    } catch {
      // Non-critical history fetch
    }
  }, [effectiveWorkspaceId])

  useEffect(() => {
    if (!effectiveWorkspaceId) return
    const client = webSocketManager.getClient()

    const unsubEvents = client.subscribeTopic(
      `/topic/workspaces/${effectiveWorkspaceId}/events`,
      (body: string) => {
        try {
          const ev = JSON.parse(body) as {
            eventType?: string
            fileId?: string
            name?: string
            path?: string
            language?: string | null
            affectedIds?: string[]
          }
          if (!ev.eventType) return
          if (
            ev.eventType === 'FILE_CREATED' ||
            ev.eventType === 'FOLDER_CREATED' ||
            ev.eventType === 'TREE_IMPORTED' ||
            ev.eventType === 'ITEM_RENAMED' ||
            ev.eventType === 'ITEM_MOVED' ||
            ev.eventType === 'ITEM_DELETED'
          ) {
            void queryClient.invalidateQueries({
              queryKey: fileQueryKeys.tree(effectiveWorkspaceId),
            })
          }
          if (
            (ev.eventType === 'ITEM_RENAMED' || ev.eventType === 'ITEM_MOVED') &&
            ev.fileId &&
            ev.name &&
            ev.path
          ) {
            useEditorStore
              .getState()
              .updateTabMetadata(ev.fileId, ev.name, ev.path, ev.language ?? null)
          }
          if (ev.eventType === 'ITEM_DELETED' && Array.isArray(ev.affectedIds)) {
            for (const id of ev.affectedIds) {
              clearSaveTimer(id)
              const pollTimer = execPollTimersRef.current.get(id)
              if (pollTimer) {
                clearInterval(pollTimer)
                execPollTimersRef.current.delete(id)
              }
              collab.closeDocument(id)
            }
            useEditorStore.getState().closeTabsByIds(ev.affectedIds)
          }
          if (
            ev.eventType === 'EXECUTION_STARTED' ||
            ev.eventType === 'EXECUTION_FINISHED'
          ) {
            void loadExecutionHistory()
          }
        } catch {
          // Ignore malformed workspace event
        }
      },
    )

    const unsubExec = client.subscribeTopic('/user/queue/executions', (body: string) => {
      try {
        const ev = JSON.parse(body) as ExecutionStreamEvent
        if (!ev.executionId) return
        const targetFileId = ev.fileId ?? execFileMapRef.current.get(ev.executionId)
        if (!targetFileId) return

        let cursor = streamCursorsRef.current.get(ev.executionId)
        if (!cursor) {
          cursor = {
            stdoutPos: 0,
            stderrPos: 0,
            stompActive: false,
            compileOutputShown: false,
            errorMessageShown: false,
            eofHintShown: false,
            finishedBannerShown: false,
          }
          streamCursorsRef.current.set(ev.executionId, cursor)
        }

        if (ev.type === 'STDOUT' && ev.chunk) {
          cursor.stompActive = true
          // Avoid duplicate output if polling already rendered part or all of stdout before STOMP delivered it
          const unseen = ev.chunk.length > cursor.stdoutPos ? ev.chunk.slice(cursor.stdoutPos) : ''
          if (unseen) {
            cursor.stdoutPos = Math.max(cursor.stdoutPos, ev.chunk.length)
            terminalRef.current?.writeStdout(unseen)
          }
        } else if (ev.type === 'STDERR' && ev.chunk) {
          cursor.stompActive = true
          const unseen = ev.chunk.length > cursor.stderrPos ? ev.chunk.slice(cursor.stderrPos) : ''
          if (unseen) {
            cursor.stderrPos = Math.max(cursor.stderrPos, ev.chunk.length)
            terminalRef.current?.writeStderr(unseen)
            if (
              !cursor.eofHintShown &&
              (ev.chunk.includes('NoSuchElementException') || ev.chunk.includes('EOFError'))
            ) {
              cursor.eofHintShown = true
              terminalRef.current?.writeln(
                '\r\n\x1b[33m[Hint] Program read past available pre-supplied stdin (EOF). Enter all required input lines in "Pre-supplied Input (stdin)" above before clicking Run.\x1b[0m',
              )
            }
          }
        } else if (ev.type === 'COMPLETE') {
          if (!cursor.finishedBannerShown) {
            cursor.finishedBannerShown = true
            const codeText = ev.exitCode !== null ? `exit code ${ev.exitCode}` : ev.status
            terminalRef.current?.writeln(
              `\r\n\x1b[90mProcess finished with ${codeText} (${ev.executionTimeMs} ms)\x1b[0m`,
            )
            terminalRef.current?.writePrompt()
          }
          void loadExecutionHistory()
        }
      } catch {
        // Ignore malformed execution stream frame
      }
    })

    return () => {
      unsubEvents()
      unsubExec()
    }
  }, [effectiveWorkspaceId, queryClient, clearSaveTimer, collab, loadExecutionHistory])

  const handleOpenFile = async (node: WorkspaceFileTreeNode) => {
    if (node.type !== 'FILE') return
    resetHistoryInspection()

    const existing = useEditorStore
      .getState()
      .tabs.find((tab) => tab.fileId === node.id)
    if (existing) {
      useEditorStore.getState().setActiveFile(node.id)
      collab.setActiveDocument(node.id)
      return
    }

    setEditorBannerError(null)
    try {
      const file = await fileService.getFile(workspaceId, node.id)
      useEditorStore.getState().openFileTab(file)
      collab.openDocument(file.id, {
        name: file.name,
        path: file.path,
        language: file.language,
        revision: file.revision,
        readOnly: isViewerReadOnly,
      })
    } catch (err) {
      const apiErr = err instanceof ApiClientError ? err : null
      if (currentUser?.id && (!apiErr || apiErr.status === 0)) {
        const recovered = await defaultOfflineCoordinator.recoverDocument(
          currentUser.id,
          workspaceId,
          node.id,
        )
        if (recovered.status === 'CORRUPTED') {
          setEditorBannerError(
            recovered.errorMessage ?? 'Offline cache for this file is corrupted.',
          )
          return
        }
        if (recovered.status === 'RECOVERED' && recovered.cachedDocument) {
          const doc = recovered.cachedDocument
          const cachedFile: WorkspaceFileItem = {
            id: doc.fileId,
            workspaceId,
            parentId: node.parentId,
            name: doc.name || node.name,
            path: doc.path || node.path,
            type: 'FILE',
            language: doc.language ?? node.language,
            content: null,
            revision: doc.fileRevision || node.revision,
            createdBy: currentUser.id,
            lastModifiedBy: currentUser.id,
            createdAt: doc.localUpdatedAt,
            updatedAt: doc.localUpdatedAt,
          }
          useEditorStore.getState().openFileTab(cachedFile)
          collab.openDocument(cachedFile.id, {
            name: cachedFile.name,
            path: cachedFile.path,
            language: cachedFile.language,
            revision: cachedFile.revision,
            readOnly: isViewerReadOnly,
          })
          return
        }
      }
      setEditorBannerError(
        err instanceof Error ? err.message : 'Failed to open file.',
      )
    }
  }

  useEffect(() => {
    openFileRef.current = handleOpenFile
  })

  const resetHistoryInspection = useCallback(() => {
    setPreviewDetail(null)
    setDiffResult(null)
    setInspectError(null)
    setCompareBaseId(null)
    setCompareTargetId(null)
    setRestoreCandidate(null)
    setRestoreError(null)
  }, [])

  const handleSelectTab = (fileId: string) => {
    resetHistoryInspection()
    useEditorStore.getState().setActiveFile(fileId)
    collab.setActiveDocument(fileId)
  }

  const handleCloseTabRequest = (tab: OpenEditorTab) => {
    if (tab.isDirty || tab.unacknowledgedCount > 0) {
      setDirtyTabToClose(tab)
      return
    }
    clearSaveTimer(tab.fileId)
    collab.closeDocument(tab.fileId)
    useEditorStore.getState().closeTab(tab.fileId)
  }

  const handleConfirmDiscardTab = () => {
    if (!dirtyTabToClose) return
    clearSaveTimer(dirtyTabToClose.fileId)
    collab.closeDocument(dirtyTabToClose.fileId)
    useEditorStore.getState().closeTab(dirtyTabToClose.fileId)
    setDirtyTabToClose(null)
  }

  const loadRevisionHistory = useCallback(
    async (fileId: string, pageToLoad = 0, append = false) => {
      if (!effectiveWorkspaceId || !fileId) return
      if (append) {
        setIsHistoryLoadingMore(true)
      } else {
        setIsHistoryLoading(true)
      }
      setHistoryError(null)
      setHistoryUnauthorized(false)
      try {
        const result = await revisionService.listRevisions(
          effectiveWorkspaceId,
          fileId,
          pageToLoad,
          20,
        )
        setRevisions((prev) =>
          append
            ? [
                ...prev,
                ...result.revisions.filter(
                  (next) => !prev.some((existing) => existing.id === next.id),
                ),
              ]
            : result.revisions,
        )
        setRevisionTotal(result.totalElements)
        setRevisionPage(result.page)
        setRevisionHasNext(result.hasNext)
      } catch (err) {
        const apiErr = err instanceof ApiClientError ? err : null
        if (apiErr?.status === 403 || apiErr?.status === 401) {
          setHistoryUnauthorized(true)
          setHistoryError(apiErr.message)
        } else {
          setHistoryError(
            err instanceof Error ? err.message : 'Failed to load revision history.',
          )
        }
      } finally {
        setIsHistoryLoading(false)
        setIsHistoryLoadingMore(false)
      }
    },
    [effectiveWorkspaceId],
  )

  const activeExecKey = activeTab?.fileId ?? WORKSPACE_EXEC_KEY
  const activeExecStateForBottom =
    executionByFileId[activeExecKey] ?? DEFAULT_FILE_EXECUTION_STATE
  const bottomHistoryVisible =
    executionPanelOpen && activeExecStateForBottom.bottomTab === 'history'

  useEffect(() => {
    if ((!historyOpen && !bottomHistoryVisible) || !activeFileId || !effectiveWorkspaceId) {
      return
    }
    let cancelled = false
    void Promise.resolve().then(async () => {
      if (cancelled) return
      await loadRevisionHistory(activeFileId, 0, false)
    })
    return () => {
      cancelled = true
    }
  }, [activeFileId, effectiveWorkspaceId, historyOpen, bottomHistoryVisible, loadRevisionHistory])

  const handleToggleHistory = () => {
    setHistoryOpen((prev) => {
      const next = !prev
      if (!next) {
        resetHistoryInspection()
      }
      return next
    })
  }

  const handleSelectPreview = async (rev: RevisionSummary) => {
    if (!effectiveWorkspace?.id || !activeFileId) return
    setDiffResult(null)
    setInspectError(null)
    setIsInspectLoading(true)
    try {
      const detail = await revisionService.getRevisionDetail(
        effectiveWorkspace.id,
        activeFileId,
        rev.id,
      )
      setPreviewDetail(detail)
    } catch (err) {
      setInspectError(
        err instanceof Error ? err.message : 'Unable to load revision preview.',
      )
    } finally {
      setIsInspectLoading(false)
    }
  }

  const handleComparePair = async (baseId: string, targetId: string) => {
    if (!effectiveWorkspace?.id || !activeFileId) return
    setPreviewDetail(null)
    setInspectError(null)
    setIsInspectLoading(true)
    try {
      const diff = await revisionService.compareRevisions(
        effectiveWorkspace.id,
        activeFileId,
        baseId,
        targetId,
      )
      setDiffResult(diff)
    } catch (err) {
      setInspectError(
        err instanceof Error ? err.message : 'Unable to compare selected revisions.',
      )
    } finally {
      setIsInspectLoading(false)
    }
  }

  const handleCreateCheckpoint = async (message: string) => {
    if (!effectiveWorkspace?.id || !activeFileId) return
    setIsCreatingCheckpoint(true)
    setHistoryError(null)
    try {
      await revisionService.createManualCheckpoint(
        effectiveWorkspace.id,
        activeFileId,
        message,
      )
      await loadRevisionHistory(activeFileId, 0, false)
    } catch (err) {
      setHistoryError(
        err instanceof Error ? err.message : 'Failed to create revision checkpoint.',
      )
    } finally {
      setIsCreatingCheckpoint(false)
    }
  }

  const handleConfirmRestore = async () => {
    if (!restoreCandidate || !effectiveWorkspace?.id || !activeFileId) return
    setIsRestoringRevision(true)
    setRestoreError(null)
    try {
      const result = await revisionService.restoreRevision(
        effectiveWorkspace.id,
        activeFileId,
        restoreCandidate.id,
      )
      collab.applyRestoredContent(activeFileId, result.content)
      useEditorStore
        .getState()
        .markTabSaved(activeFileId, result.updatedFileRevision, result.crdtSequence)
      setRestoreCandidate(null)
      setPreviewDetail(null)
      setDiffResult(null)
      setInspectError(null)
      setEditorBannerError(null)
      await loadRevisionHistory(activeFileId, 0, false)
    } catch (err) {
      setRestoreError(
        err instanceof Error ? err.message : 'Failed to restore revision.',
      )
    } finally {
      setIsRestoringRevision(false)
    }
  }

  const handleCreateSubmit = async (name: string) => {
    if (!createModal) return
    setDialogError(null)
    try {
      if (createModal.itemType === 'FILE') {
        const created = await createFileMutation.mutateAsync({
          name,
          parentId: createModal.parentId,
          content: '',
        })
        useEditorStore.getState().openFileTab(created)
        collab.openDocument(created.id, {
          name: created.name,
          path: created.path,
          language: created.language,
          revision: created.revision,
          readOnly: isViewerReadOnly,
        })
      } else {
        await createFolderMutation.mutateAsync({
          name,
          parentId: createModal.parentId,
        })
      }
      setCreateModal(null)
    } catch (err) {
      setDialogError(
        err instanceof Error ? err.message : 'Failed to create item.',
      )
    }
  }

  const handleRenameSubmit = async (newName: string) => {
    if (!renameTarget) return
    setDialogError(null)
    try {
      const updated = await renameItemMutation.mutateAsync({
        itemId: renameTarget.id,
        payload: { name: newName },
      })
      useEditorStore
        .getState()
        .updateTabMetadata(
          updated.id,
          updated.name,
          updated.path,
          updated.language,
        )
      setRenameTarget(null)
    } catch (err) {
      setDialogError(
        err instanceof Error ? err.message : 'Failed to rename item.',
      )
    }
  }

  const handleConfirmDelete = async () => {
    if (!deleteTarget) return
    setDialogError(null)
    try {
      await deleteItemMutation.mutateAsync(deleteTarget.id)
      const collectIds = (node: WorkspaceFileTreeNode): string[] => [
        node.id,
        ...node.children.flatMap(collectIds),
      ]
      const removedIds = collectIds(deleteTarget)
      for (const id of removedIds) {
        clearSaveTimer(id)
        const pollTimer = execPollTimersRef.current.get(id)
        if (pollTimer) {
          clearInterval(pollTimer)
          execPollTimersRef.current.delete(id)
        }
        collab.closeDocument(id)
      }
      useEditorStore.getState().closeTabsByIds(removedIds)
      setDeleteTarget(null)
    } catch (err) {
      setDialogError(
        err instanceof Error ? err.message : 'Failed to delete item.',
      )
    }
  }

  const loadExecutionCapabilities = useCallback(async (forceRefresh = false) => {
    setIsLoadingCapabilities(true)
    try {
      const caps = await executionService.getCapabilities(forceRefresh)
      setExecutionCapabilities(caps)
    } catch {
      setExecutionCapabilities({
        sandboxAvailable: false,
        sandboxStatus: 'PROVIDER_UNAVAILABLE',
        sandboxMessage: 'Code execution provider is unavailable.',
        interactiveStdinSupported: false,
        limits: {
          maxExecutionTimeMs: 10000,
          maxCompileTimeMs: 10000,
          maxSourceBytes: 102400,
          maxStdinBytes: 32768,
          maxOutputBytes: 1048576,
          maxMemoryMb: 512,
        },
        languages: [],
      })
    } finally {
      setIsLoadingCapabilities(false)
    }
  }, [])

  useEffect(() => {
    if (!effectiveWorkspaceId) return
    let cancelled = false
    void Promise.resolve().then(async () => {
      if (cancelled) return
      await loadExecutionCapabilities(false)
    })
    return () => {
      cancelled = true
    }
  }, [effectiveWorkspaceId, loadExecutionCapabilities])

  const updateFileExecutionState = useCallback(
    (
      fileId: string,
      updater: (prev: FileExecutionState) => FileExecutionState,
    ) => {
      setExecutionByFileId((prev) => ({
        ...prev,
        [fileId]: updater(prev[fileId] ?? DEFAULT_FILE_EXECUTION_STATE),
      }))
    },
    [],
  )

  const clearExecutionPolling = useCallback((fileId: string) => {
    const existing = execPollTimersRef.current.get(fileId)
    if (existing) {
      clearInterval(existing)
      execPollTimersRef.current.delete(fileId)
    }
  }, [])

  const bindModelCallback = useCallback(
    (
      fileId: string,
      model: MonacoTextModelLike,
      editor?: CollaborativeEditorLike,
    ) => collabBindMonacoModel(fileId, model, editor),
    [collabBindMonacoModel],
  )

  useEffect(() => {
    if (!revokedAccessReason) return
    const timer = setTimeout(() => {
      notifyWarning('You no longer have access to this workspace.')
      navigate('/shared', { replace: true })
    }, 2500)
    return () => clearTimeout(timer)
  }, [revokedAccessReason, navigate])

  const runCodeShortcutRef = useRef<() => void>(() => {})
  const cancelExecShortcutRef = useRef<() => void>(() => {})

  useEffect(() => {
    const handleKeyDown = (e: KeyboardEvent) => {
      const mod = e.ctrlKey || e.metaKey
      const key = e.key.toLowerCase()

      if (mod && e.shiftKey && key === 'p') {
        e.preventDefault()
        setPaletteState({ open: true, mode: 'commands' })
        return
      }
      if (mod && !e.shiftKey && key === 'p') {
        e.preventDefault()
        setPaletteState({ open: true, mode: 'files' })
        return
      }
      if (mod && e.shiftKey && key === 's') {
        if (activeFileId && !isViewerReadOnly) {
          e.preventDefault()
          setSaveAsError(null)
          setSaveAsOpen(true)
        }
        return
      }
      if (mod && !e.shiftKey && key === 's') {
        if (activeFileId) {
          e.preventDefault()
          void saveConvergedDocument(activeFileId, true)
        }
        return
      }
      if (mod && e.key === '`') {
        e.preventDefault()
        setExecutionPanelOpen((prev) => !prev)
        return
      }
      if (mod && !e.shiftKey && key === 'b') {
        e.preventDefault()
        setExplorerCollapsed((prev) => !prev)
        return
      }
      if (mod && e.shiftKey && key === 'e') {
        e.preventDefault()
        setExplorerCollapsed(false)
        setTimeout(() => explorerSearchInputRef.current?.focus(), 0)
        return
      }
      if (mod && e.key === ',') {
        e.preventDefault()
        setIdeSettingsOpen(true)
        return
      }
      if (e.key === 'F5' && e.shiftKey) {
        e.preventDefault()
        cancelExecShortcutRef.current()
        return
      }
      if (e.key === 'F5' && !e.shiftKey && activeTab) {
        e.preventDefault()
        runCodeShortcutRef.current()
      }
    }
    window.addEventListener('keydown', handleKeyDown)
    return () => window.removeEventListener('keydown', handleKeyDown)
  }, [activeFileId, activeTab, isViewerReadOnly, saveConvergedDocument])

  const activeCompileOutput =
    (executionByFileId[activeExecKey]?.result?.compileOutput ?? '')
  const activeStderrForProblems =
    (executionByFileId[activeExecKey]?.result?.stderr ?? '')
  const activeExecIdForProblems =
    (executionByFileId[activeExecKey]?.result?.executionId ?? '')

  const compiledProblemItems: EditorProblemItem[] = useMemo(() => {
    const extra: EditorProblemItem[] = []
    if ((activeCompileOutput || activeStderrForProblems) && activeExecIdForProblems) {
      extra.push(
        ...parseCompilerDiagnostics(
          activeCompileOutput,
          activeStderrForProblems,
          activeTab?.fileId ?? '',
          activeTab?.name ?? 'workspace',
          activeExecIdForProblems,
        ),
      )
    }
    return [...monacoProblems, ...extra]
  }, [
    monacoProblems,
    activeTab?.fileId,
    activeTab?.name,
    activeCompileOutput,
    activeStderrForProblems,
    activeExecIdForProblems,
  ])

  if (revokedAccessReason) {
    return (
      <div className="flex min-h-dvh items-center justify-center bg-canvas px-4">
        <Card className="w-full max-w-md space-y-4 border-red-500/40">
          <div className="flex items-center gap-2 text-red-300">
            <AlertCircle className="h-5 w-5 shrink-0" aria-hidden="true" />
            <h1 className="text-base font-semibold">
              You no longer have access to this workspace.
            </h1>
          </div>
          <p className="text-sm text-ink-muted">
            {revokedAccessReason === 'DELETED'
              ? 'This workspace was deleted by its owner. Redirecting to Shared with me...'
              : 'Your membership in this workspace was removed. Redirecting to Shared with me...'}
          </p>
          <Button
            variant="primary"
            onClick={() => navigate('/shared', { replace: true })}
          >
            Go to Shared with me
          </Button>
        </Card>
      </div>
    )
  }

  if (isWorkspaceLoading) {
    return (
      <div
        role="status"
        aria-live="polite"
        className="flex h-dvh flex-col bg-canvas text-ink"
      >
        <div className="h-12 animate-pulse border-b border-border bg-sidebar" />
        <div className="flex flex-1">
          <div className="w-64 animate-pulse border-r border-border bg-sidebar/60" />
          <div className="flex-1 animate-pulse bg-canvas" />
        </div>
        <span className="sr-only">Loading collaborative workspace editor...</span>
      </div>
    )
  }

  if (!effectiveWorkspace) {
    const apiError =
      workspaceError instanceof ApiClientError ? workspaceError : null
    const statusLabel =
      apiError?.status === 403
        ? 'Access Denied'
        : apiError?.status === 404
          ? 'Workspace Not Found'
          : apiError?.status === 400
            ? 'Invalid Workspace ID'
            : !collab.browserOnline || !collab.backendReachable
              ? 'Offline — Workspace Not Cached'
              : 'Unable to Open Editor'

    return (
      <div className="flex min-h-dvh items-center justify-center bg-canvas px-4">
        <Card className="w-full max-w-md space-y-4">
          <div className="flex items-center gap-2 text-red-300">
            <AlertCircle className="h-5 w-5 shrink-0" aria-hidden="true" />
            <h1 className="text-base font-semibold">{statusLabel}</h1>
          </div>
          <p className="text-sm text-ink-muted">
            {apiError?.message ??
              'You do not have permission to open this workspace editor.'}
          </p>
          <Link
            to="/dashboard"
            className="inline-flex min-h-9 items-center gap-2 rounded-md border border-border-strong bg-surface-elevated px-3.5 py-2 text-xs font-medium text-ink transition-colors hover:bg-border/60"
          >
            <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
            Back to Dashboard
          </Link>
        </Card>
      </div>
    )
  }

  const mappedConnectionStatus = mapConnectionState(collab.connectionState)
  const diagnostics = collab.activeDiagnostics
  const isOfflineMode = !collab.browserOnline || !collab.backendReachable

  const availableExecutionLanguages =
    executionCapabilities?.languages.filter((lang) => lang.available) ?? []
  const activeExecutionState = activeExecStateForBottom
  const selectedExecutionLanguage = activeExecutionState.selectedLanguage
    ? (availableExecutionLanguages.some(
        (l) => l.id === activeExecutionState.selectedLanguage,
      )
        ? activeExecutionState.selectedLanguage
        : '')
    : activeTab &&
        availableExecutionLanguages.some((l) => l.id === activeTab.language)
      ? activeTab.language
      : ''

  const submitSandboxExecution = async (params: {
    targetKey: string
    fileId: string | null
    fileName: string
    language: string
    sourceCode: string
    stdin?: string
    compileOnly?: boolean
    displayCommand?: string
    onFinished?: (result: ExecutionResult) => void
  }) => {
    if (!effectiveWorkspace) return
    const {
      targetKey,
      fileId,
      fileName,
      language,
      sourceCode,
      stdin,
      compileOnly = false,
      displayCommand,
      onFinished,
    } = params

    if (submittingExecKeysRef.current.has(targetKey)) {
      return
    }
    submittingExecKeysRef.current.add(targetKey)
    setSubmittingExecKey(targetKey)

    clearExecutionPolling(targetKey)
    setExecutionPanelOpen(true)
    updateFileExecutionState(targetKey, (prev) => ({
      ...prev,
      errorMessage: null,
      bottomTab: 'terminal',
    }))

    const effectiveStdin =
      stdin ??
      stdinByFileIdRef.current.get(targetKey) ??
      executionByFileId[targetKey]?.stdin ??
      ''

    terminalRef.current?.writeln(
      displayCommand
        ? `\x1b[90m$ ${displayCommand}\x1b[0m`
        : `\r\n\x1b[36msyncengine:${terminalCwd}$\x1b[0m run ${fileName} (${language})`,
    )
    if (!compileOnly && effectiveStdin.length > 0) {
      const normalizedStdin = effectiveStdin.replace(/\r\n/g, '\n')
      const previewLines = normalizedStdin.split('\n')
      if (normalizedStdin.endsWith('\n') && previewLines.length > 1) {
        previewLines.pop()
      }
      terminalRef.current?.writeln(
        `\x1b[90m[Pre-supplied stdin — ${previewLines.length} ${previewLines.length === 1 ? 'line' : 'lines'}]\x1b[0m`,
      )
      for (const line of previewLines) {
        terminalRef.current?.writeln(`\x1b[90m> ${line}\x1b[0m`)
      }
    }
    terminalRef.current?.focus()

    try {
      const submitted = await executionService.submitExecution({
        workspaceId: effectiveWorkspace.id,
        fileId,
        fileName,
        language,
        sourceCode,
        stdin: compileOnly ? '' : effectiveStdin,
        interactive: false,
        compileOnly,
      })

      execFileMapRef.current.set(submitted.executionId, targetKey)
      const cursor = {
        stdoutPos: 0,
        stderrPos: 0,
        stompActive: false,
        compileOutputShown: false,
        errorMessageShown: false,
        eofHintShown: false,
        finishedBannerShown: false,
      }
      streamCursorsRef.current.set(submitted.executionId, cursor)

      if (submitted.stdout) {
        cursor.stdoutPos = submitted.stdout.length
        terminalRef.current?.writeStdout(submitted.stdout)
      }
      if (submitted.compileOutput) {
        cursor.compileOutputShown = true
        terminalRef.current?.writeStderr(submitted.compileOutput + '\n')
      }
      if (submitted.stderr) {
        cursor.stderrPos = submitted.stderr.length
        terminalRef.current?.writeStderr(submitted.stderr)
        if (
          submitted.stderr.includes('NoSuchElementException') ||
          submitted.stderr.includes('EOFError')
        ) {
          cursor.eofHintShown = true
          terminalRef.current?.writeln(
            '\r\n\x1b[33m[Hint] Program read past available pre-supplied stdin (EOF). Enter all required input lines in "Pre-supplied Input (stdin)" above before clicking Run.\x1b[0m',
          )
        }
      }

      updateFileExecutionState(targetKey, (prev) => ({
        ...prev,
        result: submitted,
        errorMessage: null,
        bottomTab:
          submitted.status === 'COMPILATION_ERROR'
            ? 'problems'
            : 'terminal',
      }))

      if (isTerminalExecutionStatus(submitted.status)) {
        if (!cursor.finishedBannerShown) {
          cursor.finishedBannerShown = true
          terminalRef.current?.writeln(
            `\r\n\x1b[90m${compileOnly ? 'Compilation' : 'Process'} finished with exit code ${submitted.exitCode ?? submitted.status} (${submitted.executionTimeMs} ms)\x1b[0m`,
          )
          terminalRef.current?.writePrompt()
        }
        onFinished?.(submitted)
        void loadExecutionHistory()
      } else {
        const timer = setInterval(() => {
          void executionService
            .getExecutionResult(submitted.executionId)
            .then((latest) => {
              const cur = streamCursorsRef.current.get(submitted.executionId)
              if (cur) {
                if (latest.stdout && latest.stdout.length > cur.stdoutPos) {
                  const delta = latest.stdout.slice(cur.stdoutPos)
                  cur.stdoutPos = latest.stdout.length
                  terminalRef.current?.writeStdout(delta)
                }
                if (latest.stderr && latest.stderr.length > cur.stderrPos) {
                  const delta = latest.stderr.slice(cur.stderrPos)
                  cur.stderrPos = latest.stderr.length
                  terminalRef.current?.writeStderr(delta)
                  if (
                    !cur.eofHintShown &&
                    (latest.stderr.includes('NoSuchElementException') ||
                      latest.stderr.includes('EOFError'))
                  ) {
                    cur.eofHintShown = true
                    terminalRef.current?.writeln(
                      '\r\n\x1b[33m[Hint] Program read past available pre-supplied stdin (EOF). Enter all required input lines in "Pre-supplied Input (stdin)" above before clicking Run.\x1b[0m',
                    )
                  }
                }
                if (
                  latest.status === 'COMPILATION_ERROR' &&
                  latest.compileOutput &&
                  !cur.compileOutputShown
                ) {
                  cur.compileOutputShown = true
                  terminalRef.current?.writeStderr(`${latest.compileOutput}\n`)
                } else if (
                  latest.status === 'FAILED' &&
                  latest.errorMessage &&
                  !latest.stderr &&
                  !cur.errorMessageShown
                ) {
                  cur.errorMessageShown = true
                  terminalRef.current?.writeStderr(`${latest.errorMessage}\n`)
                }
              }

              const nextTab: IdeBottomTab =
                latest.status === 'COMPILATION_ERROR'
                  ? 'problems'
                  : 'terminal'

              updateFileExecutionState(targetKey, (prev) => ({
                ...prev,
                result: latest,
                bottomTab: isTerminalExecutionStatus(latest.status)
                  ? nextTab
                  : prev.bottomTab,
              }))

              if (isTerminalExecutionStatus(latest.status)) {
                if (cur && !cur.finishedBannerShown) {
                  cur.finishedBannerShown = true
                  terminalRef.current?.writeln(
                    `\r\n\x1b[90m${compileOnly ? 'Compilation' : 'Process'} finished with exit code ${latest.exitCode ?? latest.status} (${latest.executionTimeMs} ms)\x1b[0m`,
                  )
                  terminalRef.current?.writePrompt()
                }
                clearExecutionPolling(targetKey)
                onFinished?.(latest)
                void loadExecutionHistory()
              }
            })
            .catch((err) => {
              clearExecutionPolling(targetKey)
              updateFileExecutionState(targetKey, (prev) => ({
                ...prev,
                bottomTab: 'problems',
                errorMessage:
                  err instanceof Error
                    ? err.message
                    : 'Lost connection while monitoring execution status.',
              }))
              terminalRef.current?.writePrompt()
            })
        }, 150)
        execPollTimersRef.current.set(targetKey, timer)
      }
    } catch (err) {
      const msg =
        err instanceof Error ? err.message : 'Failed to submit code execution.'
      terminalRef.current?.writeStderr(`${msg}\r\n`)
      terminalRef.current?.writePrompt()
      updateFileExecutionState(targetKey, (prev) => ({
        ...prev,
        bottomTab: 'problems',
        errorMessage: msg,
      }))
    } finally {
      submittingExecKeysRef.current.delete(targetKey)
      setSubmittingExecKey((prev) => (prev === targetKey ? null : prev))
    }
  }

  const handleRunCode = async (overrideSource?: string) => {
    if (!activeTab || !effectiveWorkspace) return
    const targetFileId = activeTab.fileId
    const targetLanguage = selectedExecutionLanguage
    if (!targetLanguage) {
      setExecutionPanelOpen(true)
      updateFileExecutionState(targetFileId, (prev) => ({
        ...prev,
        bottomTab: 'problems',
        errorMessage: 'Select a verified executable language before running.',
      }))
      return
    }

    const liveSource = overrideSource ?? collab.getVisibleText(targetFileId) ?? ''
    if (!liveSource.trim()) {
      setExecutionPanelOpen(true)
      updateFileExecutionState(targetFileId, (prev) => ({
        ...prev,
        bottomTab: 'problems',
        errorMessage: 'Document is empty. Enter code before running.',
      }))
      return
    }

    await submitSandboxExecution({
      targetKey: targetFileId,
      fileId: targetFileId,
      fileName: activeTab.name,
      language: targetLanguage,
      sourceCode: liveSource,
      stdin:
        stdinByFileIdRef.current.get(targetFileId) ??
        activeExecutionState.stdin,
      compileOnly: false,
    })
  }

  const resolveFileSourceText = async (node: WorkspaceFileTreeNode): Promise<string | null> => {
    const visibleOpen = collab.getVisibleText(node.id)
    if (visibleOpen && visibleOpen.trim().length > 0) {
      return visibleOpen
    }
    const openTab = tabs.find((t) => t.fileId === node.id)
    if (openTab?.isDirty && visibleOpen !== null && visibleOpen !== undefined) {
      return visibleOpen
    }
    const fetched = await fileService.getFile(effectiveWorkspace.id, node.id)
    return fetched.content ?? ''
  }

  const handleSendTerminalStdin = async (input: string, eof = false) => {
    const activeResult = activeExecutionState.result
    if (activeResult && !isTerminalExecutionStatus(activeResult.status)) {
      if (!executionCapabilities?.interactiveStdinSupported) {
        terminalRef.current?.writeStderr(
          '\n[Pre-run stdin mode: enter standard input in Input (stdin) before clicking Run; interactive mid-run input is not supported.]\n',
        )
        return
      }
      try {
        await executionService.sendStdin(activeResult.executionId, input, eof)
      } catch (err) {
        terminalRef.current?.writeStderr(
          `\n[STDIN error: ${err instanceof Error ? err.message : 'failed to forward input'}]\n`,
        )
      }
      return
    }

    const rawTrimmed = input.trim()
    if (!rawTrimmed) {
      terminalRef.current?.writePrompt()
      return
    }

    const tokens = tokenizeCommandArgs(rawTrimmed)
    if (tokens.length === 0) {
      terminalRef.current?.writePrompt()
      return
    }

    const cmd = tokens[0].toLowerCase()
    const args = tokens.slice(1)

    if (cmd === 'cls' || cmd === 'clear') {
      terminalRef.current?.clear()
      return
    }

    if (cmd === 'exit') {
      setExecutionPanelOpen(false)
      return
    }

    if (cmd === 'pwd') {
      terminalRef.current?.writeln(terminalCwd)
      terminalRef.current?.writePrompt()
      return
    }

    if (cmd === 'echo') {
      terminalRef.current?.writeln(args.join(' '))
      terminalRef.current?.writePrompt()
      return
    }

    if (cmd === 'help') {
      for (const helpLine of TERMINAL_HELP_LINES) {
        terminalRef.current?.writeln(helpLine)
      }
      terminalRef.current?.writePrompt()
      return
    }

    if (cmd === 'cd') {
      const targetArg = args[0] ?? '/'
      const nextPath = normalizeWorkspacePath(terminalCwd, targetArg)
      const listing = listDirectoryChildren(effectiveFileTree, nextPath)
      if (!listing.found) {
        terminalRef.current?.writeStderr(`cd: ${targetArg}: No such directory in workspace\r\n`)
      } else if (!listing.isFolder) {
        terminalRef.current?.writeStderr(`cd: ${targetArg}: Not a directory\r\n`)
      } else {
        setTerminalCwd(nextPath)
      }
      setTimeout(() => terminalRef.current?.writePrompt(), 0)
      return
    }

    if (cmd === 'ls' || cmd === 'dir') {
      const dirArg = args[0]
      const targetPath = dirArg
        ? normalizeWorkspacePath(terminalCwd, dirArg)
        : terminalCwd
      const listing = listDirectoryChildren(effectiveFileTree, targetPath)
      if (!listing.found) {
        terminalRef.current?.writeStderr(`${cmd}: ${dirArg ?? targetPath}: No such directory or file\r\n`)
      } else if (!listing.isFolder) {
        terminalRef.current?.writeln(listing.children[0]?.name ?? targetPath)
      } else if (listing.children.length === 0) {
        terminalRef.current?.writeln('\x1b[90m(empty directory)\x1b[0m')
      } else {
        for (const entry of listing.children) {
          if (entry.type === 'FOLDER') {
            terminalRef.current?.writeln(`\x1b[36m<DIR>  ${entry.name}/\x1b[0m`)
          } else {
            terminalRef.current?.writeln(
              `       ${entry.name}  \x1b[90m(${entry.language ?? 'text'})\x1b[0m`,
            )
          }
        }
      }
      terminalRef.current?.writePrompt()
      return
    }

    if (cmd === 'mkdir') {
      if (isViewerReadOnly) {
        terminalRef.current?.writeStderr('mkdir: permission denied (read-only VIEWER role)\r\n')
        terminalRef.current?.writePrompt()
        return
      }
      const folderArg = args[0]
      if (!folderArg) {
        terminalRef.current?.writeStderr('Usage: mkdir <foldername>\r\n')
        terminalRef.current?.writePrompt()
        return
      }
      const normalized = normalizeWorkspacePath(terminalCwd, folderArg)
      const parentSlash = normalized.lastIndexOf('/')
      const parentPath = parentSlash <= 0 ? '/' : normalized.slice(0, parentSlash)
      const folderName = normalized.slice(parentSlash + 1)
      const parentNode = parentPath === '/' ? null : findTreeNodeByPath(effectiveFileTree, parentPath)
      if (parentPath !== '/' && (!parentNode || parentNode.type !== 'FOLDER')) {
        terminalRef.current?.writeStderr(`mkdir: parent folder "${parentPath}" does not exist\r\n`)
        terminalRef.current?.writePrompt()
        return
      }
      try {
        const created = await createFolderMutation.mutateAsync({
          name: folderName,
          parentId: parentNode?.id ?? null,
        })
        terminalRef.current?.writeln(`Created folder ${created.path}`)
      } catch (err) {
        terminalRef.current?.writeStderr(
          `mkdir: ${err instanceof Error ? err.message : 'failed to create folder'}\r\n`,
        )
      }
      terminalRef.current?.writePrompt()
      return
    }

    if (cmd === 'touch') {
      if (isViewerReadOnly) {
        terminalRef.current?.writeStderr('touch: permission denied (read-only VIEWER role)\r\n')
        terminalRef.current?.writePrompt()
        return
      }
      const fileArg = args[0]
      if (!fileArg) {
        terminalRef.current?.writeStderr('Usage: touch <filename>\r\n')
        terminalRef.current?.writePrompt()
        return
      }
      const normalized = normalizeWorkspacePath(terminalCwd, fileArg)
      const parentSlash = normalized.lastIndexOf('/')
      const parentPath = parentSlash <= 0 ? '/' : normalized.slice(0, parentSlash)
      const name = normalized.slice(parentSlash + 1)
      const parentNode = parentPath === '/' ? null : findTreeNodeByPath(effectiveFileTree, parentPath)
      if (parentPath !== '/' && (!parentNode || parentNode.type !== 'FOLDER')) {
        terminalRef.current?.writeStderr(`touch: parent folder "${parentPath}" does not exist\r\n`)
        terminalRef.current?.writePrompt()
        return
      }
      try {
        const created = await createFileMutation.mutateAsync({
          name,
          parentId: parentNode?.id ?? null,
          content: '',
        })
        terminalRef.current?.writeln(`Created file ${created.path}`)
      } catch (err) {
        terminalRef.current?.writeStderr(
          `touch: ${err instanceof Error ? err.message : 'failed to create file'}\r\n`,
        )
      }
      terminalRef.current?.writePrompt()
      return
    }

    if (cmd === 'run') {
      if (!activeTab) {
        terminalRef.current?.writeStderr(
          'No active file tab open. Open a file or run e.g. "python main.py" or "node main.js".\r\n',
        )
        terminalRef.current?.writePrompt()
        return
      }
      void handleRunCode()
      return
    }

    const ensureRuntimeAvailable = (langId: string, label: string): boolean => {
      if (!executionCapabilities?.sandboxAvailable) {
        terminalRef.current?.writeStderr(
          `${label} runtime unavailable: ${executionCapabilities?.sandboxMessage ?? 'Execution provider is unavailable.'}\r\n`,
        )
        terminalRef.current?.writePrompt()
        return false
      }
      const cap = executionCapabilities.languages.find((l) => l.id === langId)
      if (!cap?.available) {
        terminalRef.current?.writeStderr(
          `${label} runtime unavailable: ${cap?.unavailableReason ?? `${label} runtime is unavailable.`}\r\n`,
        )
        terminalRef.current?.writePrompt()
        return false
      }
      return true
    }

    if (cmd === 'node' || cmd === 'python' || cmd === 'python3') {
      const langId = cmd === 'node' ? 'javascript' : 'python'
      const langLabel = cmd === 'node' ? 'JavaScript (Node.js)' : 'Python'
      if (!ensureRuntimeAvailable(langId, langLabel)) return
      const targetArg = args[0]
      if (!targetArg) {
        terminalRef.current?.writeStderr(`Usage: ${cmd} <filename>\r\n`)
        terminalRef.current?.writePrompt()
        return
      }
      const exts = cmd === 'node' ? ['.js', '.mjs', '.cjs'] : ['.py']
      const fileNode = resolveFileInWorkspace(effectiveFileTree, terminalCwd, targetArg, exts)
      if (!fileNode) {
        terminalRef.current?.writeStderr(`${cmd}: '${targetArg}': No such file in workspace\r\n`)
        terminalRef.current?.writePrompt()
        return
      }
      try {
        const source = await resolveFileSourceText(fileNode)
        if (!source || !source.trim()) {
          terminalRef.current?.writeStderr(`${cmd}: '${fileNode.path}' is empty\r\n`)
          terminalRef.current?.writePrompt()
          return
        }
        await submitSandboxExecution({
          targetKey: activeTab?.fileId ?? fileNode.id ?? WORKSPACE_EXEC_KEY,
          fileId: fileNode.id,
          fileName: fileNode.name,
          language: langId,
          sourceCode: source,
          compileOnly: false,
          displayCommand: rawTrimmed,
        })
      } catch (err) {
        terminalRef.current?.writeStderr(
          `${cmd}: ${err instanceof Error ? err.message : 'failed to execute file'}\r\n`,
        )
        terminalRef.current?.writePrompt()
      }
      return
    }

    if (cmd === 'javac') {
      if (!ensureRuntimeAvailable('java', 'Java')) return
      const targetArg = args.find((a) => !a.startsWith('-'))
      if (!targetArg) {
        terminalRef.current?.writeStderr('Usage: javac <File.java>\r\n')
        terminalRef.current?.writePrompt()
        return
      }
      const fileNode = resolveFileInWorkspace(effectiveFileTree, terminalCwd, targetArg, ['.java'])
      if (!fileNode) {
        terminalRef.current?.writeStderr(`javac: file not found: ${targetArg}\r\n`)
        terminalRef.current?.writePrompt()
        return
      }
      try {
        const source = await resolveFileSourceText(fileNode)
        if (!source || !source.trim()) {
          terminalRef.current?.writeStderr(`javac: '${fileNode.path}' is empty\r\n`)
          terminalRef.current?.writePrompt()
          return
        }
        await submitSandboxExecution({
          targetKey: activeTab?.fileId ?? fileNode.id ?? WORKSPACE_EXEC_KEY,
          fileId: fileNode.id,
          fileName: fileNode.name,
          language: 'java',
          sourceCode: source,
          compileOnly: true,
          displayCommand: rawTrimmed,
          onFinished: (res) => {
            if (res.status === 'COMPLETED' && res.exitCode === 0) {
              const pubMatch = /\bpublic\s+(?:final\s+|abstract\s+)?class\s+([A-Za-z_][A-Za-z0-9_]*)/.exec(source)
              const anyMatch = /\bclass\s+([A-Za-z_][A-Za-z0-9_]*)/.exec(source)
              const className =
                pubMatch?.[1] ??
                anyMatch?.[1] ??
                fileNode.name.replace(/\.java$/i, '')
              const pkgMatch = /^\s*package\s+([A-Za-z_][A-Za-z0-9_.]*)\s*;/m.exec(source)
              const record = {
                fileId: fileNode.id,
                fileName: fileNode.name,
                filePath: fileNode.path,
                language: 'java' as const,
                outputName: className,
              }
              compiledTargetsRef.current.javaByClassName.set(className, record)
              if (pkgMatch?.[1]) {
                compiledTargetsRef.current.javaByClassName.set(
                  `${pkgMatch[1]}.${className}`,
                  record,
                )
              }
              terminalRef.current?.writeln(
                `\x1b[32mCompiled ${fileNode.name} cleanly. Run with: java ${className}\x1b[0m`,
              )
            }
          },
        })
      } catch (err) {
        terminalRef.current?.writeStderr(
          `javac: ${err instanceof Error ? err.message : 'compilation failed'}\r\n`,
        )
        terminalRef.current?.writePrompt()
      }
      return
    }

    if (cmd === 'java') {
      if (!ensureRuntimeAvailable('java', 'Java')) return
      const targetArg = args.find((a) => !a.startsWith('-'))
      if (!targetArg) {
        terminalRef.current?.writeStderr('Usage: java <ClassName>\r\n')
        terminalRef.current?.writePrompt()
        return
      }
      const simpleName = targetArg.includes('.')
        ? targetArg.slice(targetArg.lastIndexOf('.') + 1)
        : targetArg.replace(/\.class$/i, '')
      const compiledRecord =
        compiledTargetsRef.current.javaByClassName.get(targetArg) ??
        compiledTargetsRef.current.javaByClassName.get(simpleName)

      const fileNode = compiledRecord
        ? resolveFileInWorkspace(effectiveFileTree, '/', compiledRecord.filePath)
        : resolveFileInWorkspace(effectiveFileTree, terminalCwd, simpleName, ['.java'])

      if (!fileNode) {
        terminalRef.current?.writeStderr(
          `java: Could not find or load main class ${targetArg}. Compile or ensure ${simpleName}.java exists in workspace.\r\n`,
        )
        terminalRef.current?.writePrompt()
        return
      }
      try {
        const source = await resolveFileSourceText(fileNode)
        if (!source || !source.trim()) {
          terminalRef.current?.writeStderr(`java: '${fileNode.path}' is empty\r\n`)
          terminalRef.current?.writePrompt()
          return
        }
        await submitSandboxExecution({
          targetKey: activeTab?.fileId ?? fileNode.id ?? WORKSPACE_EXEC_KEY,
          fileId: fileNode.id,
          fileName: fileNode.name,
          language: 'java',
          sourceCode: source,
          compileOnly: false,
          displayCommand: rawTrimmed,
        })
      } catch (err) {
        terminalRef.current?.writeStderr(
          `java: ${err instanceof Error ? err.message : 'execution failed'}\r\n`,
        )
        terminalRef.current?.writePrompt()
      }
      return
    }

    if (cmd === 'g++') {
      if (!ensureRuntimeAvailable('cpp', 'C++ (g++)')) return
      let outputName = 'a.out'
      let sourceArg: string | null = null
      for (let i = 0; i < args.length; i++) {
        if (args[i] === '-o' && i + 1 < args.length) {
          outputName = args[i + 1]
          i += 1
        } else if (!args[i].startsWith('-') && !sourceArg) {
          sourceArg = args[i]
        }
      }
      if (!sourceArg) {
        terminalRef.current?.writeStderr('Usage: g++ <file.cpp|file.cc> [-o <output>]\r\n')
        terminalRef.current?.writePrompt()
        return
      }
      const fileNode = resolveFileInWorkspace(effectiveFileTree, terminalCwd, sourceArg, [
        '.cpp',
        '.cc',
        '.cxx',
      ])
      if (!fileNode) {
        terminalRef.current?.writeStderr(`g++: error: ${sourceArg}: No such file in workspace\r\n`)
        terminalRef.current?.writePrompt()
        return
      }
      try {
        const source = await resolveFileSourceText(fileNode)
        if (!source || !source.trim()) {
          terminalRef.current?.writeStderr(`g++: '${fileNode.path}' is empty\r\n`)
          terminalRef.current?.writePrompt()
          return
        }
        const normalizedOut = outputName.replace(/^\.\/|^\.\\/, '')
        const baseOut = normalizedOut.replace(/\.exe$/i, '')
        await submitSandboxExecution({
          targetKey: activeTab?.fileId ?? fileNode.id ?? WORKSPACE_EXEC_KEY,
          fileId: fileNode.id,
          fileName: fileNode.name,
          language: 'cpp',
          sourceCode: source,
          compileOnly: true,
          displayCommand: rawTrimmed,
          onFinished: (res) => {
            if (res.status === 'COMPLETED' && res.exitCode === 0) {
              const record = {
                fileId: fileNode.id,
                fileName: fileNode.name,
                filePath: fileNode.path,
                language: 'cpp' as const,
                outputName: baseOut,
              }
              compiledTargetsRef.current.cppByBinaryName.set(baseOut.toLowerCase(), record)
              compiledTargetsRef.current.cppByBinaryName.set(`${baseOut.toLowerCase()}.exe`, record)
              terminalRef.current?.writeln(
                `\x1b[32mCompiled ${fileNode.name} -> ${baseOut}. Run with: ./${baseOut} or .\\${baseOut}.exe\x1b[0m`,
              )
            }
          },
        })
      } catch (err) {
        terminalRef.current?.writeStderr(
          `g++: ${err instanceof Error ? err.message : 'compilation failed'}\r\n`,
        )
        terminalRef.current?.writePrompt()
      }
      return
    }

    const isBinaryRun =
      tokens[0].startsWith('./') ||
      tokens[0].startsWith('.\\') ||
      tokens[0].toLowerCase().endsWith('.exe')
    if (isBinaryRun) {
      if (!ensureRuntimeAvailable('cpp', 'C++')) return
      const normalizedBin = tokens[0].replace(/^\.\/|^\.\\/, '').toLowerCase()
      const stem = normalizedBin.replace(/\.exe$/i, '')
      const compiledRecord =
        compiledTargetsRef.current.cppByBinaryName.get(normalizedBin) ??
        compiledTargetsRef.current.cppByBinaryName.get(stem)
      const fallbackCppNode = !compiledRecord
        ? resolveFileInWorkspace(effectiveFileTree, terminalCwd, stem, ['.cpp', '.cc', '.cxx'])
        : resolveFileInWorkspace(effectiveFileTree, '/', compiledRecord.filePath)
      if (!fallbackCppNode) {
        terminalRef.current?.writeStderr(
          `${tokens[0]}: executable not found. Compile first with e.g. "g++ main.cpp -o ${stem}".\r\n`,
        )
        terminalRef.current?.writePrompt()
        return
      }
      try {
        const source = await resolveFileSourceText(fallbackCppNode)
        if (!source || !source.trim()) {
          terminalRef.current?.writeStderr(`${tokens[0]}: source file is empty\r\n`)
          terminalRef.current?.writePrompt()
          return
        }
        await submitSandboxExecution({
          targetKey: activeTab?.fileId ?? fallbackCppNode.id ?? WORKSPACE_EXEC_KEY,
          fileId: fallbackCppNode.id,
          fileName: fallbackCppNode.name,
          language: 'cpp',
          sourceCode: source,
          compileOnly: false,
          displayCommand: rawTrimmed,
        })
      } catch (err) {
        terminalRef.current?.writeStderr(
          `${tokens[0]}: ${err instanceof Error ? err.message : 'execution failed'}\r\n`,
        )
        terminalRef.current?.writePrompt()
      }
      return
    }

    terminalRef.current?.writeStderr(
      `Unsupported command "${tokens[0]}". Type "help" for built-in workspace commands & sandboxed runtimes (node, python, python3, javac, java, g++).\r\n`,
    )
    terminalRef.current?.writePrompt()
  }

  const handleCancelExecution = async () => {
    if (!activeTab) return
    const targetFileId = activeTab.fileId
    const activeExecId = activeExecutionState.result?.executionId
    if (!activeExecId) return
    try {
      const cancelled = await executionService.cancelExecution(activeExecId)
      clearExecutionPolling(targetFileId)
      const cur = streamCursorsRef.current.get(activeExecId)
      if (cur) {
        cur.finishedBannerShown = true
      }
      updateFileExecutionState(targetFileId, (prev) => ({
        ...prev,
        result: cancelled,
      }))
      terminalRef.current?.writeln('\r\n\x1b[33mExecution cancelled by user.\x1b[0m')
      terminalRef.current?.writePrompt()
    } catch (err) {
      updateFileExecutionState(targetFileId, (prev) => ({
        ...prev,
        bottomTab: 'problems',
        errorMessage:
          err instanceof Error ? err.message : 'Failed to cancel execution.',
      }))
    }
  }

  const handleMoveItem = async (itemId: string, targetParentId: string | null) => {
    try {
      const moved = await moveItemMutation.mutateAsync({
        itemId,
        payload: { targetParentId },
      })
      useEditorStore
        .getState()
        .updateTabMetadata(moved.id, moved.name, moved.path, moved.language)
      setEditorBannerError(null)
    } catch (err) {
      setEditorBannerError(
        err instanceof Error ? err.message : 'Failed to move item.',
      )
    }
  }

  const handleDuplicateItem = async (node: WorkspaceFileTreeNode) => {
    try {
      await duplicateItemMutation.mutateAsync(node.id)
      setEditorBannerError(null)
    } catch (err) {
      setEditorBannerError(
        err instanceof Error ? err.message : 'Failed to duplicate item.',
      )
    }
  }

  const handleImportEntries = async (
    entries: ImportFileEntryPayload[],
    targetParentId: string | null,
    localErrors: Array<{ relativePath: string; reason: string }>,
  ) => {
    if (entries.length === 0) {
      if (localErrors.length > 0) {
        setEditorBannerError(
          `Skipped ${localErrors.length} file(s): ${localErrors[0].relativePath} (${localErrors[0].reason})`,
        )
      }
      return
    }

    const CHUNK_SIZE = 100
    const allErrors = [...localErrors]
    let importedCount = 0

    try {
      for (let offset = 0; offset < entries.length; offset += CHUNK_SIZE) {
        const chunk = entries.slice(offset, offset + CHUNK_SIZE)
        setImportProgressLabel(
          `Uploading ${Math.min(offset + chunk.length, entries.length)}/${entries.length} files...`,
        )
        const response = await importFilesMutation.mutateAsync({
          targetParentId,
          conflictStrategy: 'RENAME',
          entries: chunk,
        })
        importedCount += response.importedFiles.length
        allErrors.push(...response.errors)
      }

      if (allErrors.length > 0) {
        setEditorBannerError(
          `Imported ${importedCount} file(s) with ${allErrors.length} skipped/failed item(s): ${allErrors[0].relativePath} — ${allErrors[0].reason}`,
        )
      } else {
        setEditorBannerError(null)
      }
    } catch (err) {
      setEditorBannerError(
        err instanceof Error ? err.message : 'Failed to import local files.',
      )
    } finally {
      setImportProgressLabel(null)
    }
  }

  const handleReopenClosedTab = () => {
    const popped = useEditorStore.getState().popRecentlyClosedTab()
    if (!popped) return
    void handleOpenFile({
      id: popped.fileId,
      workspaceId: popped.workspaceId,
      parentId: null,
      name: popped.name,
      path: popped.path,
      type: 'FILE',
      language: popped.language,
      revision: popped.revision,
      createdBy: '',
      lastModifiedBy: '',
      createdAt: '',
      updatedAt: '',
      children: [],
    })
  }

  const handleCloseOtherTabs = (keepFileId: string) => {
    for (const tab of useEditorStore.getState().tabs) {
      if (tab.fileId !== keepFileId) {
        clearSaveTimer(tab.fileId)
        collab.closeDocument(tab.fileId)
      }
    }
    useEditorStore.getState().closeOtherTabs(keepFileId)
  }

  const handleCloseAllTabsRequest = () => {
    const currentTabs = useEditorStore.getState().tabs
    if (currentTabs.some((t) => t.isDirty || t.unacknowledgedCount > 0)) {
      setConfirmCloseAllDirty(true)
      return
    }
    for (const tab of currentTabs) {
      clearSaveTimer(tab.fileId)
      collab.closeDocument(tab.fileId)
    }
    useEditorStore.getState().closeAllTabs()
  }

  const handleConfirmCloseAllTabs = () => {
    for (const tab of useEditorStore.getState().tabs) {
      clearSaveTimer(tab.fileId)
      collab.closeDocument(tab.fileId)
    }
    useEditorStore.getState().closeAllTabs()
    setConfirmCloseAllDirty(false)
  }

  const handleSaveAsSubmit = async (newName: string) => {
    if (!activeTab) return
    setSaveAsPending(true)
    setSaveAsError(null)
    try {
      const content = collab.getVisibleText(activeTab.fileId) ?? ''
      const created = await createFileMutation.mutateAsync({
        name: newName,
        parentId: null,
        content,
      })
      useEditorStore.getState().openFileTab(created)
      collab.openDocument(created.id, {
        name: created.name,
        path: created.path,
        language: created.language,
        revision: created.revision,
        readOnly: isViewerReadOnly,
      })
      setSaveAsOpen(false)
    } catch (err) {
      setSaveAsError(err instanceof Error ? err.message : 'Failed to save copy.')
    } finally {
      setSaveAsPending(false)
    }
  }

  const ideCommands: IdeCommandAction[] = [
    {
      id: 'save-file',
      category: 'File',
      label: 'Save File',
      shortcut: 'Ctrl+S',
      disabled: !activeTab || isViewerReadOnly,
      run: () => {
        if (activeTab) void saveConvergedDocument(activeTab.fileId, true)
      },
    },
    {
      id: 'save-as',
      category: 'File',
      label: 'Save As...',
      shortcut: 'Ctrl+Shift+S',
      disabled: !activeTab || isViewerReadOnly,
      run: () => {
        setSaveAsError(null)
        setSaveAsOpen(true)
      },
    },
    {
      id: 'new-file',
      category: 'File',
      label: 'New File',
      disabled: isViewerReadOnly,
      run: () => {
        setDialogError(null)
        setCreateModal({ itemType: 'FILE', parentId: null, parentPath: null })
      },
    },
    {
      id: 'new-folder',
      category: 'File',
      label: 'New Folder',
      disabled: isViewerReadOnly,
      run: () => {
        setDialogError(null)
        setCreateModal({ itemType: 'FOLDER', parentId: null, parentPath: null })
      },
    },
    {
      id: 'run-file',
      category: 'Run',
      label: 'Run Current File',
      shortcut: 'F5',
      disabled: !activeTab || !executionCapabilities?.sandboxAvailable,
      run: () => void handleRunCode(),
    },
    {
      id: 'run-selection',
      category: 'Run',
      label: 'Run Selected Code',
      disabled: !activeTab || !executionCapabilities?.sandboxAvailable,
      run: () => {
        const selected = monacoControllerRef.current?.getSelectedText() ?? ''
        if (selected.trim()) {
          void handleRunCode(selected)
        }
      },
    },
    {
      id: 'stop-execution',
      category: 'Run',
      label: 'Stop Execution',
      shortcut: 'Shift+F5',
      disabled: !activeExecutionState.result || isTerminalExecutionStatus(activeExecutionState.result.status),
      run: () => void handleCancelExecution(),
    },
    {
      id: 'toggle-terminal',
      category: 'View',
      label: 'Toggle Integrated Terminal',
      shortcut: 'Ctrl+`',
      run: () => setExecutionPanelOpen((p) => !p),
    },
    {
      id: 'clear-terminal',
      category: 'Terminal',
      label: 'Clear Terminal',
      run: () => terminalRef.current?.clear(),
    },
    {
      id: 'toggle-explorer',
      category: 'View',
      label: 'Toggle File Explorer',
      shortcut: 'Ctrl+B',
      run: () => setExplorerCollapsed((c) => !c),
    },
    {
      id: 'focus-explorer',
      category: 'View',
      label: 'Focus Explorer Search',
      shortcut: 'Ctrl+Shift+E',
      run: () => {
        setExplorerCollapsed(false)
        setTimeout(() => explorerSearchInputRef.current?.focus(), 0)
      },
    },
    {
      id: 'format-doc',
      category: 'Editor',
      label: 'Format Document',
      shortcut: 'Alt+Shift+F',
      disabled: !activeTab || isViewerReadOnly,
      run: () => monacoControllerRef.current?.formatDocument(),
    },
    {
      id: 'find',
      category: 'Editor',
      label: 'Find',
      shortcut: 'Ctrl+F',
      disabled: !activeTab,
      run: () => monacoControllerRef.current?.triggerFind(),
    },
    {
      id: 'replace',
      category: 'Editor',
      label: 'Replace',
      shortcut: 'Ctrl+H',
      disabled: !activeTab || isViewerReadOnly,
      run: () => monacoControllerRef.current?.triggerReplace(),
    },
    {
      id: 'toggle-comment',
      category: 'Editor',
      label: 'Toggle Line Comment',
      shortcut: 'Ctrl+/',
      disabled: !activeTab || isViewerReadOnly,
      run: () => monacoControllerRef.current?.toggleLineComment(),
    },
    {
      id: 'go-to-line',
      category: 'Editor',
      label: 'Go to Line...',
      shortcut: 'Ctrl+G',
      disabled: !activeTab,
      run: () => monacoControllerRef.current?.goToLine(),
    },
    {
      id: 'reopen-tab',
      category: 'Tabs',
      label: 'Reopen Closed Tab',
      disabled: recentlyClosedTabs.length === 0,
      run: handleReopenClosedTab,
    },
    {
      id: 'close-all-tabs',
      category: 'Tabs',
      label: 'Close All Tabs',
      disabled: tabs.length === 0,
      run: handleCloseAllTabsRequest,
    },
    {
      id: 'ide-settings',
      category: 'Preferences',
      label: 'Open IDE Editor Settings',
      shortcut: 'Ctrl+,',
      run: () => setIdeSettingsOpen(true),
    },
    {
      id: 'toggle-crdt-diagnostics',
      category: 'Diagnostics',
      label: showDiagnostics ? 'Hide CRDT Diagnostics' : 'Show CRDT Diagnostics',
      run: () => setShowDiagnostics((prev) => !prev),
    },
  ]

  runCodeShortcutRef.current = () => void handleRunCode()
  cancelExecShortcutRef.current = () => void handleCancelExecution()

  return (
    <div
      onKeyDownCapture={() => recordUserActivity()}
      onPointerDownCapture={() => recordUserActivity()}
      className="flex h-dvh flex-col overflow-hidden overflow-x-hidden bg-canvas text-ink"
    >
      <a
        href="#editor-workspace"
        className="visually-hidden fixed top-2 left-2 z-50 rounded-md bg-accent-strong px-3 py-2 text-xs font-medium text-white shadow-lg"
      >
        Skip to editor
      </a>
      <h1 className="sr-only">{effectiveWorkspace.name} Collaborative Editor</h1>

      <EditorToolbar
        workspaceId={effectiveWorkspace.id}
        workspaceName={effectiveWorkspace.name}
        activeFileName={activeTab?.name ?? null}
        saveStatus={activeTab?.saveStatus ?? null}
        saveError={activeTab?.saveError ?? null}
        syncStatus={activeTab?.syncStatus ?? null}
        unacknowledgedCount={activeTab?.unacknowledgedCount ?? 0}
        isDirty={activeTab?.isDirty ?? false}
        connectionStatus={mappedConnectionStatus}
        connectionError={collab.connectionError}
        browserOnline={collab.browserOnline}
        backendReachable={collab.backendReachable}
        lastSyncedAt={diagnostics?.lastSyncedAt ?? null}
        distributedDegraded={presence.distributedDegraded}
        collaborators={toolbarCollaborators}
        currentUserId={currentUser?.id ?? null}
        currentUserName={currentUser?.displayName || currentUser?.username || null}
        historyOpen={historyOpen}
        onToggleHistory={() => {
          setChatOpen(false)
          handleToggleHistory()
        }}
        chatOpen={chatOpen}
        unreadChatCount={chat.unreadCount}
        onToggleChat={() => {
          setChatOpen((prev) => {
            const next = !prev
            if (next) {
              setHistoryOpen(false)
            }
            return next
          })
        }}
        executableLanguages={executionCapabilities?.languages ?? []}
        selectedExecutionLanguage={selectedExecutionLanguage}
        onChangeExecutionLanguage={(language) => {
          if (activeTab) {
            updateFileExecutionState(activeTab.fileId, (prev) => ({
              ...prev,
              selectedLanguage: language,
            }))
          }
        }}
        sandboxAvailable={executionCapabilities?.sandboxAvailable ?? false}
        sandboxStatus={executionCapabilities?.sandboxStatus ?? null}
        sandboxLoading={isLoadingCapabilities}
        sandboxMessage={executionCapabilities?.sandboxMessage ?? null}
        executionStatus={activeExecutionState.result?.status ?? null}
        executionSubmitting={submittingExecKey === activeExecKey}
        executionPanelOpen={executionPanelOpen}
        onRunCode={() => void handleRunCode()}
        onCancelExecution={() => void handleCancelExecution()}
        onToggleExecutionPanel={() => setExecutionPanelOpen((prev) => !prev)}
        readOnly={isViewerReadOnly}
        onOpenShare={canShareWorkspace ? () => setShowShareDialog(true) : undefined}
        explorerCollapsed={explorerCollapsed}
        onToggleExplorer={() => setExplorerCollapsed((prev) => !prev)}
        onOpenIdeSettings={() => setIdeSettingsOpen(true)}
        onManualSave={() => {
          if (activeTab && !isViewerReadOnly) {
            void saveConvergedDocument(activeTab.fileId, true)
          }
        }}
        onReconnect={collab.reconnect}
        onRetrySync={() => void collab.retrySyncNow()}
      />

      {isViewerReadOnly && (
        <div
          role="status"
          className="border-b border-amber-500/30 bg-amber-500/10 px-4 py-1.5 text-xs text-amber-200"
        >
          You have <span className="font-mono font-semibold">VIEWER</span>{' '}
          (read-only) access to this workspace. Document editing, file mutations,
          and revision checkpoints are disabled.
        </div>
      )}

      {editorBannerError && (
        <div
          role="alert"
          className="flex flex-wrap items-center justify-between gap-2 border-b border-red-500/30 bg-red-500/10 px-4 py-2 text-xs text-red-200"
        >
          <div className="flex items-center gap-2">
            <AlertCircle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{editorBannerError}</span>
          </div>
          <div className="flex items-center gap-2">
            {activeTab && !isOfflineMode && (
              <Button
                variant="secondary"
                size="sm"
                leadingIcon={<RefreshCw className="h-3 w-3" />}
                onClick={() => void saveConvergedDocument(activeTab.fileId)}
              >
                Retry save
              </Button>
            )}
            <Button
              variant="secondary"
              size="sm"
              leadingIcon={<RefreshCw className="h-3 w-3" />}
              onClick={() => void collab.retrySyncNow()}
            >
              Retry sync
            </Button>
            <button
              type="button"
              onClick={() => setEditorBannerError(null)}
              className="text-red-200 underline hover:text-white"
            >
              Dismiss
            </button>
          </div>
        </div>
      )}

      {chat.notification && !chatOpen && (
        <div
          role="status"
          aria-live="polite"
          data-testid="chat-notification-banner"
          className="flex items-center justify-between gap-3 border-b border-accent/30 bg-accent/10 px-4 py-1.5 text-xs text-ink"
        >
          <span className="truncate">
            <strong className="font-semibold text-accent">{chat.notification.senderName}:</strong>{' '}
            {chat.notification.preview}
          </span>
          <div className="flex shrink-0 items-center gap-2">
            <button
              type="button"
              onClick={() => {
                setHistoryOpen(false)
                setChatOpen(true)
                chat.dismissNotification()
              }}
              className="rounded border border-accent/50 bg-accent/20 px-2 py-0.5 text-[11px] font-medium text-accent hover:bg-accent/30"
            >
              Open chat
            </button>
            <button
              type="button"
              onClick={chat.dismissNotification}
              className="text-[11px] text-ink-muted hover:text-ink"
            >
              Dismiss
            </button>
          </div>
        </div>
      )}

      <div className="flex min-h-0 flex-1 flex-col lg:flex-row">
        <FileExplorer
          nodes={effectiveFileTree}
          activeFileId={activeFileId}
          revealedNodeId={revealedNodeId}
          dirtyFileIds={dirtyFileIds}
          isLoading={isTreeLoading}
          isError={isTreeError}
          errorMessage={treeError instanceof Error ? treeError.message : null}
          readOnly={isViewerReadOnly}
          widthPx={explorerWidth}
          isCollapsed={explorerCollapsed}
          searchInputRef={explorerSearchInputRef}
          importProgressLabel={importProgressLabel}
          onResizeWidth={setExplorerWidth}
          onSelectFile={(node) => void handleOpenFile(node)}
          onCreateRequest={(itemType, parentId, parentPath) => {
            setDialogError(null)
            setCreateModal({ itemType, parentId, parentPath })
          }}
          onRenameRequest={(node) => {
            setDialogError(null)
            setRenameTarget(node)
          }}
          onDeleteRequest={(node) => {
            setDialogError(null)
            setDeleteTarget(node)
          }}
          onDuplicateRequest={(node) => void handleDuplicateItem(node)}
          onMoveRequest={(itemId, targetParentId) =>
            void handleMoveItem(itemId, targetParentId)
          }
          onImportEntries={handleImportEntries}
          onRefresh={() => void refetchTree()}
        />

        <main
          id="editor-workspace"
          tabIndex={-1}
          className="flex min-h-[260px] min-w-0 flex-1 flex-col"
        >
          <div className="min-w-0">
            <EditorTabs
              tabs={tabs}
              activeFileId={activeFileId}
              canReopenClosed={recentlyClosedTabs.length > 0}
              onSelectTab={handleSelectTab}
              onCloseTab={handleCloseTabRequest}
              onCloseOtherTabs={handleCloseOtherTabs}
              onCloseAllTabs={handleCloseAllTabsRequest}
              onReorderTabs={(fromId, toId) =>
                useEditorStore.getState().reorderTabs(fromId, toId)
              }
              onReopenClosedTab={handleReopenClosedTab}
              onRevealInExplorer={(fileId) => {
                setExplorerCollapsed(false)
                setRevealedNodeId(fileId)
              }}
            />
          </div>

          {showDiagnostics && (
            <section
              aria-label="CRDT synchronization diagnostics"
              className="grid grid-cols-2 gap-2 border-b border-border bg-sidebar/80 px-4 py-2 font-mono text-[11px] text-ink-muted sm:grid-cols-4"
            >
              <div>
                Doc:{' '}
                <span className="text-ink">
                  {diagnostics?.fileId ?? 'none'}
                </span>
              </div>
              <div>
                Replica:{' '}
                <span className="text-ink">
                  {diagnostics?.replicaId ?? '—'}
                </span>
              </div>
              <div>
                Sync:{' '}
                <span className="text-accent">
                  {diagnostics?.syncStatus ?? 'idle'}
                </span>{' '}
                (WS: {collab.connectionState})
              </div>
              <div>
                Pending Ack/Dep:{' '}
                <span className="text-ink">
                  {diagnostics?.pendingAckCount ?? 0}/
                  {diagnostics?.pendingDependencyCount ?? 0}
                </span>
              </div>
              <div>
                Ops Rx/Applied:{' '}
                <span className="text-ink">
                  {diagnostics?.receivedOperationCount ?? 0}/
                  {diagnostics?.appliedOperationCount ?? 0}
                </span>
              </div>
              <div>
                Elements (Vis/Tot):{' '}
                <span className="text-ink">
                  {diagnostics?.visibleLength ?? 0}/
                  {diagnostics?.totalElementCount ?? 0}
                </span>
              </div>
              <div>
                Server Seq:{' '}
                <span className="text-ink">
                  {diagnostics?.lastServerSequence ?? 0}
                </span>
              </div>
              <div className="truncate">
                Note:{' '}
                <span className="text-ink">
                  {diagnostics?.lastError ?? diagnostics?.lastSyncNote ?? '—'}
                </span>
              </div>
            </section>
          )}

          {(previewDetail || diffResult || isInspectLoading || inspectError) && activeTab && (
            <RevisionPreviewAndDiff
              language={activeTab.language}
              previewDetail={previewDetail}
              diffResult={diffResult}
              isLoadingContent={isInspectLoading}
              inspectError={inspectError}
              canRestore={!isViewerReadOnly && !isOfflineMode && (activeTab.unacknowledgedCount ?? 0) === 0}
              onRestoreRevision={(revisionId, revisionNumber) => {
                setRestoreError(null)
                setRestoreCandidate({ id: revisionId, revisionNumber })
              }}
              onExit={() => {
                setPreviewDetail(null)
                setDiffResult(null)
                setInspectError(null)
              }}
            />
          )}

          <MonacoEditorPanel
            activeTab={activeTab}
            allTabs={tabs}
            hidden={Boolean(previewDetail || diffResult || isInspectLoading || inspectError)}
            readOnly={isViewerReadOnly}
            bindCollaborativeModel={bindModelCallback}
            onSaveFile={(fileId) => void saveConvergedDocument(fileId, true)}
            onCreateFirstFile={() => {
              setDialogError(null)
              setCreateModal({
                itemType: 'FILE',
                parentId: null,
                parentPath: null,
              })
            }}
            onProblemsChange={setMonacoProblems}
            onControllerReady={(ctrl) => {
              monacoControllerRef.current = ctrl
            }}
            onRunSelection={(selectedText) => void handleRunCode(selectedText)}
          />

          {executionPanelOpen && (
            <IdeBottomPanel
              fileName={activeTab?.name ?? 'workspace'}
              hasActiveFile={Boolean(activeTab)}
              activeTab={activeExecutionState.bottomTab}
              onSelectTab={(tab) => {
                updateFileExecutionState(activeExecKey, (prev) => ({
                  ...prev,
                  bottomTab: tab,
                }))
                if (tab === 'history') {
                  if (activeFileId) {
                    void loadRevisionHistory(activeFileId, 0, false)
                  }
                  void loadExecutionHistory()
                }
              }}
              heightPx={terminalHeight}
              isMaximized={terminalMaximized}
              onChangeHeight={setTerminalHeight}
              onToggleMaximize={() => setTerminalMaximized((m) => !m)}
              terminalRef={terminalRef}
              terminalPromptLabel={`syncengine:${terminalCwd}$ `}
              result={activeExecutionState.result}
              uiError={activeExecutionState.errorMessage}
              problems={compiledProblemItems}
              historyItems={executionHistory}
              revisions={revisions}
              revisionTotal={revisionTotal}
              isRevisionsLoading={isHistoryLoading}
              revisionsError={historyError}
              canRestoreRevision={
                !isViewerReadOnly &&
                !isOfflineMode &&
                (activeTab?.unacknowledgedCount ?? 0) === 0
              }
              capabilities={executionCapabilities}
              isLoadingCapabilities={isLoadingCapabilities}
              stdinValue={activeExecutionState.stdin}
              onChangeStdin={(nextStdin) => {
                stdinByFileIdRef.current.set(activeExecKey, nextStdin)
                updateFileExecutionState(activeExecKey, (prev) => ({
                  ...prev,
                  stdin: nextStdin,
                }))
              }}
              onRefreshHistory={() => {
                if (activeFileId) {
                  void loadRevisionHistory(activeFileId, 0, false)
                }
                void loadExecutionHistory()
              }}
              onInspectRevision={(rev) => void handleSelectPreview(rev)}
              onRestoreRevision={(rev) => {
                setRestoreError(null)
                setRestoreCandidate({ id: rev.id, revisionNumber: rev.revisionNumber })
              }}
              onOpenRevisionDrawer={() => {
                setChatOpen(false)
                setHistoryOpen(true)
              }}
              onSendStdin={(input, eof) => void handleSendTerminalStdin(input, eof)}
              onClearTerminal={() => terminalRef.current?.clear()}
              onRunRestart={() => void handleRunCode()}
              onCancel={() => void handleCancelExecution()}
              onClose={() => setExecutionPanelOpen(false)}
              onSelectProblem={(p) => {
                if (p.fileId && p.fileId !== activeTab?.fileId) {
                  handleSelectTab(p.fileId)
                }
                setTimeout(() => {
                  monacoControllerRef.current?.revealPosition(p.line, p.column)
                }, 0)
              }}
            />
          )}
        </main>

        {chatOpen ? (
          <WorkspaceChatPanel
            workspaceName={effectiveWorkspace.name}
            participantCount={toolbarCollaborators.length}
            currentUserId={currentUser?.id ?? null}
            canModerate={canModerateChat}
            connectionStatus={mappedConnectionStatus}
            distributedDegraded={presence.distributedDegraded}
            messages={chat.messages}
            hasMore={chat.hasMore}
            isLoadingInitial={chat.isLoadingInitial}
            isLoadingOlder={chat.isLoadingOlder}
            historyError={chat.historyError}
            actionError={chat.actionError}
            typingUsers={chat.typingUsers}
            onClose={() => setChatOpen(false)}
            onRetryHistory={() => void chat.reloadHistory()}
            onLoadOlder={() => void chat.loadOlderMessages()}
            onSendMessage={(params) => chat.sendMessage(params)}
            onRetryMessage={(clientMsgId) => chat.retryMessage(clientMsgId)}
            onEditMessage={(messageId, updatedContent) =>
              chat.editMessage(messageId, updatedContent)
            }
            onDeleteMessage={(messageId) => chat.deleteMessage(messageId)}
            onTypingChange={(typing) => chat.emitTypingStatus(typing)}
            onNearBottomChange={(nearBottom) => setChatNearBottom(nearBottom)}
          />
        ) : historyOpen ? (
          <RevisionHistoryPanel
            activeFileName={activeTab?.name ?? null}
            revisions={revisions}
            totalElements={revisionTotal}
            hasNext={revisionHasNext}
            isLoading={isHistoryLoading}
            isLoadingMore={isHistoryLoadingMore}
            errorMessage={historyError}
            isUnauthorized={historyUnauthorized}
            selectedPreviewId={previewDetail?.id ?? null}
            compareBaseId={compareBaseId}
            compareTargetId={compareTargetId}
            isCreatingCheckpoint={isCreatingCheckpoint}
            isOffline={isOfflineMode}
            readOnly={isViewerReadOnly}
            onClose={() => {
              setHistoryOpen(false)
              setPreviewDetail(null)
              setDiffResult(null)
              setInspectError(null)
            }}
            onRetry={() => {
              if (activeFileId) {
                void loadRevisionHistory(activeFileId, 0, false)
              }
            }}
            onLoadMore={() => {
              if (activeFileId && revisionHasNext) {
                void loadRevisionHistory(activeFileId, revisionPage + 1, true)
              }
            }}
            onSelectPreview={(rev) => void handleSelectPreview(rev)}
            onSelectCompareBase={(id) =>
              setCompareBaseId((prev) => (prev === id ? null : id))
            }
            onSelectCompareTarget={(id) =>
              setCompareTargetId((prev) => (prev === id ? null : id))
            }
            onComparePair={(baseId, targetId) =>
              void handleComparePair(baseId, targetId)
            }
            onRequestRestore={(rev) => {
              setRestoreError(null)
              setRestoreCandidate({ id: rev.id, revisionNumber: rev.revisionNumber })
            }}
            onCreateCheckpoint={handleCreateCheckpoint}
          />
        ) : (
          <CollaboratorPanel
            collaborators={presence.collaborators}
            documentViewers={presence.documentViewers}
            activeFileName={activeTab?.name ?? null}
            currentUserId={currentUser?.id ?? null}
            fileTree={effectiveFileTree}
            presenceError={presence.lastError}
          />
        )}
      </div>

      <CreateItemDialog
        open={createModal !== null}
        itemType={createModal?.itemType ?? 'FILE'}
        parentPath={createModal?.parentPath ?? null}
        isPending={
          createFileMutation.isPending || createFolderMutation.isPending
        }
        errorMessage={dialogError}
        onSubmit={handleCreateSubmit}
        onClose={() => setCreateModal(null)}
      />

      <RenameItemDialog
        open={renameTarget !== null}
        currentName={renameTarget?.name ?? ''}
        itemType={renameTarget?.type ?? 'FILE'}
        isPending={renameItemMutation.isPending}
        errorMessage={dialogError}
        onSubmit={handleRenameSubmit}
        onClose={() => setRenameTarget(null)}
      />

      <ConfirmDialog
        open={deleteTarget !== null}
        title={
          deleteTarget?.type === 'FOLDER' ? 'Delete Folder' : 'Delete File'
        }
        description={
          deleteTarget?.type === 'FOLDER'
            ? `Delete folder "${deleteTarget.name}" and all files inside it?`
            : `Delete "${deleteTarget?.name ?? ''}" from this workspace?`
        }
        confirmLabel="Delete"
        isPending={deleteItemMutation.isPending}
        errorMessage={dialogError}
        onConfirm={() => void handleConfirmDelete()}
        onClose={() => setDeleteTarget(null)}
      />

      <ConfirmDialog
        open={dirtyTabToClose !== null}
        title="Unsaved Changes"
        description={`"${dirtyTabToClose?.name ?? ''}" has unpersisted edits. Close this tab anyway?`}
        confirmLabel="Close Tab"
        onConfirm={handleConfirmDiscardTab}
        onClose={() => setDirtyTabToClose(null)}
      />

      <ConfirmDialog
        open={restoreCandidate !== null}
        title={
          restoreCandidate
            ? `Restore Revision #${restoreCandidate.revisionNumber}`
            : 'Restore Revision'
        }
        description={
          (activeTab?.unacknowledgedCount ?? 0) > 0 || isOfflineMode
            ? `Warning: You currently have unsynced offline changes (${activeTab?.unacknowledgedCount ?? 0} pending) or are offline. Wait for synchronization to complete before restoring so local offline work is never overwritten.`
            : 'Are you sure you want to restore this revision? Your current document content will be replaced by the selected historical content. A new revision will be created, and existing revision history will be preserved.'
        }
        confirmLabel="Confirm restore"
        isPending={isRestoringRevision}
        errorMessage={restoreError}
        onConfirm={() => {
          if (!isOfflineMode && (activeTab?.unacknowledgedCount ?? 0) === 0) {
            void handleConfirmRestore()
          }
        }}
        onClose={() => {
          setRestoreCandidate(null)
          setRestoreError(null)
        }}
      />

      <CommandPaletteDialog
        open={paletteState.open}
        initialMode={paletteState.mode}
        treeNodes={effectiveFileTree}
        commands={ideCommands}
        onSelectFile={(node) => void handleOpenFile(node)}
        onClose={() => setPaletteState((prev) => ({ ...prev, open: false }))}
      />

      <SaveAsDialog
        open={saveAsOpen}
        defaultName={activeTab?.name ?? 'untitled.txt'}
        parentPath={null}
        isPending={saveAsPending}
        errorMessage={saveAsError}
        onSubmit={handleSaveAsSubmit}
        onClose={() => setSaveAsOpen(false)}
      />

      <IdeSettingsDialog
        open={ideSettingsOpen}
        onClose={() => setIdeSettingsOpen(false)}
      />

      <ConfirmDialog
        open={confirmCloseAllDirty}
        title="Close All Tabs"
        description="One or more open tabs have unsaved edits. Close all open tabs anyway?"
        confirmLabel="Close All Tabs"
        onConfirm={handleConfirmCloseAllTabs}
        onClose={() => setConfirmCloseAllDirty(false)}
      />

      {canShareWorkspace && (
        <ShareWorkspaceDialog
          open={showShareDialog}
          workspaceId={effectiveWorkspace.id}
          workspaceName={effectiveWorkspace.name}
          currentUserRole={effectiveWorkspace.currentUserRole}
          onClose={() => setShowShareDialog(false)}
        />
      )}
    </div>
  )
}
