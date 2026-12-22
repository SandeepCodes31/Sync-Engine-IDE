import { RotateCcw, Search } from 'lucide-react'
import type {
  ActivityActorFilterOption,
  ActivityDateRangePreset,
  ActivityFilterState,
  ActivitySortOrder,
  ActivityWorkspaceFilterOption,
} from '../../types/activity'
import { Button } from '../ui/Button'
import { Card } from '../ui/Card'
import { Input } from '../ui/Input'

interface ActivityFiltersProps {
  filters: ActivityFilterState
  availableWorkspaces: ActivityWorkspaceFilterOption[]
  availableActors: ActivityActorFilterOption[]
  hasActiveFilters: boolean
  onChange: (next: ActivityFilterState) => void
  onReset: () => void
}

const CATEGORY_OPTIONS = [
  { value: 'ALL', label: 'All activity' },
  { value: 'DOCUMENT', label: 'Documents' },
  { value: 'FILE', label: 'Files & folders' },
  { value: 'REVISION', label: 'Revisions' },
  { value: 'COLLABORATION', label: 'Collaboration' },
  { value: 'WORKSPACE', label: 'Workspace' },
  { value: 'SHARING', label: 'Sharing & membership' },
]

export function ActivityFilters({
  filters,
  availableWorkspaces,
  availableActors,
  hasActiveFilters,
  onChange,
  onReset,
}: ActivityFiltersProps) {
  const update = <K extends keyof ActivityFilterState>(
    key: K,
    value: ActivityFilterState[K],
  ) => {
    onChange({
      ...filters,
      [key]: value,
    })
  }

  return (
    <Card className="space-y-3 p-4">
      <div className="grid grid-cols-1 gap-3 md:grid-cols-2 xl:grid-cols-12">
        <div className="xl:col-span-4">
          <Input
            label="Search activity"
            aria-label="Search activity"
            placeholder="Search workspace, actor, or file..."
            value={filters.search}
            onChange={(e) => update('search', e.target.value)}
            leadingIcon={<Search className="h-4 w-4" />}
          />
        </div>

        <div className="xl:col-span-2">
          <label
            htmlFor="activity-workspace-filter"
            className="mb-1.5 block text-xs font-medium text-ink-muted"
          >
            Workspace
          </label>
          <select
            id="activity-workspace-filter"
            aria-label="Filter by workspace"
            value={filters.workspaceId}
            onChange={(e) => update('workspaceId', e.target.value)}
            className="w-full rounded-md border border-border bg-surface px-3 py-2 text-xs text-ink focus:border-accent focus:outline-none"
          >
            <option value="">All accessible workspaces</option>
            {availableWorkspaces.map((ws) => (
              <option key={ws.workspaceId} value={ws.workspaceId}>
                {ws.workspaceName}
              </option>
            ))}
          </select>
        </div>

        <div className="xl:col-span-2">
          <label
            htmlFor="activity-category-filter"
            className="mb-1.5 block text-xs font-medium text-ink-muted"
          >
            Event category
          </label>
          <select
            id="activity-category-filter"
            aria-label="Filter by event category"
            value={filters.category}
            onChange={(e) => update('category', e.target.value)}
            className="w-full rounded-md border border-border bg-surface px-3 py-2 text-xs text-ink focus:border-accent focus:outline-none"
          >
            {CATEGORY_OPTIONS.map((opt) => (
              <option key={opt.value} value={opt.value}>
                {opt.label}
              </option>
            ))}
          </select>
        </div>

        <div className="xl:col-span-2">
          <label
            htmlFor="activity-actor-filter"
            className="mb-1.5 block text-xs font-medium text-ink-muted"
          >
            Actor
          </label>
          <select
            id="activity-actor-filter"
            aria-label="Filter by actor"
            value={filters.actorId}
            onChange={(e) => update('actorId', e.target.value)}
            className="w-full rounded-md border border-border bg-surface px-3 py-2 text-xs text-ink focus:border-accent focus:outline-none"
          >
            <option value="">All members</option>
            {availableActors.map((actor) => (
              <option key={actor.userId} value={actor.userId}>
                @{actor.displayName}
              </option>
            ))}
          </select>
        </div>

        <div className="xl:col-span-2">
          <label
            htmlFor="activity-sort-order"
            className="mb-1.5 block text-xs font-medium text-ink-muted"
          >
            Sort order
          </label>
          <select
            id="activity-sort-order"
            aria-label="Sort activity order"
            value={filters.sort}
            onChange={(e) => update('sort', e.target.value as ActivitySortOrder)}
            className="w-full rounded-md border border-border bg-surface px-3 py-2 text-xs text-ink focus:border-accent focus:outline-none"
          >
            <option value="newest">Newest first</option>
            <option value="oldest">Oldest first</option>
          </select>
        </div>
      </div>

      <div className="flex flex-wrap items-end justify-between gap-3 border-t border-border pt-3">
        <div className="flex flex-wrap items-end gap-3">
          <div>
            <label
              htmlFor="activity-date-range"
              className="mb-1 block text-[11px] font-medium text-ink-subtle"
            >
              Date range
            </label>
            <select
              id="activity-date-range"
              aria-label="Filter by date range"
              value={filters.dateRange}
              onChange={(e) =>
                update('dateRange', e.target.value as ActivityDateRangePreset)
              }
              className="rounded-md border border-border bg-surface px-3 py-1.5 text-xs text-ink focus:border-accent focus:outline-none"
            >
              <option value="all">All time</option>
              <option value="today">Today</option>
              <option value="7d">Last 7 days</option>
              <option value="30d">Last 30 days</option>
              <option value="custom">Custom range</option>
            </select>
          </div>

          {filters.dateRange === 'custom' && (
            <>
              <div>
                <label
                  htmlFor="activity-from-date"
                  className="mb-1 block text-[11px] font-medium text-ink-subtle"
                >
                  From
                </label>
                <input
                  id="activity-from-date"
                  aria-label="From date"
                  type="date"
                  value={filters.fromDate}
                  onChange={(e) => update('fromDate', e.target.value)}
                  className="rounded-md border border-border bg-surface px-2.5 py-1.5 text-xs text-ink focus:border-accent focus:outline-none"
                />
              </div>
              <div>
                <label
                  htmlFor="activity-to-date"
                  className="mb-1 block text-[11px] font-medium text-ink-subtle"
                >
                  To
                </label>
                <input
                  id="activity-to-date"
                  aria-label="To date"
                  type="date"
                  value={filters.toDate}
                  onChange={(e) => update('toDate', e.target.value)}
                  className="rounded-md border border-border bg-surface px-2.5 py-1.5 text-xs text-ink focus:border-accent focus:outline-none"
                />
              </div>
            </>
          )}
        </div>

        {hasActiveFilters && (
          <Button
            type="button"
            variant="ghost"
            size="sm"
            leadingIcon={<RotateCcw className="h-3.5 w-3.5" />}
            onClick={onReset}
          >
            Reset filters
          </Button>
        )}
      </div>
    </Card>
  )
}
