import {
  AlertCircle,
  Bell,
  CheckCheck,
  RefreshCw,
} from 'lucide-react'
import { useState } from 'react'
import { useNavigate } from 'react-router-dom'
import {
  useMarkAllNotificationsReadMutation,
  useMarkNotificationReadMutation,
  useNotificationsQuery,
  useUnreadNotificationCountQuery,
} from '../../hooks/useSharing'
import { useAuthStore } from '../../store/authStore'
import type { NotificationItem } from '../../types/sharing'
import { formatRelativeTime } from '../../utils/date'
import { Badge } from '../ui/Badge'
import { Button } from '../ui/Button'
import { Dropdown } from '../ui/Dropdown'

function resolveDestination(notification: NotificationItem): string {
  switch (notification.type) {
    case 'WORKSPACE_INVITATION_RECEIVED':
    case 'WORKSPACE_INVITATION_REVOKED':
    case 'WORKSPACE_MEMBER_REMOVED':
    case 'WORKSPACE_DELETED':
      return '/shared'
    case 'WORKSPACE_SHARED':
    case 'WORKSPACE_MEMBER_ADDED':
    case 'WORKSPACE_INVITATION_ACCEPTED':
    case 'WORKSPACE_INVITATION_REJECTED':
    case 'WORKSPACE_MEMBER_ROLE_CHANGED':
    case 'WORKSPACE_MEMBER_LEFT':
      return notification.workspaceId
        ? `/workspaces/${encodeURIComponent(notification.workspaceId)}`
        : '/shared'
    case 'CHAT_MESSAGE_RECEIVED':
      return notification.workspaceId
        ? `/workspaces/${encodeURIComponent(notification.workspaceId)}/editor?panel=chat`
        : '/workspaces'
    default:
      return '/shared'
  }
}

