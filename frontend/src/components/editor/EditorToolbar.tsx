import {
  AlertCircle,
  ArrowLeft,
  CheckCircle2,
  GitMerge,
  History,
  Loader2,
  MessageSquare,
  PanelLeft,
  Play,
  RefreshCw,
  Save,
  Settings,
  Share2,
  Square,
  Terminal,
  Users,
  Wifi,
  WifiOff,
} from 'lucide-react'
import { Link } from 'react-router-dom'
import { useAuthStore } from '../../store/authStore'
import type {
  CollaboratorPresence,
  ConnectionStatus,
  CrdtSyncStatus,
  SaveStatus,
} from '../../types/editor'
import {
  formatExecutionStatusLabel,
  formatSandboxStatusLabel,
  isTerminalExecutionStatus,
  type ExecutionStatus,
  type LanguageCapability,
  type SandboxHealthStatus,
} from '../../types/execution'
import { Avatar } from '../ui/Avatar'
import { Button } from '../ui/Button'

interface EditorToolbarProps {
  workspaceId: string
  workspaceName: string
  activeFileName: string | null
  saveStatus: SaveStatus | null
  saveError: string | null
  syncStatus: CrdtSyncStatus | null
  unacknowledgedCount: number
  isDirty: boolean
  connectionStatus: ConnectionStatus
  connectionError: string | null
  browserOnline?: boolean
  backendReachable?: boolean
  lastSyncedAt?: string | null
  distributedDegraded?: boolean
  collaborators: CollaboratorPresence[]
  currentUserId: string | null
  currentUserName?: string | null
  historyOpen?: boolean
  onToggleHistory?: () => void
  chatOpen?: boolean
  unreadChatCount?: number
  onToggleChat?: () => void
  executableLanguages?: LanguageCapability[]
  selectedExecutionLanguage?: string
  onChangeExecutionLanguage?: (language: string) => void
  sandboxAvailable?: boolean
  sandboxStatus?: SandboxHealthStatus | null
  sandboxLoading?: boolean
  sandboxMessage?: string | null
  executionStatus?: ExecutionStatus | null
  executionSubmitting?: boolean
  executionPanelOpen?: boolean
  onRunCode?: () => void
  onCancelExecution?: () => void
  onToggleExecutionPanel?: () => void
  readOnly?: boolean
  onOpenShare?: () => void
  explorerCollapsed?: boolean
  onToggleExplorer?: () => void
  onOpenCommandPalette?: () => void
  onOpenIdeSettings?: () => void
  onManualSave: () => void
  onReconnect: () => void
  onRetrySync?: () => void
}

