import { Plus } from 'lucide-react'
import { useEffect } from 'react'
import { Button } from '../components/ui/Button'
import { WorkspaceListSection } from '../components/workspace/WorkspaceListSection'
import { useAppStore } from '../store/appStore'

export function WorkspacesPage() {
  const openModal = useAppStore((s) => s.openModal)

  useEffect(() => {
    document.title = 'Sync Engine'
  }, [])

  return (
    <div className="space-y-6">
      <div className="flex flex-col gap-4 border-b border-border pb-5 sm:flex-row sm:items-end sm:justify-between">
        <div className="space-y-1">
          <h1 className="text-2xl font-semibold tracking-tight text-ink">
            Workspaces
          </h1>
          <p className="text-sm text-ink-muted">
            Create and manage your collaborative development workspaces.
          </p>
        </div>

        <Button
          variant="primary"
          leadingIcon={<Plus className="h-4 w-4" />}
          onClick={() => openModal('create-workspace')}
        >
          Create workspace
        </Button>
      </div>

      <WorkspaceListSection />
    </div>
  )
}
