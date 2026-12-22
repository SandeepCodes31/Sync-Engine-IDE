import {
  Clipboard,
  ClipboardPaste,
  Copy,
  FilePlus2,
  Files,
  FolderInput,
  FolderOutput,
  FolderPlus,
  Pencil,
  Trash2,
} from 'lucide-react'
import { useEffect, useRef } from 'react'
import type { WorkspaceFileTreeNode, WorkspaceFileType } from '../../types/editor'

export interface FileContextMenuState {
  node: WorkspaceFileTreeNode
  x: number
  y: number
}

interface FileContextMenuProps {
  menu: FileContextMenuState | null
  readOnly: boolean
  hasCopiedItem: boolean
  onClose: () => void
  onOpenFile: (node: WorkspaceFileTreeNode) => void
  onCreateRequest: (
    itemType: WorkspaceFileType,
    parentId: string | null,
    parentPath: string | null,
  ) => void
  onImportFilesHere: (parentId: string | null) => void
  onImportFolderHere: (parentId: string | null) => void
  onRename: (node: WorkspaceFileTreeNode) => void
  onDuplicate: (node: WorkspaceFileTreeNode) => void
  onCopyItem: (node: WorkspaceFileTreeNode) => void
  onPasteInto: (targetParentId: string | null) => void
  onCopyPath: (node: WorkspaceFileTreeNode) => void
  onMoveToRoot: (node: WorkspaceFileTreeNode) => void
  onReveal: (node: WorkspaceFileTreeNode) => void
  onDelete: (node: WorkspaceFileTreeNode) => void
}