function renderSyncBadge(
  syncStatus: CrdtSyncStatus | null,
  unacknowledgedCount: number,
  lastSyncedAt?: string | null,
) {
  if (!syncStatus) return null

  if (syncStatus === 'loading') {
    return (
      <span className="inline-flex h-8 shrink-0 items-center gap-1.5 rounded-md border border-border bg-surface px-2 text-xs text-ink-muted">
        <Loader2 className="h-3 w-3 animate-spin text-accent" aria-hidden="true" />
        Syncing CRDT...
      </span>
    )
  }

  if (syncStatus === 'recovery_required') {
    return (
      <span
        role="alert"
        title="Local IndexedDB cache corruption detected — recovery required"
        className="inline-flex h-8 shrink-0 items-center gap-1.5 rounded-md border border-red-500/40 bg-red-500/10 px-2 text-xs text-red-300"
      >
        <AlertCircle className="h-3 w-3" aria-hidden="true" />
        Recovery required
      </span>
    )
  }

  if (syncStatus === 'offline') {
    if (unacknowledgedCount <= 0) return null
    return (
      <span
        title="Local changes saved in IndexedDB and waiting to sync"
        className="inline-flex h-8 shrink-0 items-center gap-1.5 rounded-md border border-amber-500/40 bg-amber-500/10 px-2 text-xs text-amber-300"
      >
        <WifiOff className="h-3 w-3" aria-hidden="true" />
        Offline ({unacknowledgedCount} pending)
      </span>
    )
  }

  if (syncStatus === 'reconnecting') {
    return (
      <span
        title="Reconnecting..."
        className="inline-flex h-8 shrink-0 items-center gap-1.5 rounded-md border border-amber-500/40 bg-amber-500/10 px-2 text-xs text-amber-300"
      >
        <Loader2 className="h-3 w-3 animate-spin" aria-hidden="true" />
        Reconnecting...
      </span>
    )
  }

  if (syncStatus === 'error') {
    return (
      <span
        title="Sync failed — Your local changes are saved locally"
        className="inline-flex h-8 shrink-0 items-center gap-1.5 rounded-md border border-red-500/40 bg-red-500/10 px-2 text-xs text-red-300"
      >
        <AlertCircle className="h-3 w-3" aria-hidden="true" />
        Sync failed{unacknowledgedCount > 0 ? ` (${unacknowledgedCount} saved locally)` : ''}
      </span>
    )
  }

  if (syncStatus === 'syncing' || unacknowledgedCount > 0) {
    return (
      <span
        title="Syncing changes..."
        className="inline-flex h-8 shrink-0 items-center gap-1.5 rounded-md border border-sky-500/30 bg-sky-500/10 px-2 text-xs text-sky-300"
      >
        <Loader2 className="h-3 w-3 animate-spin" aria-hidden="true" />
        Synchronizing{unacknowledgedCount > 0 ? ` (${unacknowledgedCount})` : '...'}
      </span>
    )
  }

  const syncedTimeLabel = lastSyncedAt
    ? new Date(lastSyncedAt).toLocaleTimeString([], {
        hour: '2-digit',
        minute: '2-digit',
        second: '2-digit',
      })
    : null

  return (
    <span
      title={syncedTimeLabel ? `All changes synced at ${syncedTimeLabel}` : 'All changes synced'}
      className="inline-flex h-8 shrink-0 items-center gap-1.5 rounded-md border border-border bg-surface px-2 text-xs text-ink-muted"
    >
      <GitMerge className="h-3 w-3 text-accent" aria-hidden="true" />
      Synchronized
    </span>
  )
}

function renderSaveBadge(
  saveStatus: SaveStatus | null,
  saveError: string | null,
  unacknowledgedCount: number,
  syncStatus: CrdtSyncStatus | null,
  isDirty = false,
) {
  if (!saveStatus) return null

  if (syncStatus === 'offline') {
    if (unacknowledgedCount <= 0 && !isDirty) return null
    return (
      <span
        role="status"
        aria-live="polite"
        title="Your changes are stored locally in IndexedDB and will sync automatically when connected"
        className="inline-flex h-8 shrink-0 items-center gap-1.5 rounded-md border border-amber-500/40 bg-amber-500/10 px-2 text-xs text-amber-300"
      >
        <span className="h-1.5 w-1.5 rounded-full bg-amber-400" aria-hidden="true" />
        Saved locally
      </span>
    )
  }

  if (saveStatus === 'error') {
    return (
      <span
        role="alert"
        title={saveError || 'Failed to persist changes'}
        className="inline-flex h-8 shrink-0 items-center gap-1.5 rounded-md border border-red-500/40 bg-red-500/10 px-2 text-xs text-red-300"
      >
        <AlertCircle className="h-3 w-3 shrink-0" aria-hidden="true" />
        Persistence failed
      </span>
    )
  }

  if (saveStatus === 'saving') {
    return (
      <span
        role="status"
        aria-live="polite"
        className="inline-flex h-8 shrink-0 items-center gap-1.5 rounded-md border border-border bg-surface px-2 text-xs text-ink-muted"
      >
        <Loader2 className="h-3 w-3 animate-spin text-accent" aria-hidden="true" />
        Persisting...
      </span>
    )
  }

  // Never report "Saved" while CRDT updates await MongoDB persistence acknowledgment
  if (saveStatus === 'unsaved' || unacknowledgedCount > 0) {
    return (
      <span
        role="status"
        aria-live="polite"
        className="inline-flex h-8 shrink-0 items-center gap-1.5 rounded-md border border-amber-500/40 bg-amber-500/10 px-2 text-xs text-amber-300"
      >
        <span className="h-1.5 w-1.5 rounded-full bg-amber-400" aria-hidden="true" />
        {unacknowledgedCount > 0 ? 'Persistence pending' : 'Unsaved changes'}
      </span>
    )
  }

  return (
    <span
      role="status"
      aria-live="polite"
      className="inline-flex h-8 shrink-0 items-center gap-1.5 rounded-md border border-emerald-500/30 bg-emerald-500/10 px-2 text-xs text-emerald-300"
    >
      <CheckCircle2 className="h-3 w-3" aria-hidden="true" />
      Saved
    </span>
  )
}

