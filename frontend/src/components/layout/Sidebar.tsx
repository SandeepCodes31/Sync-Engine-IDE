import {
  Activity,
  BookOpen,
  FolderGit2,
  LayoutDashboard,
  LogOut,
  Settings,
  Users,
  X,
} from 'lucide-react'
import { useEffect, useState } from 'react'
import { useNavigate } from 'react-router-dom'
import { defaultOfflineCoordinator } from '../../offline'
import { authService } from '../../services/authService'
import { useAppStore } from '../../store/appStore'
import { useAuthStore } from '../../store/authStore'
import type { NavItem } from '../../types/navigation'
import { Avatar } from '../ui/Avatar'
import { BrandLockup } from '../ui/BrandLockup'
import { ConfirmDialog } from '../ui/ConfirmDialog'
import { SidebarNavItem } from './SidebarNavItem'

const MAIN_NAV_ITEMS: NavItem[] = [
  { label: 'Dashboard', to: '/dashboard', icon: LayoutDashboard },
  { label: 'Workspaces', to: '/workspaces', icon: FolderGit2 },
  { label: 'Shared with me', to: '/shared', icon: Users },
  { label: 'Recent activity', to: '/activity', icon: Activity },
]

const SECONDARY_NAV_ITEMS: NavItem[] = [
  { label: 'Settings', to: '/settings', icon: Settings },
  { label: 'Help & Docs', to: '/docs', icon: BookOpen },
]

export function Sidebar() {
  const navigate = useNavigate()
  const isMobileSidebarOpen = useAppStore((s) => s.isMobileSidebarOpen)
  const closeMobileSidebar = useAppStore((s) => s.closeMobileSidebar)
  const user = useAuthStore((s) => s.user)
  const [isLoggingOut, setIsLoggingOut] = useState(false)
  const [pendingLogoutSummary, setPendingLogoutSummary] = useState<{
    totalPendingOperations: number
    documentCount: number
  } | null>(null)

  useEffect(() => {
    if (!isMobileSidebarOpen) return
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        closeMobileSidebar()
      }
    }
    document.addEventListener('keydown', onKeyDown)
    return () => document.removeEventListener('keydown', onKeyDown)
  }, [isMobileSidebarOpen, closeMobileSidebar])

  const executeLogout = async (clearPendingLocalData = false) => {
    setIsLoggingOut(true)
    try {
      await authService.logout({ clearPendingLocalData })
      setPendingLogoutSummary(null)
      closeMobileSidebar()
      navigate('/login', { replace: true })
    } finally {
      setIsLoggingOut(false)
    }
  }

  const handleLogout = async () => {
    if (user?.id) {
      const summary = await defaultOfflineCoordinator.summarizePendingWork(user.id)
      if (summary.totalPendingOperations > 0) {
        setPendingLogoutSummary(summary)
        return
      }
    }
    await executeLogout(false)
  }

  const avatarLabel = (user?.displayName || user?.username)
    ? (user.displayName || user.username).slice(0, 2).toUpperCase()
    : 'U'

  return (
    <>
      {isMobileSidebarOpen && (
        <div
          aria-hidden="true"
          onClick={closeMobileSidebar}
          className="fixed inset-0 z-30 bg-black/60 lg:hidden"
        />
      )}

      <aside
        id="app-sidebar"
        aria-label="Workspace sidebar"
        className={`fixed inset-y-0 left-0 z-40 flex h-dvh w-64 shrink-0 flex-col border-r border-border bg-sidebar transition-transform duration-200 lg:sticky lg:top-0 lg:h-dvh lg:translate-x-0 ${
          isMobileSidebarOpen ? 'translate-x-0' : '-translate-x-full'
        }`}
      >
        <div className="flex h-14 shrink-0 items-center justify-between border-b border-border px-4">
          <BrandLockup />

          <button
            type="button"
            onClick={closeMobileSidebar}
            aria-label="Close navigation menu"
            className="inline-flex min-h-8 min-w-8 items-center justify-center rounded-md text-ink-muted hover:bg-surface-elevated hover:text-ink lg:hidden"
          >
            <X className="h-4 w-4" aria-hidden="true" />
          </button>
        </div>

        <div className="min-h-0 flex-1 overflow-y-auto px-3 py-4">
          <div className="space-y-6">
            <nav aria-label="Main">
              <p className="mb-2.5 px-2.5 font-mono text-xs font-bold tracking-wider text-ink-muted uppercase">
                Platform
              </p>
              <ul className="space-y-1">
                {MAIN_NAV_ITEMS.map((item) => (
                  <li key={item.to}>
                    <SidebarNavItem item={item} onNavigate={closeMobileSidebar} />
                  </li>
                ))}
              </ul>
            </nav>

            <nav aria-label="Utilities">
              <p className="mb-2.5 px-2.5 font-mono text-xs font-bold tracking-wider text-ink-muted uppercase">
                System
              </p>
              <ul className="space-y-1">
                {SECONDARY_NAV_ITEMS.map((item) => (
                  <li key={item.to}>
                    <SidebarNavItem item={item} onNavigate={closeMobileSidebar} />
                  </li>
                ))}
              </ul>
            </nav>
          </div>
        </div>

        <div className="shrink-0 border-t border-border bg-sidebar px-3 py-3">
          <div className="space-y-2 rounded-md border border-border bg-surface/70 p-2.5">
            <div className="flex items-center gap-2.5">
              <Avatar
                label={avatarLabel}
                size="sm"
                avatarId={user?.avatarId}
                src={user?.profilePhotoUrl}
                alt={`${user?.displayName || user?.username || 'Developer'} profile photo`}
              />
              <div className="min-w-0 flex-1">
                <p className="truncate text-xs font-medium text-ink">
                  {user?.displayName || user?.username || 'Developer'}
                </p>
                <p className="truncate text-[11px] text-ink-subtle">
                  {user?.email ?? ''}
                </p>
              </div>
            </div>

            <button
              type="button"
              onClick={handleLogout}
              disabled={isLoggingOut}
              className="flex min-h-8 w-full items-center justify-center gap-2 rounded-md border border-border bg-canvas px-2.5 py-1 text-xs font-medium text-ink-muted transition-colors hover:border-border-strong hover:text-ink disabled:opacity-50"
            >
              <LogOut className="h-3.5 w-3.5" aria-hidden="true" />
              <span>{isLoggingOut ? 'Signing out...' : 'Sign out'}</span>
            </button>
          </div>
        </div>
      </aside>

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
        onConfirm={() => void executeLogout(false)}
        onClose={() => setPendingLogoutSummary(null)}
      />
    </>
  )
}
