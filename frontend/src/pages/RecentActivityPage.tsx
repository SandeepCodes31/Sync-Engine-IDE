import { useQueryClient } from '@tanstack/react-query'
import { AlertCircle, ChevronRight, Radio, RefreshCw } from 'lucide-react'
import { useCallback, useEffect, useMemo, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { ActivityDetailsDialog } from '../components/activity/ActivityDetailsDialog'
import { ActivityFilters } from '../components/activity/ActivityFilters'
import { ActivitySummary } from '../components/activity/ActivitySummary'
import { ActivityTimeline } from '../components/activity/ActivityTimeline'
import { Badge } from '../components/ui/Badge'
import { Button } from '../components/ui/Button'
import {
  activityKeys,
  useActivitySummaryQuery,
  useInfiniteActivityFeedQuery,
  useRealtimeActivityStream,
} from '../hooks/useActivity'
import { activityService, type ActivityQueryParams } from '../services/activityService'
import { ApiClientError } from '../services/apiClient'
import type {
  ActivityFilterState,
  ActivityItem,
  ActivitySummary as ActivitySummaryData,
} from '../types/activity'
import { notifyError, notifySuccess } from '../utils/toast'

const INITIAL_FILTERS: ActivityFilterState = {
  search: '',
  workspaceId: '',
  category: 'ALL',
  actorId: '',
  dateRange: 'all',
  fromDate: '',
  toDate: '',
  sort: 'newest',
}

const EMPTY_SUMMARY: ActivitySummaryData = {
  totalActivities: 0,
  activitiesToday: 0,
  activeWorkspaces: 0,
  collaboratorActivities: 0,
  categoryCounts: {},
  availableWorkspaces: [],
  availableActors: [],
}

function buildTargetRoute(item: ActivityItem): string | null {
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

export function RecentActivityPage() {
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const [filters, setFilters] = useState<ActivityFilterState>(INITIAL_FILTERS)
  const [debouncedSearch, setDebouncedSearch] = useState('')
  const [selectedItem, setSelectedItem] = useState<ActivityItem | null>(null)
  const [navigatingId, setNavigatingId] = useState<string | null>(null)
  const [navigationAlert, setNavigationAlert] = useState<string | null>(null)
  const [isRefreshing, setIsRefreshing] = useState(false)

  useEffect(() => {
    document.title = 'Sync Engine'
  }, [])

  useEffect(() => {
    const timer = setTimeout(() => {
      setDebouncedSearch(filters.search.trim())
    }, 200)
    return () => clearTimeout(timer)
  }, [filters.search])

  const queryParams = useMemo<Omit<ActivityQueryParams, 'page'>>(() => {
    const fromIso =
      filters.dateRange === 'custom' && filters.fromDate
        ? `${filters.fromDate}T00:00:00.000Z`
        : undefined
    const toIso =
      filters.dateRange === 'custom' && filters.toDate
        ? `${filters.toDate}T23:59:59.999Z`
        : undefined
    return {
      workspaceId: filters.workspaceId || undefined,
      actorId: filters.actorId || undefined,
      category: filters.category !== 'ALL' ? filters.category : undefined,
      dateRange: filters.dateRange !== 'custom' ? filters.dateRange : undefined,
      from: fromIso,
      to: toIso,
      search: debouncedSearch || undefined,
      sort: filters.sort,
      size: 20,
    }
  }, [filters, debouncedSearch])

  const hasActiveFilters = useMemo(
    () =>
      Boolean(
        filters.search.trim() ||
          filters.workspaceId ||
          filters.category !== 'ALL' ||
          filters.actorId ||
          filters.dateRange !== 'all' ||
          filters.sort !== 'newest',
      ),
    [filters],
  )

  const {
    data: summaryData,
    isLoading: isSummaryLoading,
    isFetching: isSummaryFetching,
    refetch: refetchSummary,
  } = useActivitySummaryQuery(filters.workspaceId || undefined)

  const {
    data: feedData,
    isLoading: isFeedLoading,
    isFetching: isFeedFetching,
    isError: isFeedError,
    error: feedError,
    hasNextPage,
    isFetchingNextPage,
    fetchNextPage,
    refetch: refetchFeed,
  } = useInfiniteActivityFeedQuery(queryParams)

  const { connectionState } = useRealtimeActivityStream(queryParams)

  const flattenedActivities = useMemo(() => {
    const seen = new Set<string>()
    const result: ActivityItem[] = []
    for (const page of feedData?.pages ?? []) {
      for (const item of page.activities) {
        if (!seen.has(item.id)) {
          seen.add(item.id)
          result.push(item)
        }
      }
    }
    return result
  }, [feedData?.pages])

  const handleResetFilters = useCallback(() => {
    setFilters(INITIAL_FILTERS)
    setDebouncedSearch('')
  }, [])

  const isRefreshActive = isRefreshing || isSummaryFetching || isFeedFetching

  const handleRefresh = useCallback(async () => {
    if (isRefreshActive) return
    setNavigationAlert(null)
    setIsRefreshing(true)
    try {
      const [summaryRes, feedRes] = await Promise.all([
        refetchSummary(),
        refetchFeed(),
      ])
      if (summaryRes.isError || feedRes.isError) {
        notifyError('Failed to refresh recent activity. Please try again.')
      } else {
        notifySuccess('Recent activity updated.', { toastId: 'recent-activity-refresh' })
      }
    } catch {
      notifyError('Failed to refresh recent activity. Please try again.')
    } finally {
      setIsRefreshing(false)
    }
  }, [isRefreshActive, refetchFeed, refetchSummary])

  const handleNavigate = useCallback(
    async (item: ActivityItem) => {
      const target = buildTargetRoute(item)
      if (!target) {
        setNavigationAlert(
          'This resource is no longer accessible because the workspace was deleted or left.',
        )
        return
      }
      setNavigationAlert(null)
      setNavigatingId(item.id)
      try {
        // Re-verify authorization on backend before navigating to any workspace resource
        await activityService.getDetail(item.id)
        setSelectedItem(null)
        navigate(target)
      } catch (err) {
        const apiErr = err instanceof ApiClientError ? err : null
        if (apiErr && (apiErr.status === 403 || apiErr.status === 404)) {
          setNavigationAlert(
            'You no longer have access to this workspace or resource.',
          )
          setSelectedItem(null)
          void queryClient.invalidateQueries({ queryKey: activityKeys.all })
        } else {
          setNavigationAlert(
            err instanceof Error
              ? err.message
              : 'Unable to open the selected activity resource.',
          )
        }
      } finally {
        setNavigatingId(null)
      }
    },
    [navigate, queryClient],
  )

  const summary = summaryData ?? EMPTY_SUMMARY

  return (
    <div className="space-y-6">
      <nav
        aria-label="Breadcrumb"
        className="flex items-center gap-1.5 text-xs text-ink-subtle"
      >
        <Link to="/dashboard" className="transition-colors hover:text-ink">
          Sync Engine
        </Link>
        <ChevronRight className="h-3.5 w-3.5" aria-hidden="true" />
        <span className="font-medium text-ink">Recent activity</span>
      </nav>

      <header className="flex flex-col gap-4 border-b border-border pb-6 sm:flex-row sm:items-end sm:justify-between">
        <div className="space-y-2">
          <div className="flex flex-wrap items-center gap-2">
            <Badge
              variant={connectionState === 'CONNECTED' ? 'accent' : 'neutral'}
              className={
                connectionState === 'CONNECTED'
                  ? 'border-emerald-500/30 bg-emerald-500/10 text-emerald-300'
                  : ''
              }
            >
              <span className="inline-flex items-center gap-1.5">
                <Radio className="h-3 w-3" aria-hidden="true" />
                {connectionState === 'CONNECTED' ? 'Live stream active' : 'Sync standby'}
              </span>
            </Badge>
          </div>
          <h1 className="text-2xl font-semibold tracking-tight text-ink">
            Recent activity
          </h1>
          <p className="text-sm text-ink-muted">
            Stay updated with edits, revisions, workspace changes, and collaboration activity across your projects.
          </p>
        </div>

        <div className="flex shrink-0 items-center gap-2">
          <Button
            type="button"
            variant="secondary"
            size="sm"
            disabled={isRefreshActive}
            leadingIcon={
              <RefreshCw
                className={`h-3.5 w-3.5 ${isRefreshActive ? 'animate-spin' : ''}`}
              />
            }
            onClick={() => void handleRefresh()}
          >
            {isRefreshActive ? 'Refreshing...' : 'Refresh'}
          </Button>
        </div>
      </header>

      {navigationAlert && (
        <div
          role="alert"
          className="flex items-center justify-between gap-3 rounded-md border border-amber-500/30 bg-amber-500/10 px-4 py-2.5 text-xs text-amber-200"
        >
          <span className="flex items-center gap-2">
            <AlertCircle className="h-4 w-4 shrink-0 text-amber-300" aria-hidden="true" />
            {navigationAlert}
          </span>
          <button
            type="button"
            onClick={() => setNavigationAlert(null)}
            className="text-amber-300 hover:text-amber-100"
          >
            Dismiss
          </button>
        </div>
      )}

      <ActivitySummary summary={summary} isLoading={isSummaryLoading} />

      <ActivityFilters
        filters={filters}
        availableWorkspaces={summary.availableWorkspaces}
        availableActors={summary.availableActors}
        hasActiveFilters={hasActiveFilters}
        onChange={setFilters}
        onReset={handleResetFilters}
      />

      <ActivityTimeline
        activities={flattenedActivities}
        isLoading={isFeedLoading}
        isError={isFeedError}
        errorMessage={feedError?.message ?? null}
        hasNextPage={Boolean(hasNextPage)}
        isFetchingNextPage={isFetchingNextPage}
        hasActiveFilters={hasActiveFilters}
        navigatingActivityId={navigatingId}
        onRetry={handleRefresh}
        onLoadMore={() => void fetchNextPage()}
        onResetFilters={handleResetFilters}
        onInspectItem={setSelectedItem}
        onNavigateItem={(item) => void handleNavigate(item)}
      />

      <ActivityDetailsDialog
        item={selectedItem}
        isNavigating={Boolean(selectedItem && navigatingId === selectedItem.id)}
        onClose={() => setSelectedItem(null)}
        onNavigate={(item) => void handleNavigate(item)}
      />
    </div>
  )
}
