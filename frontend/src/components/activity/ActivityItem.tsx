import {
  ArrowUpRight,
  Edit3,
  FileCode2,
  FolderGit2,
  History,
  Info,
  Share2,
  Users,
} from 'lucide-react'
import type {
  ActivityItem as ActivityRecord,
  WorkspaceActivityCategory,
} from '../../types/activity'
import { formatRelativeTime } from '../../utils/date'
import { Avatar } from '../ui/Avatar'
import { Badge } from '../ui/Badge'
import { formatExactTimestamp, resolveNavigationLabel } from './activityFormatters'

interface ActivityItemProps {
  item: ActivityRecord
  isNavigating?: boolean
  onInspect: (item: ActivityRecord) => void
  onNavigate: (item: ActivityRecord) => void
}

function categoryMeta(category: WorkspaceActivityCategory): {
  label: string
  badgeVariant: 'accent' | 'neutral'
  badgeClass?: string
  iconClass: string
  Icon: typeof Edit3
} {
  switch (category) {
    case 'DOCUMENT':
      return {
        label: 'Document',
        badgeVariant: 'accent',
        iconClass: 'border-accent/30 bg-accent-soft text-accent',
        Icon: Edit3,
      }
    case 'FILE':
      return {
        label: 'File & Folder',
        badgeVariant: 'neutral',
        iconClass: 'border-sky-500/30 bg-sky-500/10 text-sky-400',
        Icon: FileCode2,
      }
    case 'REVISION':
      return {
        label: 'Revision',
        badgeVariant: 'neutral',
        badgeClass: 'border-amber-500/30 bg-amber-500/10 text-amber-300',
        iconClass: 'border-amber-500/30 bg-amber-500/10 text-amber-300',
        Icon: History,
      }
    case 'SHARING':
      return {
        label: 'Sharing',
        badgeVariant: 'neutral',
        badgeClass: 'border-emerald-500/30 bg-emerald-500/10 text-emerald-400',
        iconClass: 'border-emerald-500/30 bg-emerald-500/10 text-emerald-400',
        Icon: Share2,
      }
    case 'COLLABORATION':
      return {
        label: 'Collaboration',
        badgeVariant: 'accent',
        iconClass: 'border-violet-500/30 bg-violet-500/10 text-violet-300',
        Icon: Users,
      }
    case 'WORKSPACE':
    default:
      return {
        label: 'Workspace',
        badgeVariant: 'neutral',
        iconClass: 'border-border-strong bg-surface-elevated text-ink-muted',
        Icon: FolderGit2,
      }
  }
}

export function ActivityItem({
  item,
  isNavigating = false,
  onInspect,
  onNavigate,
}: ActivityItemProps) {
  const meta = categoryMeta(item.category)
  const CategoryIcon = meta.Icon
  const navLabel = resolveNavigationLabel(item)
  const displayTime = item.updatedAt || item.createdAt
  const exactTimestamp = formatExactTimestamp(displayTime)
  const opCount =
    typeof item.metadata?.operationCount === 'number'
      ? item.metadata.operationCount
      : null

  return (
    <article
      aria-label={item.description}
      className="group flex flex-col gap-3 rounded-lg border border-border bg-surface p-4 transition-colors hover:border-border-strong sm:flex-row sm:items-start sm:justify-between"
    >
      <div className="flex min-w-0 items-start gap-3">
        <div className="relative shrink-0">
          <Avatar label={item.actorAvatarInitials || item.actorDisplayName} size="md" />
          <span
            className={`absolute -right-1 -bottom-1 flex h-5 w-5 items-center justify-center rounded-full border ${meta.iconClass}`}
            aria-hidden="true"
          >
            <CategoryIcon className="h-2.5 w-2.5" />
          </span>
        </div>

        <div className="min-w-0 space-y-1.5">
          <div className="flex flex-wrap items-center gap-2">
            <p className="text-sm leading-snug text-ink">{item.description}</p>
          </div>

          <div className="flex flex-wrap items-center gap-2 text-xs text-ink-muted">
            <Badge variant={meta.badgeVariant} className={meta.badgeClass}>
              {meta.label}
            </Badge>
            <span className="inline-flex items-center gap-1 rounded border border-border bg-canvas/70 px-2 py-0.5 text-[11px] font-medium text-ink">
              <FolderGit2 className="h-3 w-3 text-ink-subtle" aria-hidden="true" />
              <span className="max-w-44 truncate">{item.workspaceName}</span>
            </span>

            {item.resourceName &&
              item.resourceType !== 'WORKSPACE' &&
              item.resourceType !== 'ROOM' && (
                <span className="inline-flex max-w-48 items-center gap-1 truncate rounded border border-border bg-canvas/70 px-2 py-0.5 font-mono text-[11px] text-ink-muted">
                  {item.previousResourceName
                    ? `${item.previousResourceName} -> ${item.resourceName}`
                    : item.resourceName}
                </span>
              )}

            {item.eventType === 'DOCUMENT_EDITED' && opCount && opCount > 1 && (
              <span className="font-mono text-[11px] text-ink-subtle">
                {opCount} changes
              </span>
            )}

            <time
              dateTime={displayTime}
              title={exactTimestamp}
              className="text-[11px] text-ink-subtle underline decoration-border decoration-dotted underline-offset-2"
            >
              {formatRelativeTime(displayTime)}
            </time>
          </div>
        </div>
      </div>

      <div className="flex shrink-0 flex-wrap items-center gap-2 sm:pl-2">
        <button
          type="button"
          onClick={() => onInspect(item)}
          className="inline-flex items-center gap-1 rounded-md border border-border bg-surface-elevated px-2.5 py-1.5 text-xs font-medium text-ink-muted transition-colors hover:border-border-strong hover:text-ink"
        >
          <Info className="h-3.5 w-3.5" aria-hidden="true" />
          Details
        </button>

        {navLabel && (
          <button
            type="button"
            disabled={isNavigating}
            onClick={() => onNavigate(item)}
            className="inline-flex items-center gap-1 rounded-md border border-accent/30 bg-accent-soft px-2.5 py-1.5 text-xs font-medium text-accent transition-colors hover:bg-accent/20 disabled:opacity-50"
          >
            {navLabel}
            <ArrowUpRight className="h-3.5 w-3.5" aria-hidden="true" />
          </button>
        )}
      </div>
    </article>
  )
}
