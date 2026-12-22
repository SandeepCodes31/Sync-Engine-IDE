import {
  AlertCircle,
  ArrowRight,
  Calendar,
  Check,
  Clock,
  Code2,
  Eye,
  FileCode2,
  FolderGit2,
  LogOut,
  Mail,
  RefreshCw,
  Search,
  Users,
  X,
} from 'lucide-react'
import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { Avatar } from '../components/ui/Avatar'
import { Badge } from '../components/ui/Badge'
import { Button } from '../components/ui/Button'
import { Card } from '../components/ui/Card'
import { ConfirmDialog } from '../components/ui/ConfirmDialog'
import { EmptyState } from '../components/ui/EmptyState'
import { Input } from '../components/ui/Input'
import {
  useAcceptInvitationMutation,
  useMyInvitationsQuery,
  useRejectInvitationMutation,
} from '../hooks/useSharing'
import {
  useLeaveWorkspaceMutation,
  useSharedWorkspacesQuery,
} from '../hooks/useWorkspaces'
import type { SharedWorkspaceSummary, WorkspaceInvitation } from '../types/sharing'
import { formatRelativeTime, formatShortDate } from '../utils/date'

function formatRoleLabel(role: string): string {
  switch (role) {
    case 'MEMBER':
      return 'EDITOR (MEMBER)'
    case 'VIEWER':
      return 'VIEWER (READ-ONLY)'
    default:
      return role
  }
}

