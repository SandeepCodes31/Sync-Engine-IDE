import {
  Activity,
  AlertCircle,
  ArrowRight,
  Clock,
  FolderGit2,
  FolderKey,
  Layers,
  Plus,
  RefreshCw,
  Share2,
  Users,
} from 'lucide-react'
import { useEffect, useMemo, useState } from 'react'
import { Link, useLocation } from 'react-router-dom'
import { formatExactTimestamp } from '../components/activity/activityFormatters'
import { Badge } from '../components/ui/Badge'
import { Button } from '../components/ui/Button'
import { Card } from '../components/ui/Card'
import { EmptyState } from '../components/ui/EmptyState'
import { WorkspaceListSection } from '../components/workspace/WorkspaceListSection'
import { useInfiniteActivityFeedQuery } from '../hooks/useActivity'
import { useWorkspacesQuery } from '../hooks/useWorkspaces'
import { useAppStore } from '../store/appStore'
import { useAuthStore } from '../store/authStore'
import type { ActivityItem } from '../types/activity'
import { formatRelativeTime, formatShortDate, getIndianTimeGreeting } from '../utils/date'

interface LocationState {
  bannerMessage?: string
}

function resolveActivityTarget(item: ActivityItem): string | null {
  if (item.eventType === 'WORKSPACE_DELETED' || item.eventType === 'MEMBER_LEFT') {
    return null
  }
  const encodedWsId = encodeURIComponent(item.workspaceId)
  if (item.category === 'REVISION' && item.resourceId) {
    return `/workspaces/${encodedWsId}/editor?fileId=${encodeURIComponent(item.resourceId)}&panel=revisions`
  }
  if (
    item.resourceId &&
    (item.category === 'DOCUMENT' ||
      (item.category === 'FILE' &&
        item.resourceType === 'FILE' &&
        item.eventType !== 'FILE_DELETED'))
  ) {
    return `/workspaces/${encodedWsId}/editor?fileId=${encodeURIComponent(item.resourceId)}`
  }
  if (item.category === 'SHARING' || item.category === 'WORKSPACE') {
    return `/workspaces/${encodedWsId}`
  }
  return `/workspaces/${encodedWsId}/editor`
}

