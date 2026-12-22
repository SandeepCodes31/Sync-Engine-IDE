import {
  AlertCircle,
  ArrowRight,
  Code2,
  FolderGit2,
  Plus,
  RefreshCw,
  Users,
} from 'lucide-react'
import { Link } from 'react-router-dom'
import { useWorkspacesQuery } from '../../hooks/useWorkspaces'
import { useAppStore } from '../../store/appStore'
import { formatShortDate } from '../../utils/date'
import { Badge } from '../ui/Badge'
import { Button } from '../ui/Button'
import { Card } from '../ui/Card'
import { EmptyState } from '../ui/EmptyState'

interface WorkspaceListSectionProps {
  className?: string
  title?: string
  subtitle?: string
  headingClassName?: string
  maxItems?: number
  viewAllTo?: string
  viewAllLabel?: string
}

export function WorkspaceListSection({
  className = '',
  title = 'Workspaces',
  subtitle = 'Your collaborative coding environments',
  headingClassName = 'text-sm font-semibold text-ink',
  maxItems,
  viewAllTo,
  viewAllLabel = 'View all workspaces',
}: WorkspaceListSectionProps) {
  const openModal = useAppStore((s) => s.openModal)
  const { data: workspaces, isLoading, isError, error, refetch } =
    useWorkspacesQuery()

  const normalizedWorkspaces = Array.isArray(workspaces) ? workspaces : []
  const workspaceCount = normalizedWorkspaces.length
  const visibleWorkspaces =
    maxItems !== undefined
      ? [...normalizedWorkspaces]
          .sort(
            (a, b) =>
              new Date(b.updatedAt).getTime() - new Date(a.updatedAt).getTime(),
          )
          .slice(0, maxItems)
      : normalizedWorkspaces

  return (
    <Card className={className}>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
        <div>
          <h2 className={headingClassName}>{title}</h2>
          <p className="text-xs text-ink-subtle">{subtitle}</p>
        </div>
        <div className="flex items-center gap-3">
          <Badge variant="neutral">
            {workspaceCount} {workspaceCount === 1 ? 'workspace' : 'workspaces'}
          </Badge>
          {viewAllTo && (
            <Link
              to={viewAllTo}
              className="inline-flex items-center gap-1 text-xs font-medium text-accent hover:underline"
            >
              {viewAllLabel}
              <ArrowRight className="h-3 w-3" aria-hidden="true" />
            </Link>
          )}
        </div>
      </div>

      {isLoading ? (
        <div
          role="status"
          aria-live="polite"
          className="space-y-3 py-4 text-xs text-ink-muted"
        >
          <div className="h-20 animate-pulse rounded-md border border-border bg-canvas/60" />
          <div className="h-20 animate-pulse rounded-md border border-border bg-canvas/60" />
          <span className="sr-only">Loading workspaces...</span>
        </div>
      ) : isError ? (
        <div
          role="alert"
          className="flex flex-col items-start gap-3 rounded-md border border-red-500/30 bg-red-500/10 p-4 text-xs text-red-300"
        >
          <div className="flex items-center gap-2 font-medium">
            <AlertCircle className="h-4 w-4 shrink-0" aria-hidden="true" />
            <span>
              {error instanceof Error
                ? error.message
                : 'Failed to load workspaces.'}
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
      ) : workspaceCount === 0 ? (
        <EmptyState
          icon={<FolderGit2 className="h-5 w-5" />}
          title="No workspaces yet"
          description="Create your first workspace to collaborate with team members."
          action={
            <Button
              variant="primary"
              size="sm"
              leadingIcon={<Plus className="h-3.5 w-3.5" />}
              onClick={() => openModal('create-workspace')}
            >
              Create workspace
            </Button>
          }
        />
      ) : (
        <ul className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          {visibleWorkspaces.map((workspace) => (
            <li
              key={workspace.id}
              className="flex h-full flex-col justify-between gap-3 rounded-md border border-border bg-canvas/60 p-4 transition-colors hover:border-border-strong hover:bg-surface-elevated/60"
            >
              <Link
                to={`/workspaces/${workspace.id}`}
                className="group space-y-1.5"
              >
                <div className="flex items-start justify-between gap-2">
                  <h3 className="truncate text-sm font-semibold text-ink group-hover:text-accent">
                    {workspace.name}
                  </h3>
                  <Badge
                    variant={
                      workspace.currentUserRole === 'OWNER'
                        ? 'accent'
                        : 'neutral'
                    }
                  >
                    {workspace.currentUserRole}
                  </Badge>
                </div>
                <p className="line-clamp-2 text-xs leading-relaxed text-ink-muted">
                  {workspace.description || 'No description provided.'}
                </p>
              </Link>

              <div className="flex flex-wrap items-center justify-between gap-2 border-t border-border/70 pt-2.5 text-[11px] text-ink-subtle">
                <span className="inline-flex items-center gap-1">
                  <Users className="h-3.5 w-3.5" aria-hidden="true" />
                  {workspace.memberCount}{' '}
                  {workspace.memberCount === 1 ? 'member' : 'members'}
                </span>
                <div className="flex items-center gap-2">
                  <Link
                    to={`/workspaces/${encodeURIComponent(workspace.id)}/editor`}
                    className="inline-flex min-h-7 items-center gap-1 rounded border border-border-strong bg-surface-elevated px-2 py-0.5 text-[11px] font-medium text-accent transition-colors hover:bg-border/60"
                  >
                    <Code2 className="h-3 w-3" aria-hidden="true" />
                    Editor
                  </Link>
                  <Link
                    to={`/workspaces/${workspace.id}`}
                    className="inline-flex min-h-7 items-center gap-1 text-[11px] font-medium text-ink-muted hover:text-ink"
                  >
                    Updated {formatShortDate(workspace.updatedAt)}
                    <ArrowRight className="h-3 w-3" aria-hidden="true" />
                  </Link>
                </div>
              </div>
            </li>
          ))}
        </ul>
      )}
    </Card>
  )
}
