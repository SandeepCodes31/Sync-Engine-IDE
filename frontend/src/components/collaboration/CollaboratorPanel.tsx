import { ChevronRight, Eye, Users } from 'lucide-react'
import { useMemo, useState } from 'react'
import type { WorkspaceFileTreeNode } from '../../types/editor'
import type { CollaboratorPresenceView, DocumentViewerView } from '../../websocket'
import { Avatar } from '../ui/Avatar'

interface CollaboratorPanelProps {
  collaborators: CollaboratorPresenceView[]
  documentViewers: DocumentViewerView[]
  activeFileName: string | null
  currentUserId: string | null
  fileTree: WorkspaceFileTreeNode[]
  presenceError?: string | null
}

function buildFileNameLookup(nodes: WorkspaceFileTreeNode[]): Map<string, string> {
  const lookup = new Map<string, string>()
  const walk = (items: WorkspaceFileTreeNode[]) => {
    for (const node of items) {
      if (node.type === 'FILE') {
        lookup.set(node.id, node.name)
      }
      if (node.children.length > 0) {
        walk(node.children)
      }
    }
  }
  walk(nodes)
  return lookup
}

export function CollaboratorPanel({
  collaborators,
  documentViewers,
  activeFileName,
  currentUserId,
  fileTree,
  presenceError = null,
}: CollaboratorPanelProps) {
  const [collapsed, setCollapsed] = useState(false)
  const fileNames = useMemo(() => buildFileNameLookup(fileTree), [fileTree])

  const viewerIds = useMemo(
    () => new Set(documentViewers.map((v) => v.userId)),
    [documentViewers],
  )

  if (collapsed) {
    return (
      <aside
        aria-label="Collaborators"
        className="flex shrink-0 items-center justify-center border-t border-border bg-sidebar p-1.5 lg:w-10 lg:flex-col lg:justify-start lg:border-t-0 lg:border-l"
      >
        <button
          type="button"
          onClick={() => setCollapsed(false)}
          aria-label="Expand collaborators panel"
          title="Show Collaborators"
          className="flex flex-col items-center gap-1 rounded px-1.5 py-2 text-xs text-ink-muted hover:bg-surface-elevated hover:text-ink"
        >
          <Users className="h-4 w-4 text-accent" aria-hidden="true" />
          <span className="font-mono text-[11px] font-semibold text-ink">
            {collaborators.length}
          </span>
        </button>
      </aside>
    )
  }

  return (
    <aside
      aria-label="Collaborators"
      className="flex max-h-56 shrink-0 flex-col border-t border-border bg-sidebar lg:max-h-none lg:w-64 lg:border-t-0 lg:border-l"
    >
      <div className="flex items-center justify-between border-b border-border px-3 py-2">
        <div className="flex items-center gap-2">
          <Users className="h-3.5 w-3.5 text-accent" aria-hidden="true" />
          <span className="text-xs font-semibold tracking-tight text-ink">
            Collaborators ({collaborators.length})
          </span>
        </div>
        <button
          type="button"
          onClick={() => setCollapsed(true)}
          aria-label="Collapse collaborators panel"
          title="Collapse panel"
          className="rounded p-1 text-ink-muted hover:bg-surface-elevated hover:text-ink"
        >
          <ChevronRight className="h-3.5 w-3.5" aria-hidden="true" />
        </button>
      </div>

      {activeFileName && (
        <div className="flex items-center justify-between border-b border-border/60 bg-surface/50 px-3 py-1.5 text-[11px] text-ink-muted">
          <span className="flex items-center gap-1.5 truncate">
            <Eye className="h-3 w-3 shrink-0 text-accent" aria-hidden="true" />
            <span className="truncate">{activeFileName}</span>
          </span>
          <span className="ml-2 shrink-0 font-mono text-ink">
            {documentViewers.length} viewing
          </span>
        </div>
      )}

      <div className="flex-1 space-y-2 overflow-y-auto px-3 py-2.5">
        {presenceError && (
          <p
            role="status"
            className="rounded-md border border-amber-500/40 bg-amber-500/10 px-2.5 py-1.5 text-[11px] text-amber-200"
          >
            {presenceError}
          </p>
        )}
        {collaborators.length === 0 ? (
          <p className="rounded-md border border-dashed border-border/70 px-3 py-4 text-center text-xs text-ink-muted">
            No collaborators connected yet.
          </p>
        ) : (
          collaborators.map((collaborator) => {
            const isSelf = collaborator.userId === currentUserId
            const isViewingCurrentDoc = viewerIds.has(collaborator.userId)
            const initials = collaborator.displayName.slice(0, 2).toUpperCase()
            const activeFileLabels = collaborator.activeDocumentIds
              .map((id) => fileNames.get(id) ?? 'Open file')
              .slice(0, 2)

            return (
              <div
                key={collaborator.userId}
                className="flex items-center gap-2.5 rounded-md border border-border/60 bg-surface px-2.5 py-2"
              >
                <div className="relative shrink-0">
                  <Avatar label={initials} size="sm" />
                  <span
                    aria-hidden="true"
                    className="absolute -right-0.5 -bottom-0.5 h-2.5 w-2.5 rounded-full border border-surface"
                    style={{ backgroundColor: collaborator.cursorColor }}
                  />
                </div>

                <div className="min-w-0 flex-1">
                  <div className="flex items-center justify-between gap-1.5">
                    <span className="truncate text-xs font-medium text-ink">
                      {collaborator.displayName}
                      {isSelf ? ' (you)' : ''}
                    </span>
                    <span
                      className={`shrink-0 rounded px-1.5 py-0.5 text-[10px] font-medium ${
                        collaborator.status === 'IDLE'
                          ? 'bg-amber-500/15 text-amber-300'
                          : 'bg-emerald-500/15 text-emerald-300'
                      }`}
                    >
                      {collaborator.status === 'IDLE' ? 'Idle' : 'Active'}
                    </span>
                  </div>

                  <div className="mt-0.5 truncate text-[11px] text-ink-muted">
                    {isViewingCurrentDoc ? (
                      <span className="font-medium text-accent">
                        In this file
                      </span>
                    ) : activeFileLabels.length > 0 ? (
                      <span>{activeFileLabels.join(', ')}</span>
                    ) : (
                      <span>Workspace overview</span>
                    )}
                  </div>
                </div>
              </div>
            )
          })
        )}
      </div>
    </aside>
  )
}