function renderConnectionBadge(
  status: ConnectionStatus,
  error: string | null,
  onReconnect: () => void,
  browserOnline = true,
  backendReachable = true,
  onRetrySync?: () => void,
) {
  const isOffline = !browserOnline || !backendReachable

  const labelMap: Record<ConnectionStatus, string> = {
    connecting: 'Connecting',
    connected: 'Connected',
    reconnecting: 'Reconnecting',
    disconnected: 'Disconnected',
    error: 'Connection error',
  }

  const styleMap: Record<ConnectionStatus, string> = {
    connecting: 'border-sky-500/30 bg-sky-500/10 text-sky-300',
    connected: 'border-emerald-500/30 bg-emerald-500/10 text-emerald-300',
    reconnecting: 'border-amber-500/40 bg-amber-500/10 text-amber-300',
    disconnected: 'border-border bg-surface text-ink-muted',
    error: 'border-red-500/40 bg-red-500/10 text-red-300',
  }

  const displayLabel = isOffline ? 'Offline' : labelMap[status]
  const displayStyle = isOffline
    ? 'border-amber-500/40 bg-amber-500/10 text-amber-300'
    : styleMap[status]

  return (
    <div className="flex shrink-0 items-center gap-1.5">
      <span
        role="status"
        aria-live="polite"
        title={error || displayLabel}
        className={`inline-flex h-8 shrink-0 items-center gap-1.5 rounded-md border px-2 text-xs font-medium ${displayStyle}`}
      >
        {!isOffline && status === 'connected' ? (
          <Wifi className="h-3 w-3" aria-hidden="true" />
        ) : !isOffline && (status === 'connecting' || status === 'reconnecting') ? (
          <Loader2 className="h-3 w-3 animate-spin" aria-hidden="true" />
        ) : (
          <WifiOff className="h-3 w-3" aria-hidden="true" />
        )}
        <span>{displayLabel}</span>
      </span>

      {(isOffline || status === 'disconnected' || status === 'error') && (
        <button
          type="button"
          onClick={onRetrySync ?? onReconnect}
          aria-label="Retry sync"
          title="Verify server reachability and retry sync"
          className="inline-flex h-8 shrink-0 items-center gap-1 rounded-md border border-border-strong bg-surface-elevated px-2 text-xs text-ink transition-colors hover:bg-border/60"
        >
          <RefreshCw className="h-3 w-3" aria-hidden="true" />
          Retry sync
        </button>
      )}
    </div>
  )
}