export function SharedWithMePage() {
  const [searchInput, setSearchInput] = useState('')
  const [debouncedSearch, setDebouncedSearch] = useState('')
  const [roleFilter, setRoleFilter] = useState<'ALL' | 'ADMIN' | 'MEMBER' | 'VIEWER'>('ALL')
  const [sortOrder, setSortOrder] = useState<'recently_shared' | 'recently_updated' | 'name'>('recently_shared')

  const [leaveTarget, setLeaveTarget] = useState<SharedWorkspaceSummary | null>(null)
  const [leaveError, setLeaveError] = useState<string | null>(null)
  const [actionMessage, setActionMessage] = useState<{ type: 'success' | 'error'; text: string } | null>(null)
  const [processingInviteId, setProcessingInviteId] = useState<string | null>(null)

  useEffect(() => {
    document.title = 'Sync Engine'
  }, [])

  useEffect(() => {
    const timer = setTimeout(() => {
      setDebouncedSearch(searchInput.trim())
    }, 200)
    return () => clearTimeout(timer)
  }, [searchInput])

  const {
    data: sharedOverview,
    isLoading,
    isError,
    error,
    refetch,
  } = useSharedWorkspacesQuery({
    search: debouncedSearch || undefined,
    role: roleFilter,
    sort: sortOrder,
  })

  const {
    data: pendingInvitations = [],
    isLoading: isInvitesLoading,
    isError: isInvitesError,
    refetch: refetchInvites,
  } = useMyInvitationsQuery()

  const acceptInviteMutation = useAcceptInvitationMutation()
  const rejectInviteMutation = useRejectInvitationMutation()
  const leaveWorkspaceMutation = useLeaveWorkspaceMutation()

  const sharedWorkspaces = sharedOverview?.workspaces ?? []
  const summary = sharedOverview?.summary ?? {
    totalShared: 0,
    recentlySharedCount: 0,
    pendingInvitationsCount: pendingInvitations.length,
    editableCount: 0,
    viewerCount: 0,
  }

  const handleAcceptInvite = async (invite: WorkspaceInvitation) => {
    setActionMessage(null)
    setProcessingInviteId(invite.id)
    try {
      await acceptInviteMutation.mutateAsync(invite.id)
      setActionMessage({
        type: 'success',
        text: `Joined "${invite.workspaceName}" as ${invite.role}.`,
      })
    } catch (err) {
      setActionMessage({
        type: 'error',
        text: err instanceof Error ? err.message : 'Failed to accept invitation.',
      })
    } finally {
      setProcessingInviteId(null)
    }
  }

  const handleRejectInvite = async (invite: WorkspaceInvitation) => {
    setActionMessage(null)
    setProcessingInviteId(invite.id)
    try {
      await rejectInviteMutation.mutateAsync(invite.id)
      setActionMessage({
        type: 'success',
        text: `Declined invitation to "${invite.workspaceName}".`,
      })
    } catch (err) {
      setActionMessage({
        type: 'error',
        text: err instanceof Error ? err.message : 'Failed to decline invitation.',
      })
    } finally {
      setProcessingInviteId(null)
    }
  }

  const handleConfirmLeave = async () => {
    if (!leaveTarget) return
    setLeaveError(null)
    try {
      await leaveWorkspaceMutation.mutateAsync(leaveTarget.id)
      setActionMessage({
        type: 'success',
        text: `You left "${leaveTarget.name}".`,
      })
      setLeaveTarget(null)
    } catch (err) {
      setLeaveError(err instanceof Error ? err.message : 'Failed to leave workspace.')
    }
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-col gap-4 border-b border-border pb-5 sm:flex-row sm:items-end sm:justify-between">
        <div className="space-y-1">
          <h1 className="text-2xl font-semibold tracking-tight text-ink">
            Shared with me
          </h1>
          <p className="text-sm text-ink-muted">
            Workspaces and collaborative projects shared with you by other developers.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <Button
            variant="secondary"
            size="sm"
            leadingIcon={<RefreshCw className="h-3.5 w-3.5" />}
            onClick={() => {
              void refetch()
              void refetchInvites()
            }}
          >
            Refresh
          </Button>
          <Link
            to="/workspaces"
            className="inline-flex min-h-8 items-center gap-1.5 rounded-md border border-border-strong bg-surface-elevated px-3 py-1.5 text-xs font-medium text-ink transition-colors hover:bg-border/60"
          >
            My Workspaces
            <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
          </Link>
        </div>
      </div>

      {actionMessage && (
        <div
          role={actionMessage.type === 'error' ? 'alert' : 'status'}
          className={`rounded-md border px-4 py-2.5 text-xs ${
            actionMessage.type === 'error'
              ? 'border-red-500/40 bg-red-500/10 text-red-300'
              : 'border-emerald-500/30 bg-emerald-500/10 text-emerald-300'
          }`}
        >
          {actionMessage.text}
        </div>
      )}

      {/* Real Summary Statistics */}
      <section aria-label="Shared workspace summary statistics" className="grid grid-cols-2 gap-3 sm:grid-cols-4">
        <Card className="space-y-1 p-4">
          <p className="text-[11px] font-medium text-ink-subtle">Shared workspaces</p>
          <p className="font-mono text-2xl font-semibold text-ink">
            {isLoading ? '—' : summary.totalShared}
          </p>
        </Card>
        <Card className="space-y-1 p-4">
          <p className="text-[11px] font-medium text-ink-subtle">Shared last 7 days</p>
          <p className="font-mono text-2xl font-semibold text-ink">
            {isLoading ? '—' : summary.recentlySharedCount}
          </p>
        </Card>
        <Card className="space-y-1 p-4">
          <p className="text-[11px] font-medium text-ink-subtle">Pending invitations</p>
          <p className="font-mono text-2xl font-semibold text-accent">
            {isInvitesLoading ? '—' : pendingInvitations.length}
          </p>
        </Card>
        <Card className="space-y-1 p-4">
          <p className="text-[11px] font-medium text-ink-subtle">Editable / Viewer</p>
          <p className="font-mono text-xl font-semibold text-ink">
            {isLoading ? '—' : `${summary.editableCount} / ${summary.viewerCount}`}
          </p>
        </Card>
      </section>

      {/* Pending Invitations Section */}
      {(pendingInvitations.length > 0 || isInvitesError) && (
        <Card className="space-y-4">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-2">
              <Mail className="h-4 w-4 text-accent" aria-hidden="true" />
              <h2 className="text-sm font-semibold text-ink">Pending Invitations</h2>
            </div>
            <Badge variant="accent">{pendingInvitations.length} pending</Badge>
          </div>

          {isInvitesError ? (
            <div
              role="alert"
              className="flex items-center justify-between gap-3 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-300"
            >
              <span>Could not load pending invitations.</span>
              <Button variant="secondary" size="sm" onClick={() => void refetchInvites()}>
                Retry
              </Button>
            </div>
          ) : (
            <ul className="divide-y divide-border rounded-md border border-border bg-canvas/50">
              {pendingInvitations.map((invite) => {
                const busy = processingInviteId === invite.id
                return (
                  <li
                    key={invite.id}
                    className="flex flex-col gap-3 px-4 py-3 sm:flex-row sm:items-center sm:justify-between"
                  >
                    <div className="space-y-1">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="text-sm font-semibold text-ink">
                          {invite.workspaceName}
                        </span>
                        <Badge variant="accent">{formatRoleLabel(invite.role)}</Badge>
                      </div>
                      <p className="text-xs text-ink-muted">
                        Invited by <span className="font-medium text-ink">@{invite.inviterUsername}</span>{' '}
                        &middot; {formatShortDate(invite.createdAt)}
                        {invite.expiresAt && (
                          <span className="text-ink-subtle">
                            {' '}&middot; Expires {formatShortDate(invite.expiresAt)}
                          </span>
                        )}
                      </p>
                    </div>

                    <div className="flex items-center gap-2">
                      <Button
                        variant="primary"
                        size="sm"
                        disabled={busy}
                        leadingIcon={<Check className="h-3.5 w-3.5" />}
                        onClick={() => void handleAcceptInvite(invite)}
                      >
                        {busy ? 'Working...' : 'Accept'}
                      </Button>
                      <Button
                        variant="secondary"
                        size="sm"
                        disabled={busy}
                        leadingIcon={<X className="h-3.5 w-3.5" />}
                        onClick={() => void handleRejectInvite(invite)}
                      >
                        Reject
                      </Button>
                    </div>
                  </li>
                )
              })}
            </ul>
          )}
        </Card>
      )}

      {/* Search, Filter & Sort Controls */}
      <Card className="space-y-4">
        <div className="grid grid-cols-1 gap-3 md:grid-cols-12">
          <div className="md:col-span-6">
            <Input
              label="Search shared workspaces"
              placeholder="Search by workspace name, owner, or description..."
              value={searchInput}
              onChange={(e) => setSearchInput(e.target.value)}
              leadingIcon={<Search className="h-4 w-4" />}
            />
          </div>

          <div className="md:col-span-3">
            <label
              htmlFor="shared-role-filter"
              className="mb-1.5 block text-xs font-medium text-ink-muted"
            >
              Filter by role
            </label>
            <select
              id="shared-role-filter"
              value={roleFilter}
              onChange={(e) =>
                setRoleFilter(
                  e.target.value as 'ALL' | 'ADMIN' | 'MEMBER' | 'VIEWER',
                )
              }
              className="min-h-9 w-full rounded-md border border-border bg-canvas px-3 py-2 text-xs text-ink focus:border-accent"
            >
              <option value="ALL">All roles</option>
              <option value="ADMIN">Admin</option>
              <option value="MEMBER">Editor (Member)</option>
              <option value="VIEWER">Viewer (Read-only)</option>
            </select>
          </div>

          <div className="md:col-span-3">
            <label
              htmlFor="shared-sort-order"
              className="mb-1.5 block text-xs font-medium text-ink-muted"
            >
              Sort by
            </label>
            <select
              id="shared-sort-order"
              value={sortOrder}
              onChange={(e) =>
                setSortOrder(
                  e.target.value as
                    | 'recently_shared'
                    | 'recently_updated'
                    | 'name',
                )
              }
              className="min-h-9 w-full rounded-md border border-border bg-canvas px-3 py-2 text-xs text-ink focus:border-accent"
            >
              <option value="recently_shared">Recently shared</option>
              <option value="recently_updated">Recently updated</option>
              <option value="name">Workspace name (A–Z)</option>
            </select>
          </div>
        </div>

        {/* Content Area: Loading / Error / Empty / Workspace Cards */}
        {isLoading ? (
          <div role="status" aria-live="polite" className="grid grid-cols-1 gap-4 md:grid-cols-2">
            <div className="h-44 animate-pulse rounded-lg border border-border bg-canvas/60" />
            <div className="h-44 animate-pulse rounded-lg border border-border bg-canvas/60" />
            <span className="sr-only">Loading shared workspaces...</span>
          </div>
        ) : isError ? (
          <div
            role="alert"
            className="flex flex-col items-start gap-3 rounded-md border border-red-500/40 bg-red-500/10 p-4 text-xs text-red-300"
          >
            <div className="flex items-center gap-2 font-medium">
              <AlertCircle className="h-4 w-4 shrink-0" aria-hidden="true" />
              <span>
                {error instanceof Error
                  ? error.message
                  : 'Failed to load shared workspaces.'}
              </span>
            </div>
            <Button
              variant="secondary"
              size="sm"
              leadingIcon={<RefreshCw className="h-3.5 w-3.5" />}
              onClick={() => void refetch()}
            >
              Retry
            </Button>
          </div>
        ) : sharedWorkspaces.length === 0 && (debouncedSearch || roleFilter !== 'ALL') ? (
          <EmptyState
            icon={<Search className="h-5 w-5" />}
            title="No matching shared workspaces"
            description="Try clearing your search query or switching the role filter."
            action={
              <Button
                variant="secondary"
                size="sm"
                onClick={() => {
                  setSearchInput('')
                  setDebouncedSearch('')
                  setRoleFilter('ALL')
                }}
              >
                Clear filters
              </Button>
            }
          />
        ) : sharedWorkspaces.length === 0 ? (
          <EmptyState
            icon={<FolderGit2 className="h-5 w-5" />}
            title="No workspaces shared with you yet"
            description="Workspaces shared by other developers will appear here."
            action={
              <Link
                to="/workspaces"
                className="inline-flex min-h-8 items-center gap-1.5 rounded-md bg-accent-strong px-3 py-1.5 text-xs font-medium text-white transition-colors hover:bg-sky-500"
              >
                Go to Workspaces
              </Link>
            }
          />
        ) : (
          <ul className="grid grid-cols-1 gap-4 md:grid-cols-2">
            {sharedWorkspaces.map((ws) => {
              const isViewer = ws.currentUserRole === 'VIEWER'
              return (
                <li
                  key={ws.id}
                  className="flex flex-col justify-between gap-4 rounded-lg border border-border bg-canvas/60 p-4 transition-colors hover:border-border-strong hover:bg-surface-elevated/40"
                >
                  <div className="space-y-3">
                    <div className="flex items-start justify-between gap-3">
                      <Link
                        to={`/workspaces/${encodeURIComponent(ws.id)}/editor`}
                        className="group min-w-0 flex-1 space-y-1"
                      >
                        <h2 className="truncate text-base font-semibold text-ink group-hover:text-accent">
                          {ws.name}
                        </h2>
                        <p className="line-clamp-2 text-xs leading-relaxed text-ink-muted">
                          {ws.description || 'No workspace description provided.'}
                        </p>
                      </Link>
                      <Badge variant={isViewer ? 'neutral' : 'accent'}>
                        {formatRoleLabel(ws.currentUserRole)}
                      </Badge>
                    </div>

                    <div className="flex flex-wrap items-center gap-3 text-[11px] text-ink-subtle">
                      <span className="inline-flex items-center gap-1.5 text-ink-muted">
                        <Avatar label={ws.ownerInitials} size="sm" />
                        <span>Owner: @{ws.ownerUsername}</span>
                      </span>
                      <span className="inline-flex items-center gap-1">
                        <Users className="h-3.5 w-3.5" aria-hidden="true" />
                        {ws.memberCount} {ws.memberCount === 1 ? 'member' : 'members'}
                      </span>
                      <span className="inline-flex items-center gap-1">
                        <FileCode2 className="h-3.5 w-3.5" aria-hidden="true" />
                        {ws.fileCount} {ws.fileCount === 1 ? 'file' : 'files'}
                      </span>
                    </div>

                    <div className="flex flex-wrap items-center gap-2 text-[11px] text-ink-subtle">
                      <span className="inline-flex items-center gap-1">
                        <Calendar className="h-3 w-3" aria-hidden="true" />
                        Shared {formatShortDate(ws.sharedAt)}
                      </span>
                      <span>&middot;</span>
                      <span className="inline-flex items-center gap-1">
                        <Clock className="h-3 w-3" aria-hidden="true" />
                        Updated {formatRelativeTime(ws.updatedAt)}
                      </span>
                      {ws.languages.map((lang) => (
                        <Badge key={lang} variant="neutral">
                          {lang}
                        </Badge>
                      ))}
                    </div>
                  </div>

                  <div className="flex flex-wrap items-center justify-between gap-2 border-t border-border/70 pt-3">
                    <div className="flex flex-wrap items-center gap-2">
                      <Link
                        to={`/workspaces/${encodeURIComponent(ws.id)}/editor`}
                        className="inline-flex min-h-8 items-center gap-1.5 rounded-md bg-accent-strong px-3 py-1.5 text-xs font-medium text-white transition-colors hover:bg-sky-500"
                      >
                        {isViewer ? (
                          <Eye className="h-3.5 w-3.5" aria-hidden="true" />
                        ) : (
                          <Code2 className="h-3.5 w-3.5" aria-hidden="true" />
                        )}
                        {isViewer ? 'View in Editor' : 'Open Editor'}
                      </Link>
                      <Link
                        to={`/workspaces/${encodeURIComponent(ws.id)}`}
                        className="inline-flex min-h-8 items-center gap-1.5 rounded-md border border-border bg-surface px-2.5 py-1.5 text-xs font-medium text-ink-muted transition-colors hover:border-border-strong hover:text-ink"
                      >
                        Details &amp; Members
                      </Link>
                    </div>

                    <Button
                      variant="ghost"
                      size="sm"
                      leadingIcon={<LogOut className="h-3.5 w-3.5" />}
                      onClick={() => {
                        setLeaveError(null)
                        setLeaveTarget(ws)
                      }}
                      className="text-red-400 hover:bg-red-500/10 hover:text-red-300"
                    >
                      Leave
                    </Button>
                  </div>
                </li>
              )
            })}
          </ul>
        )}
      </Card>

      <ConfirmDialog
        open={leaveTarget !== null}
        title="Leave Shared Workspace"
        description={
          leaveTarget
            ? `Are you sure you want to leave "${leaveTarget.name}"? You will immediately lose access until re-invited.`
            : ''
        }
        confirmLabel="Leave workspace"
        isPending={leaveWorkspaceMutation.isPending}
        errorMessage={leaveError}
        onConfirm={() => void handleConfirmLeave()}
        onClose={() => setLeaveTarget(null)}
      />
    </div>
  )
}
