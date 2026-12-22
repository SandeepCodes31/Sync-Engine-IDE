import { ArrowUpRight, Clock, FolderGit2, Layers, User } from 'lucide-react'
import type { ActivityItem } from '../../types/activity'
import { Avatar } from '../ui/Avatar'
import { Badge } from '../ui/Badge'
import { Button } from '../ui/Button'
import { Dialog } from '../ui/Dialog'
import { formatExactTimestamp, resolveNavigationLabel } from './activityFormatters'

interface ActivityDetailsDialogProps {
  item: ActivityItem | null
  isNavigating?: boolean
  onClose: () => void
  onNavigate: (item: ActivityItem) => void
}

export function ActivityDetailsDialog({
  item,
  isNavigating = false,
  onClose,
  onNavigate,
}: ActivityDetailsDialogProps) {
  if (!item) {
    return null
  }

  const navLabel = resolveNavigationLabel(item)
  const metaEntries = Object.entries(item.metadata ?? {}).filter(
    ([, val]) => val !== null && val !== undefined && String(val).trim() !== '',
  )

  return (
    <Dialog open={Boolean(item)} title="Activity details" onClose={onClose}>
      <div className="space-y-4">
        <div className="flex items-start gap-3 rounded-lg border border-border bg-canvas/70 p-3">
          <Avatar label={item.actorAvatarInitials || item.actorDisplayName} size="md" />
          <div className="min-w-0 space-y-1">
            <p className="text-sm font-medium text-ink">{item.description}</p>
            <div className="flex flex-wrap items-center gap-2 text-xs text-ink-muted">
              <Badge variant="accent">{item.eventType}</Badge>
              <span>Category: {item.category}</span>
            </div>
          </div>
        </div>

        <dl className="grid grid-cols-1 gap-3 rounded-lg border border-border bg-surface p-3.5 text-xs sm:grid-cols-2">
          <div>
            <dt className="flex items-center gap-1.5 text-ink-subtle">
              <User className="h-3.5 w-3.5" aria-hidden="true" />
              Actor
            </dt>
            <dd className="mt-0.5 font-medium text-ink">@{item.actorDisplayName}</dd>
          </div>
          <div>
            <dt className="flex items-center gap-1.5 text-ink-subtle">
              <FolderGit2 className="h-3.5 w-3.5" aria-hidden="true" />
              Workspace
            </dt>
            <dd className="mt-0.5 font-medium text-ink">{item.workspaceName}</dd>
          </div>
          {item.resourceName && (
            <div>
              <dt className="flex items-center gap-1.5 text-ink-subtle">
                <Layers className="h-3.5 w-3.5" aria-hidden="true" />
                Resource
              </dt>
              <dd className="mt-0.5 font-mono text-ink">
                {item.previousResourceName
                  ? `${item.previousResourceName} -> ${item.resourceName}`
                  : item.resourceName}
              </dd>
            </div>
          )}
          <div>
            <dt className="flex items-center gap-1.5 text-ink-subtle">
              <Clock className="h-3.5 w-3.5" aria-hidden="true" />
              Created at
            </dt>
            <dd className="mt-0.5 text-ink">{formatExactTimestamp(item.createdAt)}</dd>
          </div>
          {item.updatedAt && item.updatedAt !== item.createdAt && (
            <div className="sm:col-span-2">
              <dt className="text-ink-subtle">Last aggregated edit</dt>
              <dd className="mt-0.5 text-ink">{formatExactTimestamp(item.updatedAt)}</dd>
            </div>
          )}
        </dl>

        {metaEntries.length > 0 && (
          <div className="space-y-1.5">
            <p className="text-xs font-medium text-ink-muted">Event metadata</p>
            <div className="flex flex-wrap gap-2">
              {metaEntries.map(([key, value]) => (
                <span
                  key={key}
                  className="rounded border border-border bg-canvas px-2 py-1 font-mono text-[11px] text-ink-muted"
                >
                  {key}: <span className="text-ink">{String(value)}</span>
                </span>
              ))}
            </div>
          </div>
        )}

        <div className="flex justify-end gap-2 pt-2">
          <Button type="button" variant="secondary" size="sm" onClick={onClose}>
            Close
          </Button>
          {navLabel && (
            <Button
              type="button"
              variant="primary"
              size="sm"
              disabled={isNavigating}
              leadingIcon={<ArrowUpRight className="h-3.5 w-3.5" />}
              onClick={() => onNavigate(item)}
            >
              {navLabel}
            </Button>
          )}
        </div>
      </div>
    </Dialog>
  )
}
