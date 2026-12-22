import { Activity, AlertCircle, RefreshCw } from 'lucide-react'
import { useMemo } from 'react'
import { Link } from 'react-router-dom'
import type { ActivityItem as ActivityRecord } from '../../types/activity'
import { Button } from '../ui/Button'
import { Card } from '../ui/Card'
import { EmptyState } from '../ui/EmptyState'
import { ActivityItem } from './ActivityItem'

interface ActivityTimelineProps {
  activities: ActivityRecord[]
  isLoading: boolean
  isError: boolean
  errorMessage?: string | null
  hasNextPage: boolean
  isFetchingNextPage: boolean
  hasActiveFilters: boolean
  navigatingActivityId: string | null
  onRetry: () => void
  onLoadMore: () => void
  onResetFilters: () => void
  onInspectItem: (item: ActivityRecord) => void
  onNavigateItem: (item: ActivityRecord) => void
}

interface TimelineGroup {
  label: string
  items: ActivityRecord[]
}

function getBucketLabel(isoTimestamp: string): string {
  const date = new Date(isoTimestamp)
  if (Number.isNaN(date.getTime())) {
    return 'Earlier'
  }
  const now = new Date()
  const startOfToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const itemDay = new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime()
  const dayDiff = Math.floor((startOfToday - itemDay) / 86_400_000)

  if (dayDiff <= 0) return 'Today'
  if (dayDiff === 1) return 'Yesterday'
  if (dayDiff < 7) return 'Earlier this week'
  return 'Older'
}

export function ActivityTimeline({
  activities,
  isLoading,
  isError,
  errorMessage,
  hasNextPage,
  isFetchingNextPage,
  hasActiveFilters,
  navigatingActivityId,
  onRetry,
  onLoadMore,
  onResetFilters,
  onInspectItem,
  onNavigateItem,
}: ActivityTimelineProps) {
  const groups = useMemo<TimelineGroup[]>(() => {
    const grouped = new Map<string, ActivityRecord[]>()
    for (const item of activities) {
      const label = getBucketLabel(item.updatedAt || item.createdAt)
      const list = grouped.get(label)
      if (list) {
        list.push(item)
      } else {
        grouped.set(label, [item])
      }
    }
    return Array.from(grouped.entries()).map(([label, items]) => ({
      label,
      items,
    }))
  }, [activities])

  if (isLoading) {
    return (
      <div className="space-y-3" role="status" aria-label="Loading recent activity">
        {[1, 2, 3, 4].map((skeleton) => (
          <Card key={skeleton} className="space-y-2.5 p-4">
            <div className="flex items-center gap-3">
              <div className="h-9 w-9 animate-pulse rounded-full bg-surface-elevated" />
              <div className="flex-1 space-y-2">
                <div className="h-4 w-2/3 animate-pulse rounded bg-surface-elevated" />
                <div className="h-3 w-1/3 animate-pulse rounded bg-surface-elevated" />
              </div>
            </div>
          </Card>
        ))}
        <span className="sr-only">Loading activity feed...</span>
      </div>
    )
  }

  if (isError) {
    return (
      <div role="alert">
        <Card className="flex flex-col items-start justify-between gap-4 border-red-500/30 bg-red-500/10 p-5 sm:flex-row sm:items-center">
          <div className="flex items-start gap-3">
            <AlertCircle className="mt-0.5 h-5 w-5 shrink-0 text-red-400" aria-hidden="true" />
            <div>
              <p className="text-sm font-medium text-red-200">
                Unable to load recent activity
              </p>
              <p className="mt-0.5 text-xs text-red-300/80">
                {errorMessage || 'An unexpected server error occurred while fetching your activity timeline.'}
              </p>
            </div>
          </div>
          <Button
            type="button"
            variant="secondary"
            size="sm"
            leadingIcon={<RefreshCw className="h-3.5 w-3.5" />}
            onClick={onRetry}
          >
            Retry
          </Button>
        </Card>
      </div>
    )
  }

  if (activities.length === 0) {
    return (
      <Card>
        <EmptyState
          icon={<Activity className="h-5 w-5" />}
          title={hasActiveFilters ? 'No matching activity found' : 'No activity yet'}
          description={
            hasActiveFilters
              ? 'Try widening your date range, clearing search keywords, or resetting the category filters.'
              : 'Changes, revisions, and collaboration events from your workspaces will appear here.'
          }
          action={
            hasActiveFilters ? (
              <Button type="button" variant="secondary" size="sm" onClick={onResetFilters}>
                Reset filters
              </Button>
            ) : (
              <Link
                to="/workspaces"
                className="inline-flex items-center justify-center rounded-md border border-border-strong bg-surface-elevated px-3 py-1.5 text-xs font-medium text-ink transition-colors hover:border-accent/40 hover:text-accent"
              >
                Open Workspaces
              </Link>
            )
          }
        />
      </Card>
    )
  }

  return (
    <div className="space-y-6">
      {groups.map((group) => (
        <section key={group.label} aria-label={group.label} className="space-y-2.5">
          <div className="flex items-center gap-3">
            <h2 className="text-xs font-semibold tracking-wider text-ink-subtle uppercase">
              {group.label}
            </h2>
            <div className="h-px flex-1 bg-border" />
          </div>
          <div className="space-y-2.5">
            {group.items.map((item) => (
              <ActivityItem
                key={item.id}
                item={item}
                isNavigating={navigatingActivityId === item.id}
                onInspect={onInspectItem}
                onNavigate={onNavigateItem}
              />
            ))}
          </div>
        </section>
      ))}

      {hasNextPage && (
        <div className="flex justify-center pt-2">
          <Button
            type="button"
            variant="secondary"
            size="sm"
            disabled={isFetchingNextPage}
            onClick={onLoadMore}
          >
            {isFetchingNextPage ? 'Loading older activity...' : 'Load older activity'}
          </Button>
        </div>
      )}
    </div>
  )
}