export function DashboardPage() {
  const openModal = useAppStore((s) => s.openModal)
  const user = useAuthStore((s) => s.user)
  const location = useLocation()
  const state = (location.state as LocationState | null) ?? null
  const [greeting, setGreeting] = useState(() => getIndianTimeGreeting())

  const {
    data: workspaces,
    isLoading: isWorkspacesLoading,
    isError: isWorkspacesError,
  } = useWorkspacesQuery()

  const {
    data: activityFeedData,
    isLoading: isActivityLoading,
    isError: isActivityError,
    error: activityError,
    refetch: refetchActivity,
  } = useInfiniteActivityFeedQuery({ sort: 'newest', size: 5 })

  useEffect(() => {
    document.title = 'Sync Engine'
  }, [])

  useEffect(() => {
    const refreshGreeting = () => {
      const next = getIndianTimeGreeting()
      setGreeting((prev) => (prev === next ? prev : next))
    }
    const intervalId = window.setInterval(refreshGreeting, 30_000)
    const handleVisibility = () => {
      if (document.visibilityState === 'visible') {
        refreshGreeting()
      }
    }
    document.addEventListener('visibilitychange', handleVisibility)
    return () => {
      window.clearInterval(intervalId)
      document.removeEventListener('visibilitychange', handleVisibility)
    }
  }, [])

  const displayName = user?.displayName?.trim() || user?.username || 'Developer'

  const sortedWorkspaces = useMemo(() => {
    if (!Array.isArray(workspaces)) return []
    return [...workspaces].sort(
      (a, b) => new Date(b.updatedAt).getTime() - new Date(a.updatedAt).getTime(),
    )
  }, [workspaces])

  const recentWorkspace = sortedWorkspaces[0] ?? null

  const overviewMetrics = useMemo(() => {
    if (isWorkspacesError) {
      return []
    }
    const totalCount = sortedWorkspaces.length
    const ownedCount = sortedWorkspaces.filter(
      (w) => w.currentUserRole === 'OWNER',
    ).length
    const sharedCount = sortedWorkspaces.filter(
      (w) => w.currentUserRole !== 'OWNER',
    ).length

    return [
      {
        id: 'total-workspaces',
        label: 'Total Workspaces',
        value: isWorkspacesLoading ? '—' : String(totalCount),
        detail: 'Accessible environments',
        icon: Layers,
      },
      {
        id: 'owned-workspaces',
        label: 'Owned Workspaces',
        value: isWorkspacesLoading ? '—' : String(ownedCount),
        detail: 'Created by you',
        icon: FolderKey,
      },
      {
        id: 'shared-workspaces',
        label: 'Shared Workspaces',
        value: isWorkspacesLoading ? '—' : String(sharedCount),
        detail: 'Collaborating with others',
        icon: Share2,
      },
    ]
  }, [isWorkspacesError, isWorkspacesLoading, sortedWorkspaces])

  const recentActivities = useMemo(() => {
    const firstPage = activityFeedData?.pages?.[0]
    if (!firstPage || !Array.isArray(firstPage.activities)) {
      return []
    }
    return firstPage.activities.slice(0, 5)
  }, [activityFeedData?.pages])

  return (
    <div className="space-y-6">
      {/* SECTION A — Welcome Header */}
      <section className="flex flex-col gap-4 border-b border-border pb-6 sm:flex-row sm:items-end sm:justify-between">
        <div className="space-y-2">
          <div className="flex flex-wrap items-center gap-2">
            <Badge variant="accent">Collaborative IDE</Badge>
          </div>
          <h1 className="text-2xl font-semibold tracking-tight text-ink">
            {greeting}, {displayName}
          </h1>
          <p className="text-sm text-ink-muted">Pick up where you left off.</p>
        </div>

        <div className="flex items-center">
          <Button
            variant="primary"
            leadingIcon={<Plus className="h-4 w-4" />}
            onClick={() => openModal('create-workspace')}
          >
            Create workspace
          </Button>
        </div>
      </section>

      {state?.bannerMessage && (
        <div
          role="status"
          className="rounded-md border border-emerald-500/30 bg-emerald-500/10 px-4 py-2.5 text-xs text-emerald-300"
        >
          {state.bannerMessage}
        </div>
      )}

      {/* SECTION B — Collaboration & Platform Statistics */}
      {overviewMetrics.length > 0 && (
        <section aria-labelledby="workspace-overview-heading" className="space-y-2.5">
          <div className="flex items-center justify-between gap-2">
            <h2
              id="workspace-overview-heading"
              className="text-xs font-semibold uppercase tracking-wider text-accent"
            >
              Your Workspace Overview
            </h2>
          </div>

          <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
            {overviewMetrics.map((metric) => {
              const Icon = metric.icon
              return (
                <div
                  key={metric.id}
                  className="flex items-center justify-between gap-3 rounded-lg border border-border bg-surface px-4 py-3"
                >
                  <div className="min-w-0 space-y-0.5">
                    <p className="text-xs font-medium text-ink-muted">
                      {metric.label}
                    </p>
                    <p className="text-xl font-semibold tabular-nums tracking-tight text-ink">
                      {metric.value}
                    </p>
                    <p className="truncate text-[11px] text-ink-subtle">
                      {metric.detail}
                    </p>
                  </div>
                  <span
                    className="flex h-8 w-8 shrink-0 items-center justify-center rounded-md border border-border bg-surface-elevated text-ink-muted"
                    aria-hidden="true"
                  >
                    <Icon className="h-4 w-4" />
                  </span>
                </div>
              )
            })}
          </div>
        </section>
      )}

      {/* SECTION C — Continue Working */}
      <section aria-labelledby="continue-working-heading">
        <Card className="border-border-strong">
          {isWorkspacesLoading ? (
            <div role="status" aria-live="polite" className="space-y-2.5 py-1">
              <div className="h-4 w-32 animate-pulse rounded bg-canvas/80" />
              <div className="h-6 w-64 animate-pulse rounded bg-canvas/80" />
              <span className="sr-only">Loading recent workspace...</span>
            </div>
          ) : recentWorkspace ? (
            <div className="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
              <div className="min-w-0 space-y-2">
                <div className="flex flex-wrap items-center gap-2">
                  <span
                    id="continue-working-heading"
                    className="text-xs font-semibold uppercase tracking-wider text-accent"
                  >
                    Continue working
                  </span>
                  <Badge
                    variant={
                      recentWorkspace.currentUserRole === 'OWNER'
                        ? 'accent'
                        : 'neutral'
                    }
                  >
                    {recentWorkspace.currentUserRole}
                  </Badge>
                </div>

                <div>
                  <h2 className="truncate text-lg font-semibold tracking-tight text-ink">
                    {recentWorkspace.name}
                  </h2>
                  <p className="mt-0.5 line-clamp-1 text-xs text-ink-muted">
                    {recentWorkspace.description || 'Open editor to resume collaborative coding.'}
                  </p>
                </div>

                <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-ink-subtle">
                  <span className="inline-flex items-center gap-1.5">
                    <Users className="h-3.5 w-3.5" aria-hidden="true" />
                    {recentWorkspace.memberCount}{' '}
                    {recentWorkspace.memberCount === 1 ? 'member' : 'members'}
                  </span>
                  <span
                    className="inline-flex items-center gap-1.5"
                    title={formatExactTimestamp(recentWorkspace.updatedAt)}
                  >
                    <Clock className="h-3.5 w-3.5" aria-hidden="true" />
                    Updated {formatRelativeTime(recentWorkspace.updatedAt)} (
                    {formatShortDate(recentWorkspace.updatedAt)})
                  </span>
                </div>
              </div>

              <div className="flex flex-wrap items-center gap-2.5 sm:shrink-0">
                <Link
                  to={`/workspaces/${encodeURIComponent(recentWorkspace.id)}`}
                  className="inline-flex h-9 items-center justify-center rounded-md border border-border-strong bg-surface-elevated px-3.5 text-xs font-medium text-ink transition-colors hover:bg-border/60"
                >
                  Workspace details
                </Link>
                <Link
                  to={`/workspaces/${encodeURIComponent(recentWorkspace.id)}/editor`}
                  className="inline-flex h-9 items-center justify-center gap-1.5 rounded-md bg-accent-strong px-4 text-xs font-medium text-white transition-colors hover:bg-accent"
                >
                  Open Workspace
                  <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
                </Link>
              </div>
            </div>
          ) : (
            <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
              <div className="space-y-1">
                <p
                  id="continue-working-heading"
                  className="text-xs font-semibold uppercase tracking-wider text-ink-subtle"
                >
                  Continue working
                </p>
                <h2 className="text-sm font-semibold text-ink">
                  No recent workspace yet
                </h2>
                <p className="text-xs text-ink-muted">
                  Create a new workspace or browse shared repositories to start collaborating.
                </p>
              </div>
              <div className="flex flex-wrap items-center gap-2">
                <Button
                  variant="primary"
                  size="sm"
                  leadingIcon={<Plus className="h-3.5 w-3.5" />}
                  onClick={() => openModal('create-workspace')}
                >
                  Create workspace
                </Button>
                <Link
                  to="/workspaces"
                  className="inline-flex h-8 items-center gap-1 rounded-md border border-border-strong bg-surface-elevated px-3 text-xs font-medium text-ink transition-colors hover:bg-border/60"
                >
                  All workspaces
                  <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
                </Link>
              </div>
            </div>
          )}
        </Card>
      </section>

      {/* SECTION D & SECTION E — Recent Workspaces (Card design preserved) & Recent Activity */}
      <div className="grid grid-cols-1 gap-6 lg:grid-cols-3">
        <WorkspaceListSection
          className="lg:col-span-2"
          title="Recent workspaces"
          subtitle="Your most recently updated collaborative environments"
          headingClassName="text-lg font-bold tracking-tight text-ink"
          maxItems={4}
          viewAllTo="/workspaces"
          viewAllLabel="View all workspaces"
        />

        <Card>
          <div className="mb-4 flex items-center justify-between gap-2">
            <div>
              <h2 className="text-lg font-bold tracking-tight text-ink">
                Recent activity
              </h2>
              <p className="text-xs text-ink-subtle">
                Latest edits, revisions &amp; collaboration
              </p>
            </div>
            <Link
              to="/activity"
              className="inline-flex items-center gap-1 text-xs font-medium text-accent hover:underline"
            >
              View all activity
              <ArrowRight className="h-3 w-3" aria-hidden="true" />
            </Link>
          </div>

          {isActivityLoading ? (
            <div role="status" aria-live="polite" className="space-y-3 py-2">
              <div className="h-12 animate-pulse rounded-md border border-border bg-canvas/60" />
              <div className="h-12 animate-pulse rounded-md border border-border bg-canvas/60" />
              <div className="h-12 animate-pulse rounded-md border border-border bg-canvas/60" />
              <span className="sr-only">Loading recent activity...</span>
            </div>
          ) : isActivityError ? (
            <div
              role="alert"
              className="flex flex-col items-start gap-3 rounded-md border border-red-500/30 bg-red-500/10 p-3.5 text-xs text-red-300"
            >
              <div className="flex items-center gap-2 font-medium">
                <AlertCircle className="h-4 w-4 shrink-0" aria-hidden="true" />
                <span>
                  {activityError instanceof Error
                    ? activityError.message
                    : 'Unable to load recent activity.'}
                </span>
              </div>
              <Button
                variant="secondary"
                size="sm"
                leadingIcon={<RefreshCw className="h-3.5 w-3.5" />}
                onClick={() => void refetchActivity()}
              >
                Retry
              </Button>
            </div>
          ) : recentActivities.length === 0 ? (
            <EmptyState
              icon={<Activity className="h-5 w-5" />}
              title="No recent activity yet"
              description="Workspace updates, file edits, revisions, and collaboration events will appear here."
            />
          ) : (
            <ul className="divide-y divide-border">
              {recentActivities.map((item) => {
                const timestamp = item.updatedAt || item.createdAt
                const targetRoute = resolveActivityTarget(item)
                return (
                  <li key={item.id} className="py-3 first:pt-0 last:pb-0">
                    <div className="flex items-start justify-between gap-2.5">
                      <div className="min-w-0 space-y-1">
                        <p className="text-xs leading-relaxed text-ink">
                          {item.description}
                        </p>
                        <div className="flex flex-wrap items-center gap-x-2 gap-y-1 text-[11px] text-ink-subtle">
                          {item.workspaceName && (
                            <span className="inline-flex items-center gap-1 truncate text-ink-muted">
                              <FolderGit2 className="h-3 w-3 shrink-0" aria-hidden="true" />
                              {item.workspaceName}
                            </span>
                          )}
                          {item.resourceName && (
                            <span className="truncate font-mono text-ink-subtle">
                              {item.resourceName}
                            </span>
                          )}
                        </div>
                      </div>

                      <div className="flex shrink-0 flex-col items-end gap-1">
                        <time
                          dateTime={timestamp}
                          title={formatExactTimestamp(timestamp)}
                          className="whitespace-nowrap text-[11px] text-ink-subtle"
                        >
                          {formatRelativeTime(timestamp)}
                        </time>
                        {targetRoute && (
                          <Link
                            to={targetRoute}
                            className="text-[11px] font-medium text-accent hover:underline"
                          >
                            Open
                          </Link>
                        )}
                      </div>
                    </div>
                  </li>
                )
              })}
            </ul>
          )}
        </Card>
      </div>
    </div>
  )
}