export function EditorToolbar({
  workspaceId,
  workspaceName,
  activeFileName,
  saveStatus,
  saveError,
  syncStatus,
  unacknowledgedCount,
  isDirty,
  connectionStatus,
  connectionError,
  browserOnline = true,
  backendReachable = true,
  lastSyncedAt = null,
  collaborators,
  currentUserId,
  currentUserName = null,
  historyOpen = false,
  onToggleHistory,
  chatOpen = false,
  unreadChatCount = 0,
  onToggleChat,
  executableLanguages = [],
  selectedExecutionLanguage = '',
  onChangeExecutionLanguage,
  sandboxAvailable = false,
  sandboxStatus = null,
  sandboxLoading = false,
  sandboxMessage = null,
  executionStatus = null,
  executionSubmitting = false,
  executionPanelOpen = false,
  onRunCode,
  onCancelExecution,
  onToggleExecutionPanel,
  readOnly = false,
  onOpenShare,
  explorerCollapsed = false,
  onToggleExplorer,
  onOpenIdeSettings,
  onManualSave,
  onReconnect,
  onRetrySync,
}: EditorToolbarProps) {
  const authUser = useAuthStore((s) => s.user)
  const isExecutionRunning =
    executionStatus !== null && !isTerminalExecutionStatus(executionStatus)
  const availableLanguages = executableLanguages.filter((lang) => lang.available)
  const effectiveOffline = !browserOnline || !backendReachable
  const showActionableSave =
    !readOnly &&
    backendReachable &&
    saveStatus !== 'saving' &&
    (isDirty ||
      unacknowledgedCount > 0 ||
      saveStatus === 'unsaved' ||
      saveStatus === 'error')

  const selfCollaborator = currentUserId
    ? collaborators.find((collaborator) => collaborator.userId === currentUserId)
    : undefined
  const selfDisplayName =
    selfCollaborator?.username ??
    currentUserName ??
    authUser?.displayName ??
    authUser?.username ??
    null

  return (
    <header className="flex h-12 shrink-0 flex-nowrap items-center justify-between gap-2 overflow-x-auto overflow-y-hidden border-b border-border bg-sidebar px-3 whitespace-nowrap">
      <div className="flex min-w-0 shrink-0 items-center gap-1.5">
        {onToggleExplorer && (
          <button
            type="button"
            onClick={onToggleExplorer}
            aria-label={explorerCollapsed ? 'Show Explorer' : 'Hide Explorer'}
            aria-pressed={!explorerCollapsed}
            title="Toggle File Explorer (Ctrl+B)"
            className="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-md border border-border bg-surface text-ink-muted transition-colors hover:bg-surface-elevated hover:text-ink"
          >
            <PanelLeft className="h-3.5 w-3.5" aria-hidden="true" />
          </button>
        )}

        <Link
          to={`/workspaces/${encodeURIComponent(workspaceId)}`}
          className="inline-flex h-8 shrink-0 items-center gap-1.5 rounded-md border border-border bg-surface px-2 text-xs font-medium text-ink-muted transition-colors hover:bg-surface-elevated hover:text-ink"
        >
          <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
          <span className="hidden sm:inline">Workspace</span>
        </Link>

        <nav aria-label="Editor breadcrumb" className="min-w-0 text-xs">
          <ol className="flex items-center gap-1.5 text-ink-muted">
            <li className="hidden 2xl:block">
              <Link to="/workspaces" className="hover:text-ink">
                Workspaces
              </Link>
            </li>
            <li aria-hidden="true" className="hidden text-ink-subtle 2xl:block">
              /
            </li>
            <li className="max-w-[8.5rem] truncate font-semibold text-ink">
              {workspaceName}
            </li>
            <li aria-hidden="true" className="text-ink-subtle">
              /
            </li>
            <li className="font-medium text-accent">Editor</li>
          </ol>
        </nav>
      </div>

      <div className="flex shrink-0 flex-nowrap items-center gap-1.5">
        {readOnly && (
          <span
            role="status"
            title="You have read-only (VIEWER) permissions in this workspace"
            className="inline-flex h-8 shrink-0 items-center gap-1 rounded-md border border-amber-500/40 bg-amber-500/10 px-2 text-xs font-medium text-amber-300"
          >
            Read-only (Viewer)
          </span>
        )}
        {activeFileName && (
          <div className="flex shrink-0 flex-nowrap items-center gap-1.5">
            {renderSyncBadge(syncStatus, unacknowledgedCount, lastSyncedAt)}
            {renderSaveBadge(saveStatus, saveError, unacknowledgedCount, syncStatus, isDirty)}
            {showActionableSave && (
              <Button
                variant="secondary"
                size="sm"
                leadingIcon={<Save className="h-3.5 w-3.5" />}
                onClick={onManualSave}
                title="Persist & materialize active file (Ctrl+S)"
                className="shrink-0 whitespace-nowrap"
              >
                Save
              </Button>
            )}
            {onToggleHistory && (
              <Button
                variant={historyOpen ? 'primary' : 'secondary'}
                size="sm"
                leadingIcon={<History className="h-3.5 w-3.5" />}
                onClick={onToggleHistory}
                aria-pressed={historyOpen}
                title="Open document revision history"
                className="shrink-0 whitespace-nowrap"
              >
                History
              </Button>
            )}
            {onRunCode && (
              <div className="flex shrink-0 items-center gap-1.5">
                <select
                  aria-label="Execution language"
                  value={
                    availableLanguages.some((l) => l.id === selectedExecutionLanguage)
                      ? selectedExecutionLanguage
                      : ''
                  }
                  disabled={!sandboxAvailable || availableLanguages.length === 0 || isExecutionRunning}
                  onChange={(e) => onChangeExecutionLanguage?.(e.target.value)}
                  title={
                    sandboxAvailable && availableLanguages.length > 0
                      ? 'Select target execution runtime'
                      : (sandboxMessage ?? 'Provider Unavailable')
                  }
                  className="h-8 shrink-0 rounded-md border border-border bg-surface px-2 text-xs text-ink focus:border-accent focus:outline-none disabled:opacity-50"
                >
                  {availableLanguages.length === 0 ? (
                    <option value="">
                      {sandboxAvailable
                        ? 'No verified runtimes'
                        : formatSandboxStatusLabel(sandboxStatus, sandboxLoading, sandboxAvailable)}
                    </option>
                  ) : (
                    <>
                      {!availableLanguages.some((l) => l.id === selectedExecutionLanguage) && (
                        <option value="">Select runtime...</option>
                      )}
                      {availableLanguages.map((lang) => (
                        <option key={lang.id} value={lang.id}>
                          {lang.label}
                        </option>
                      ))}
                    </>
                  )}
                </select>

                {isExecutionRunning && onCancelExecution ? (
                  <Button
                    variant="secondary"
                    size="sm"
                    leadingIcon={<Square className="h-3 w-3 text-amber-300" />}
                    onClick={onCancelExecution}
                    title={`Stop running execution (${formatExecutionStatusLabel(executionStatus)})`}
                    className="shrink-0 whitespace-nowrap"
                  >
                    Stop
                  </Button>
                ) : (
                  <Button
                    variant="primary"
                    size="sm"
                    leadingIcon={
                      executionSubmitting ? (
                        <Loader2 className="h-3.5 w-3.5 animate-spin" />
                      ) : (
                        <Play className="h-3.5 w-3.5" />
                      )
                    }
                    onClick={onRunCode}
                    disabled={
                      executionSubmitting ||
                      effectiveOffline ||
                      !sandboxAvailable ||
                      !availableLanguages.some((l) => l.id === selectedExecutionLanguage)
                    }
                    title={
                      effectiveOffline
                        ? 'Code execution requires an online backend connection'
                        : !sandboxAvailable
                          ? (sandboxMessage ?? 'Provider Unavailable')
                          : !availableLanguages.some((l) => l.id === selectedExecutionLanguage)
                            ? 'Select an executable language'
                            : 'Run active file'
                    }
                    className="shrink-0 font-semibold whitespace-nowrap shadow-sm"
                  >
                    {executionSubmitting ? 'Running' : 'Run'}
                  </Button>
                )}
              </div>
            )}
          </div>
        )}

        <div className="flex shrink-0 flex-nowrap items-center gap-1.5">
          {onToggleExecutionPanel && (
            <Button
              variant={executionPanelOpen ? 'primary' : 'secondary'}
              size="sm"
              leadingIcon={<Terminal className="h-3.5 w-3.5" />}
              onClick={onToggleExecutionPanel}
              aria-pressed={executionPanelOpen}
              title="Toggle integrated IDE terminal (Ctrl+`)"
              className="shrink-0 whitespace-nowrap"
            >
              Terminal
            </Button>
          )}

          {onToggleChat && (
            <Button
              variant={chatOpen ? 'primary' : 'secondary'}
              size="sm"
              leadingIcon={<MessageSquare className="h-3.5 w-3.5" />}
              onClick={onToggleChat}
              aria-pressed={chatOpen}
              title="Toggle workspace chat"
              className="shrink-0 whitespace-nowrap"
            >
              <span className="inline-flex items-center gap-1.5">
                <span>Chat</span>
                {unreadChatCount > 0 && (
                  <span
                    data-testid="chat-unread-badge"
                    className="inline-flex min-w-4 items-center justify-center rounded-full bg-accent px-1 text-[10px] font-semibold text-white"
                  >
                    {unreadChatCount > 99 ? '99+' : unreadChatCount}
                  </span>
                )}
              </span>
            </Button>
          )}

          {renderConnectionBadge(
            connectionStatus,
            connectionError,
            onReconnect,
            browserOnline,
            backendReachable,
            onRetrySync,
          )}

          <div
            aria-label="Active collaborators"
            title={
              selfDisplayName
                ? `${collaborators.length} collaborator${collaborators.length === 1 ? '' : 's'} connected · Signed in as ${selfDisplayName}`
                : `${collaborators.length} collaborator${collaborators.length === 1 ? '' : 's'} connected`
            }
            className="flex h-8 shrink-0 items-center gap-2 rounded-md border border-border bg-surface px-2"
          >
            <div className="flex items-center gap-1 text-xs text-ink-muted">
              <Users className="h-3.5 w-3.5 text-accent" aria-hidden="true" />
              <span>{collaborators.length}</span>
            </div>

            {selfDisplayName && (
              <div className="flex items-center gap-1.5 text-xs">
                <Avatar
                  label={selfDisplayName.slice(0, 2).toUpperCase()}
                  size="sm"
                />
                <span className="max-w-[7.5rem] truncate text-[11px] font-medium text-ink">
                  {selfDisplayName} (you)
                </span>
              </div>
            )}
          </div>

          {onOpenShare && (
            <Button
              variant="secondary"
              size="sm"
              leadingIcon={<Share2 className="h-3.5 w-3.5" />}
              onClick={onOpenShare}
              title="Share workspace with collaborators"
              className="shrink-0 whitespace-nowrap"
            >
              Share
            </Button>
          )}

          {onOpenIdeSettings ? (
            <button
              type="button"
              onClick={onOpenIdeSettings}
              aria-label="Editor settings"
              title="Editor Settings (Ctrl+,)"
              className="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-md border border-border bg-surface text-ink-muted transition-colors hover:bg-surface-elevated hover:text-ink"
            >
              <Settings className="h-3.5 w-3.5" aria-hidden="true" />
            </button>
          ) : (
            <Link
              to={`/workspaces/${encodeURIComponent(workspaceId)}`}
              aria-label="Workspace settings"
              title="Workspace settings & members"
              className="inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-md border border-border bg-surface text-ink-muted transition-colors hover:bg-surface-elevated hover:text-ink"
            >
              <Settings className="h-3.5 w-3.5" aria-hidden="true" />
            </Link>
          )}
        </div>
      </div>
    </header>
  )
}