export function FileContextMenu({
  menu,
  readOnly,
  hasCopiedItem,
  onClose,
  onOpenFile,
  onCreateRequest,
  onImportFilesHere,
  onImportFolderHere,
  onRename,
  onDuplicate,
  onCopyItem,
  onPasteInto,
  onCopyPath,
  onMoveToRoot,
  onReveal,
  onDelete,
}: FileContextMenuProps) {
  const containerRef = useRef<HTMLDivElement | null>(null)

  useEffect(() => {
    if (!menu) return
    const firstBtn = containerRef.current?.querySelector<HTMLButtonElement>('button')
    firstBtn?.focus()

    const handlePointerDown = (e: PointerEvent) => {
      if (containerRef.current && !containerRef.current.contains(e.target as Node)) {
        onClose()
      }
    }
    const handleKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.preventDefault()
        onClose()
        return
      }
      if (!containerRef.current) return
      const items = Array.from(
        containerRef.current.querySelectorAll<HTMLButtonElement>('button:not(:disabled)'),
      )
      if (items.length === 0) return
      const idx = items.indexOf(document.activeElement as HTMLButtonElement)
      if (e.key === 'ArrowDown') {
        e.preventDefault()
        items[(idx + 1) % items.length]?.focus()
      } else if (e.key === 'ArrowUp') {
        e.preventDefault()
        items[(idx - 1 + items.length) % items.length]?.focus()
      }
    }

    document.addEventListener('pointerdown', handlePointerDown)
    document.addEventListener('keydown', handleKeyDown)
    return () => {
      document.removeEventListener('pointerdown', handlePointerDown)
      document.removeEventListener('keydown', handleKeyDown)
    }
  }, [menu, onClose])

  if (!menu) return null

  const { node } = menu
  const isFolder = node.type === 'FOLDER'
  const targetParentId = isFolder ? node.id : node.parentId
  const targetParentPath = isFolder ? node.path : null

  const clampedLeft =
    typeof window !== 'undefined'
      ? Math.max(8, Math.min(menu.x, window.innerWidth - 228))
      : menu.x
  const clampedTop =
    typeof window !== 'undefined'
      ? Math.max(8, Math.min(menu.y, window.innerHeight - 360))
      : menu.y

  const btnCls =
    'flex w-full items-center gap-2 rounded px-2.5 py-1.5 text-left text-xs text-ink transition-colors hover:bg-surface-elevated focus-visible:bg-surface-elevated focus-visible:outline-none'

  return (
    <div
      ref={containerRef}
      role="menu"
      aria-label={`Actions for ${node.name}`}
      style={{ left: `${clampedLeft}px`, top: `${clampedTop}px` }}
      className="fixed z-50 w-56 rounded-lg border border-border-strong bg-surface p-1 shadow-2xl"
    >
      {!isFolder && (
        <button
          type="button"
          role="menuitem"
          onClick={() => {
            onOpenFile(node)
            onClose()
          }}
          className={btnCls}
        >
          <Files className="h-3.5 w-3.5 text-accent" aria-hidden="true" />
          Open File
        </button>
      )}

      {!readOnly && (
        <>
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              onCreateRequest('FILE', targetParentId, targetParentPath)
              onClose()
            }}
            className={btnCls}
          >
            <FilePlus2 className="h-3.5 w-3.5 text-ink-muted" aria-hidden="true" />
            New File
          </button>
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              onCreateRequest('FOLDER', targetParentId, targetParentPath)
              onClose()
            }}
            className={btnCls}
          >
            <FolderPlus className="h-3.5 w-3.5 text-ink-muted" aria-hidden="true" />
            New Folder
          </button>
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              onImportFilesHere(targetParentId)
              onClose()
            }}
            className={btnCls}
          >
            <FolderInput className="h-3.5 w-3.5 text-ink-muted" aria-hidden="true" />
            Import Files Here...
          </button>
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              onImportFolderHere(targetParentId)
              onClose()
            }}
            className={btnCls}
          >
            <FolderInput className="h-3.5 w-3.5 text-ink-muted" aria-hidden="true" />
            Import Folder Here...
          </button>
          <div className="my-1 border-t border-border" />
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              onCopyItem(node)
              onClose()
            }}
            className={btnCls}
          >
            <Copy className="h-3.5 w-3.5 text-ink-muted" aria-hidden="true" />
            Copy
          </button>
          {hasCopiedItem && (
            <button
              type="button"
              role="menuitem"
              onClick={() => {
                onPasteInto(targetParentId)
                onClose()
              }}
              className={btnCls}
            >
              <ClipboardPaste className="h-3.5 w-3.5 text-ink-muted" aria-hidden="true" />
              Paste Inside Target
            </button>
          )}
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              onDuplicate(node)
              onClose()
            }}
            className={btnCls}
          >
            <Files className="h-3.5 w-3.5 text-ink-muted" aria-hidden="true" />
            Duplicate
          </button>
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              onRename(node)
              onClose()
            }}
            className={btnCls}
          >
            <Pencil className="h-3.5 w-3.5 text-ink-muted" aria-hidden="true" />
            Rename
          </button>
          {node.parentId && (
            <button
              type="button"
              role="menuitem"
              onClick={() => {
                onMoveToRoot(node)
                onClose()
              }}
              className={btnCls}
            >
              <FolderOutput className="h-3.5 w-3.5 text-ink-muted" aria-hidden="true" />
              Move to Root
            </button>
          )}
        </>
      )}

      <div className="my-1 border-t border-border" />
      <button
        type="button"
        role="menuitem"
        onClick={() => {
          onCopyPath(node)
          onClose()
        }}
        className={btnCls}
      >
        <Clipboard className="h-3.5 w-3.5 text-ink-muted" aria-hidden="true" />
        Copy Path
      </button>
      <button
        type="button"
        role="menuitem"
        onClick={() => {
          onReveal(node)
          onClose()
        }}
        className={btnCls}
      >
        <FolderInput className="h-3.5 w-3.5 text-ink-muted" aria-hidden="true" />
        Reveal in Explorer
      </button>

      {!readOnly && (
        <>
          <div className="my-1 border-t border-border" />
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              onDelete(node)
              onClose()
            }}
            className="flex w-full items-center gap-2 rounded px-2.5 py-1.5 text-left text-xs text-red-300 transition-colors hover:bg-red-500/15 focus-visible:bg-red-500/15 focus-visible:outline-none"
          >
            <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
            Delete
          </button>
        </>
      )}
    </div>
  )
}
