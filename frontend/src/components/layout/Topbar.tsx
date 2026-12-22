import { LogOut, Menu, Search, Settings } from 'lucide-react'
import { useState } from 'react'
import { useLocation, useNavigate } from 'react-router-dom'
import { defaultOfflineCoordinator } from '../../offline'
import { authService } from '../../services/authService'
import { useAppStore } from '../../store/appStore'
import { useAuthStore } from '../../store/authStore'
import { NotificationCenter } from '../notifications/NotificationCenter'
import { Avatar } from '../ui/Avatar'
import { ConfirmDialog } from '../ui/ConfirmDialog'
import { Dropdown } from '../ui/Dropdown'

const ROUTE_TITLES: Record<string, string> = {
  '/': 'Dashboard',
  '/dashboard': 'Dashboard',
  '/workspaces': 'Workspaces',
  '/shared': 'Shared with me',
  '/activity': 'Recent activity',
  '/settings': 'Settings',
  '/docs': 'Help & Docs',
}

export function Topbar() {
  const { pathname } = useLocation()
  const navigate = useNavigate()
  const isMobileSidebarOpen = useAppStore((s) => s.isMobileSidebarOpen)
  const toggleMobileSidebar = useAppStore((s) => s.toggleMobileSidebar)
  const openModal = useAppStore((s) => s.openModal)
  const user = useAuthStore((s) => s.user)
  const [isLoggingOut, setIsLoggingOut] = useState(false)
  const [pendingLogoutSummary, setPendingLogoutSummary] = useState<{
    totalPendingOperations: number
    documentCount: number
  } | null>(null)
  const [pendingCloseMenu, setPendingCloseMenu] = useState<(() => void) | null>(null)

  const pageTitle = pathname.startsWith('/workspaces/')
    ? 'Workspace Details'
    : pathname.startsWith('/docs')
      ? 'Help & Docs'
      : (ROUTE_TITLES[pathname] ?? 'Not Found')
  const avatarLabel = (user?.displayName || user?.username)
    ? (user.displayName || user.username).slice(0, 2).toUpperCase()
    : 'U'

  const executeLogout = async (closeMenu?: () => void) => {
    setIsLoggingOut(true)
    try {
      await authService.logout({ clearPendingLocalData: false })
      setPendingLogoutSummary(null)
      closeMenu?.()
      setPendingCloseMenu(null)
      navigate('/login', { replace: true })
    } finally {
      setIsLoggingOut(false)
    }
  }

  const handleLogout = async (closeMenu: () => void) => {
    if (user?.id) {
      const summary = await defaultOfflineCoordinator.summarizePendingWork(user.id)
      if (summary.totalPendingOperations > 0) {
        setPendingCloseMenu(() => closeMenu)
        setPendingLogoutSummary(summary)
        return
      }
    }
    await executeLogout(closeMenu)
  }

  return (
    <header className="sticky top-0 z-20 flex h-14 shrink-0 items-center justify-between gap-3 border-b border-border bg-canvas/95 px-4 backdrop-blur-xs sm:px-6">
      <div className="flex min-w-0 items-center gap-3">
        <button
          type="button"
          onClick={toggleMobileSidebar}
          aria-label="Open navigation menu"
          aria-expanded={isMobileSidebarOpen}
          aria-controls="app-sidebar"
          className="inline-flex min-h-8 min-w-8 items-center justify-center rounded-md border border-border bg-surface text-ink-muted hover:text-ink lg:hidden"
        >
          <Menu className="h-4 w-4" aria-hidden="true" />
        </button>

        <div className="flex min-w-0 items-center gap-2 text-sm">
          <span className="hidden text-ink-subtle sm:inline">Sync Engine</span>
          <span className="hidden text-ink-subtle sm:inline" aria-hidden="true">
            /
          </span>
          <span className="truncate font-medium text-ink">{pageTitle}</span>
        </div>
      </div>

      <div className="flex items-center gap-2">
        <button
          type="button"
          onClick={() => openModal('search')}
          aria-label="Global search"
          className="flex min-h-8 items-center gap-2 rounded-md border border-border bg-surface px-2.5 text-xs text-ink-muted transition-colors hover:border-border-strong hover:text-ink sm:w-56 sm:justify-between"
        >
          <span className="flex items-center gap-2">
            <Search className="h-3.5 w-3.5 text-ink-subtle" aria-hidden="true" />
            <span className="hidden sm:inline">Search...</span>
          </span>
          <kbd className="hidden rounded border border-border bg-canvas px-1.5 py-0.5 font-mono text-[10px] text-ink-subtle sm:inline">
            Ctrl K
          </kbd>
        </button>

        <NotificationCenter />

        <Dropdown
          trigger={({ isOpen, toggle, controlsId }) => (
            <button
              type="button"
              onClick={toggle}
              aria-label="Account menu"
              aria-expanded={isOpen}
              aria-controls={controlsId}
              className="flex min-h-8 items-center gap-2 rounded-md border border-border bg-surface py-1 pr-2.5 pl-1.5 text-xs text-ink transition-colors hover:border-border-strong"
            >
              <Avatar
                label={avatarLabel}
                size="sm"
                avatarId={user?.avatarId}
                src={user?.profilePhotoUrl}
                alt={`${user?.displayName || user?.username || 'Account'} profile photo`}
              />
              <span className="hidden max-w-28 truncate text-ink-muted sm:inline">
                {user?.displayName || user?.username || 'Account'}
              </span>
            </button>
          )}
        >
          {(close) => (
            <div className="space-y-3">
              <div className="border-b border-border pb-2">
                <p className="truncate text-xs font-semibold text-ink">
                  {user?.displayName || user?.username || 'Developer'}
                </p>
                <p className="truncate text-[11px] text-ink-subtle">
                  {user?.email ?? ''}
                </p>
              </div>
              <button
                type="button"
                onClick={() => {
                  close()
                  navigate('/settings')
                }}
                className="flex min-h-8 w-full items-center gap-2 rounded-md px-2 py-1 text-left text-xs font-medium text-ink-muted transition-colors hover:bg-surface-elevated hover:text-ink"
              >
                <Settings className="h-3.5 w-3.5" aria-hidden="true" />
                <span>Settings</span>
              </button>
              <button
                type="button"
                onClick={() => handleLogout(close)}
                disabled={isLoggingOut}
                className="flex min-h-8 w-full items-center gap-2 rounded-md px-2 py-1 text-left text-xs font-medium text-ink-muted transition-colors hover:bg-surface-elevated hover:text-ink disabled:opacity-50"
              >
                <LogOut className="h-3.5 w-3.5" aria-hidden="true" />
                <span>{isLoggingOut ? 'Signing out...' : 'Sign out'}</span>
              </button>
            </div>
          )}
        </Dropdown>
      </div>

      <ConfirmDialog
        open={pendingLogoutSummary !== null}
        title="Unsynced Local Changes"
        description={
          pendingLogoutSummary
            ? `You have ${pendingLogoutSummary.totalPendingOperations} unsynced offline edit(s) across ${pendingLogoutSummary.documentCount} document(s). Signing out will keep them safely under your account until you sign back in.`
            : ''
        }
        confirmLabel="Sign out & keep local changes"
        isPending={isLoggingOut}
        onConfirm={() => void executeLogout(pendingCloseMenu ?? undefined)}
        onClose={() => {
          setPendingLogoutSummary(null)
          setPendingCloseMenu(null)
        }}
      />
    </header>
  )
}
