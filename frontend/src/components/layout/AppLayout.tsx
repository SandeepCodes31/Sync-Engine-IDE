import { useEffect } from 'react'
import { Outlet, useNavigate } from 'react-router-dom'
import { useRealtimeSharingSync } from '../../hooks/useSharing'
import { useAppStore } from '../../store/appStore'
import { GlobalSearchDialog } from '../search/GlobalSearchDialog'
import { Button } from '../ui/Button'
import { Dialog } from '../ui/Dialog'
import { CreateWorkspaceDialog } from '../workspace/CreateWorkspaceDialog'
import { Sidebar } from './Sidebar'
import { Topbar } from './Topbar'

export function AppLayout() {
  const navigate = useNavigate()
  const activeModal = useAppStore((s) => s.activeModal)
  const openModal = useAppStore((s) => s.openModal)
  const closeModal = useAppStore((s) => s.closeModal)

  useRealtimeSharingSync()

  useEffect(() => {
    const handleKeyDown = (event: KeyboardEvent) => {
      if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'k') {
        event.preventDefault()
        openModal('search')
      }
    }
    window.addEventListener('keydown', handleKeyDown)
    return () => window.removeEventListener('keydown', handleKeyDown)
  }, [openModal])

  return (
    <div className="flex min-h-dvh bg-canvas text-ink">
      <a
        href="#main-content"
        className="visually-hidden fixed top-3 left-3 z-50 rounded-md bg-accent-strong px-3 py-2 text-xs font-medium text-white shadow-lg"
      >
        Skip to main content
      </a>

      <Sidebar />

      <div className="flex min-w-0 flex-1 flex-col">
        <Topbar />

        <main
          id="main-content"
          tabIndex={-1}
          className="mx-auto w-full max-w-6xl flex-1 px-4 py-6 sm:px-6 sm:py-8"
        >
          <Outlet />
        </main>
      </div>

      <CreateWorkspaceDialog
        open={activeModal === 'create-workspace'}
        onClose={closeModal}
      />

      <Dialog
        open={activeModal === 'join-workspace'}
        title="Join Workspace"
        onClose={closeModal}
      >
        <div className="space-y-4">
          <p className="text-sm leading-relaxed text-ink-muted">
            When another Sync Engine developer shares a workspace or sends you an
            invitation, it appears immediately on your{' '}
            <span className="font-medium text-ink">Shared with me</span> page.
          </p>
          <div className="flex justify-end gap-2">
            <Button variant="secondary" onClick={closeModal}>
              Close
            </Button>
            <Button
              variant="primary"
              onClick={() => {
                closeModal()
                navigate('/shared')
              }}
              autoFocus
            >
              Open Shared with me
            </Button>
          </div>
        </div>
      </Dialog>

      <GlobalSearchDialog
        open={activeModal === 'search'}
        onClose={closeModal}
      />
    </div>
  )
}