export function NotificationCenter() {
  const navigate = useNavigate()
  const [unreadOnly, setUnreadOnly] = useState(false)
  const [menuOpen, setMenuOpen] = useState(false)
  const userId = useAuthStore((s) => s.user?.id ?? null)
  const accessToken = useAuthStore((s) => s.accessToken)
  const isAuthReady = Boolean(userId && accessToken)

  const { data: unreadData } = useUnreadNotificationCountQuery(isAuthReady)
  const {
    data: notificationPage,
    isLoading,
    isError,
    refetch,
  } = useNotificationsQuery(unreadOnly, isAuthReady && menuOpen)
  const markReadMutation = useMarkNotificationReadMutation()
  const markAllReadMutation = useMarkAllNotificationsReadMutation()

  const unreadCount = unreadData?.unreadCount ?? notificationPage?.unreadCount ?? 0
  const items = notificationPage?.items ?? []

  const handleOpenNotification = async (
    notification: NotificationItem,
    closeDropdown: () => void,
  ) => {
    if (!notification.read) {
      try {
        await markReadMutation.mutateAsync(notification.id)
      } catch {
        // Navigate safely even if mark-read hits transient error
      }
    }
    closeDropdown()
    navigate(resolveDestination(notification))
  }

  return (
    <Dropdown
      menuWidthClass="w-80 sm:w-96"
      onOpenChange={setMenuOpen}
      trigger={({ isOpen, toggle, controlsId }) => (
        <button
          type="button"
          onClick={toggle}
          aria-label={`Notifications${unreadCount > 0 ? ` (${unreadCount} unread)` : ''}`}
          aria-expanded={isOpen}
          aria-controls={controlsId}
          className="relative inline-flex min-h-8 min-w-8 items-center justify-center rounded-md border border-border bg-surface text-ink-muted transition-colors hover:border-border-strong hover:text-ink"
        >
          <Bell className="h-4 w-4" aria-hidden="true" />
          {unreadCount > 0 && (
            <span className="absolute -top-1.5 -right-1.5 flex h-4 min-w-4 items-center justify-center rounded-full bg-accent-strong px-1 font-mono text-[10px] font-semibold text-white">
              {unreadCount > 99 ? '99+' : unreadCount}
            </span>
          )}
        </button>
      )}
    >
      {(closeDropdown) => (
        <div className="space-y-3">
          <div className="flex items-center justify-between gap-2 border-b border-border pb-2">
            <div className="flex items-center gap-2">
              <p className="text-xs font-semibold text-ink">Notifications</p>
              {unreadCount > 0 && (
                <Badge variant="accent">{unreadCount} unread</Badge>
              )}
            </div>
            <div className="flex items-center gap-1.5">
              <button
                type="button"
                onClick={() => setUnreadOnly((prev) => !prev)}
                className="rounded px-1.5 py-0.5 text-[11px] font-medium text-ink-muted hover:bg-surface-elevated hover:text-ink"
              >
                {unreadOnly ? 'Show all' : 'Unread'}
              </button>
              {unreadCount > 0 && (
                <button
                  type="button"
                  disabled={markAllReadMutation.isPending}
                  onClick={() => void markAllReadMutation.mutateAsync()}
                  className="inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[11px] font-medium text-accent hover:bg-accent/10 disabled:opacity-50"
                >
                  <CheckCheck className="h-3 w-3" aria-hidden="true" />
                  Mark all read
                </button>
              )}
            </div>
          </div>

          {isLoading ? (
            <div className="space-y-2 py-2" role="status">
              <div className="h-12 animate-pulse rounded bg-canvas" />
              <div className="h-12 animate-pulse rounded bg-canvas" />
              <span className="sr-only">Loading notifications...</span>
            </div>
          ) : isError ? (
            <div
              role="alert"
              className="space-y-2 rounded-md border border-red-500/30 bg-red-500/10 p-3 text-xs text-red-300"
            >
              <div className="flex items-center gap-1.5">
                <AlertCircle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                <span>Failed to load notifications.</span>
              </div>
              <Button
                variant="secondary"
                size="sm"
                leadingIcon={<RefreshCw className="h-3 w-3" />}
                onClick={() => void refetch()}
              >
                Retry
              </Button>
            </div>
          ) : items.length === 0 ? (
            <p className="py-4 text-center text-xs text-ink-muted">
              {unreadOnly
                ? 'No unread notifications.'
                : 'No workspace sharing notifications yet.'}
            </p>
          ) : (
            <ul className="max-h-80 divide-y divide-border overflow-y-auto">
              {items.map((item) => (
                <li key={item.id}>
                  <button
                    type="button"
                    onClick={() => void handleOpenNotification(item, closeDropdown)}
                    className={`flex w-full flex-col gap-1 px-2 py-2.5 text-left transition-colors hover:bg-surface-elevated ${
                      item.read ? 'opacity-75' : 'bg-accent/5'
                    }`}
                  >
                    <div className="flex items-center justify-between gap-2">
                      <span className="flex items-center gap-1.5 text-xs font-semibold text-ink">
                        {!item.read && (
                          <span
                            aria-label="Unread notification"
                            className="h-1.5 w-1.5 shrink-0 rounded-full bg-accent"
                          />
                        )}
                        {item.title}
                      </span>
                      <span className="shrink-0 text-[10px] text-ink-subtle">
                        {formatRelativeTime(item.createdAt)}
                      </span>
                    </div>
                    <p className="text-xs leading-relaxed text-ink-muted">
                      {item.message}
                    </p>
                    {(item.workspaceName || item.actorUsername) && (
                      <div className="flex flex-wrap items-center gap-2 pt-0.5 text-[10px] text-ink-subtle">
                        {item.workspaceName && (
                          <span className="truncate font-medium text-ink-muted">
                            {item.workspaceName}
                          </span>
                        )}
                        {item.actorUsername && (
                          <span className="font-mono">@{item.actorUsername}</span>
                        )}
                      </div>
                    )}
                  </button>
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
    </Dropdown>
  )
}
