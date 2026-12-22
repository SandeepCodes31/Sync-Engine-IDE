import {
  AlertCircle,
  ChevronDown,
  ChevronRight,
  ChevronsDownUp,
  ChevronsUpDown,
  FilePlus2,
  Folder,
  FolderOpen,
  FolderPlus,
  FolderUp,
  MoreVertical,
  Pencil,
  RefreshCw,
  Search,
  Trash2,
  Upload,
} from 'lucide-react'
import { useMemo, useRef, useState } from 'react'
import type {
  ImportFileEntryPayload,
  WorkspaceFileTreeNode,
  WorkspaceFileType,
} from '../../types/editor'
import {
  collectFilesFromDataTransfer,
  collectFilesFromFileList,
} from '../../utils/fileImport'
import {
  FileContextMenu,
  type FileContextMenuState,
} from './FileContextMenu'
import { FileTypeIcon } from './FileTypeIcon'

interface FileExplorerProps {
  nodes: WorkspaceFileTreeNode[]
  activeFileId: string | null
  revealedNodeId?: string | null
  dirtyFileIds: Set<string>
  isLoading: boolean
  isError: boolean
  errorMessage: string | null
  readOnly?: boolean
  widthPx?: number
  isCollapsed?: boolean
  searchInputRef?: React.RefObject<HTMLInputElement | null>
  importProgressLabel?: string | null
  onResizeWidth?: (width: number) => void
  onSelectFile: (node: WorkspaceFileTreeNode) => void
  onCreateRequest: (
    itemType: WorkspaceFileType,
    parentId: string | null,
    parentPath: string | null,
  ) => void
  onRenameRequest: (node: WorkspaceFileTreeNode) => void
  onDeleteRequest: (node: WorkspaceFileTreeNode) => void
  onDuplicateRequest?: (node: WorkspaceFileTreeNode) => void
  onMoveRequest?: (itemId: string, targetParentId: string | null) => void
  onImportEntries?: (
    entries: ImportFileEntryPayload[],
    targetParentId: string | null,
    localErrors: Array<{ relativePath: string; reason: string }>,
  ) => Promise<void>
  onCopyPath?: (path: string) => void
  onRefresh: () => void
}

function collectAllFolderIds(nodes: WorkspaceFileTreeNode[]): string[] {
  const ids: string[] = []
  for (const node of nodes) {
    if (node.type === 'FOLDER') {
      ids.push(node.id)
      ids.push(...collectAllFolderIds(node.children))
    }
  }
  return ids
}

function findAncestorFolderIds(
  nodes: WorkspaceFileTreeNode[],
  targetId: string,
  ancestors: string[] = [],
): string[] | null {
  for (const node of nodes) {
    if (node.id === targetId) {
      return ancestors
    }
    if (node.children.length > 0) {
      const found = findAncestorFolderIds(
        node.children,
        targetId,
        node.type === 'FOLDER' ? [...ancestors, node.id] : ancestors,
      )
      if (found) return found
    }
  }
  return null
}

function filterTree(
  nodes: WorkspaceFileTreeNode[],
  query: string,
): WorkspaceFileTreeNode[] {
  const q = query.trim().toLowerCase()
  if (!q) return nodes
  const filtered: WorkspaceFileTreeNode[] = []
  for (const node of nodes) {
    const matchesSelf =
      node.name.toLowerCase().includes(q) || node.path.toLowerCase().includes(q)
    const filteredChildren = filterTree(node.children, query)
    if (matchesSelf || filteredChildren.length > 0) {
      filtered.push({
        ...node,
        children: filteredChildren,
      })
    }
  }
  return filtered
}

export function FileExplorer({
  nodes,
  activeFileId,
  revealedNodeId,
  dirtyFileIds,
  isLoading,
  isError,
  errorMessage,
  readOnly = false,
  widthPx = 264,
  isCollapsed = false,
  searchInputRef,
  importProgressLabel,
  onResizeWidth,
  onSelectFile,
  onCreateRequest,
  onRenameRequest,
  onDeleteRequest,
  onDuplicateRequest,
  onMoveRequest,
  onImportEntries,
  onCopyPath,
  onRefresh,
}: FileExplorerProps) {
  const [expandedFolders, setExpandedFolders] = useState<Record<string, boolean>>({})
  const [selectedFolderId, setSelectedFolderId] = useState<string | null>(null)
  const [searchQuery, setSearchQuery] = useState('')
  const [contextMenu, setContextMenu] = useState<FileContextMenuState | null>(null)
  const [copiedNode, setCopiedNode] = useState<WorkspaceFileTreeNode | null>(null)
  const [isExternalDragOver, setIsExternalDragOver] = useState(false)
  const [draggedNodeId, setDraggedNodeId] = useState<string | null>(null)
  const [dropTargetFolderId, setDropTargetFolderId] = useState<string | null>(null)
  const [readingLabel, setReadingLabel] = useState<string | null>(null)

  const fileInputRef = useRef<HTMLInputElement | null>(null)
  const folderInputRef = useRef<HTMLInputElement | null>(null)
  const importTargetParentRef = useRef<string | null>(null)

  const autoExpandedIds = useMemo(() => {
    const target = revealedNodeId ?? activeFileId
    if (!target) return new Set<string>()
    return new Set(findAncestorFolderIds(nodes, target) ?? [])
  }, [revealedNodeId, activeFileId, nodes])

  const selectedFolderPath = useMemo(() => {
    if (!selectedFolderId) return null
    const findFolderPath = (items: WorkspaceFileTreeNode[]): string | null => {
      for (const item of items) {
        if (item.id === selectedFolderId && item.type === 'FOLDER') return item.path
        const nested = findFolderPath(item.children)
        if (nested) return nested
      }
      return null
    }
    return findFolderPath(nodes)
  }, [nodes, selectedFolderId])

  const visibleNodes = useMemo(
    () => filterTree(nodes, searchQuery),
    [nodes, searchQuery],
  )

  const toggleFolder = (folderId: string) => {
    setSelectedFolderId(folderId)
    setExpandedFolders((prev) => {
      const current = prev[folderId] ?? autoExpandedIds.has(folderId)
      return {
        ...prev,
        [folderId]: !current,
      }
    })
  }

  const expandAll = () => {
    const allIds = collectAllFolderIds(nodes)
    const next: Record<string, boolean> = {}
    for (const id of allIds) next[id] = true
    setExpandedFolders(next)
  }

  const collapseAll = () => {
    setExpandedFolders({})
    setSelectedFolderId(null)
  }

  const handleImportFileList = async (files: FileList | null) => {
    if (!files || files.length === 0 || !onImportEntries) return
    const targetId = importTargetParentRef.current ?? selectedFolderId
    setReadingLabel(`Reading ${files.length} local item(s)...`)
    try {
      const prepared = await collectFilesFromFileList(files, (done, total, current) => {
        setReadingLabel(`Reading ${done}/${total}: ${current}`)
      })
      await onImportEntries(prepared.entries, targetId, prepared.skippedErrors)
      if (targetId) {
        setExpandedFolders((prev) => ({ ...prev, [targetId]: true }))
      }
    } finally {
      setReadingLabel(null)
      importTargetParentRef.current = null
    }
  }

  const triggerImportFiles = (parentId: string | null) => {
    importTargetParentRef.current = parentId
    if (fileInputRef.current) {
      fileInputRef.current.value = ''
      fileInputRef.current.click()
    }
  }

  const triggerImportFolder = (parentId: string | null) => {
    importTargetParentRef.current = parentId
    if (folderInputRef.current) {
      folderInputRef.current.value = ''
      folderInputRef.current.click()
    }
  }

  const handleExternalDragOver = (e: React.DragEvent<HTMLElement>) => {
    if (readOnly) return
    if (draggedNodeId) return
    if (e.dataTransfer.types.includes('Files')) {
      e.preventDefault()
      e.dataTransfer.dropEffect = 'copy'
      setIsExternalDragOver(true)
    }
  }

  const handleExternalDrop = async (e: React.DragEvent<HTMLElement>, targetFolderId: string | null) => {
    if (readOnly) return
    if (draggedNodeId) return
    if (!e.dataTransfer.types.includes('Files')) return
    e.preventDefault()
    e.stopPropagation()
    setIsExternalDragOver(false)
    if (!onImportEntries) return

    setReadingLabel('Scanning dropped files and folders...')
    try {
      const prepared = await collectFilesFromDataTransfer(e.dataTransfer, (done, total, current) => {
        setReadingLabel(`Reading ${done}/${total}: ${current}`)
      })
      await onImportEntries(
        prepared.entries,
        targetFolderId ?? selectedFolderId,
        prepared.skippedErrors,
      )
    } finally {
      setReadingLabel(null)
    }
  }

  const handleResizePointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!onResizeWidth || e.button !== 0) return
    e.preventDefault()
    const target = e.currentTarget
    target.setPointerCapture(e.pointerId)
    const startX = e.clientX
    const startW = widthPx

    const onMove = (ev: PointerEvent) => {
      const nextWidth = Math.max(200, Math.min(480, startW + (ev.clientX - startX)))
      onResizeWidth(nextWidth)
    }

    const onUp = (ev: PointerEvent) => {
      try {
        target.releasePointerCapture(ev.pointerId)
      } catch {
        // Ignore release errors
      }
      window.removeEventListener('pointermove', onMove)
      window.removeEventListener('pointerup', onUp)
    }

    window.addEventListener('pointermove', onMove)
    window.addEventListener('pointerup', onUp)
  }

  if (isCollapsed) {
    return null
  }

  const renderNodes = (items: WorkspaceFileTreeNode[], depth: number) => {
    const isSearching = searchQuery.trim().length > 0
    return (
      <ul className="space-y-0.5" role={depth === 0 ? 'tree' : 'group'}>
        {items.map((node) => {
          const isFolder = node.type === 'FOLDER'
          const isExpanded =
            isSearching || (expandedFolders[node.id] ?? autoExpandedIds.has(node.id))
          const isActive = !isFolder && node.id === activeFileId
          const isSelectedFolder = isFolder && node.id === selectedFolderId
          const isDirty = !isFolder && dirtyFileIds.has(node.id)
          const isDropTarget = isFolder && dropTargetFolderId === node.id
          const paddingLeft = 8 + depth * 14

          return (
            <li
              key={node.id}
              role="treeitem"
              aria-expanded={isFolder ? isExpanded : undefined}
              aria-selected={isActive || isSelectedFolder}
            >
              <div
                draggable={!readOnly}
                onDragStart={(e) => {
                  if (readOnly) return
                  e.stopPropagation()
                  setDraggedNodeId(node.id)
                  e.dataTransfer.effectAllowed = 'move'
                  e.dataTransfer.setData('text/plain', node.id)
                }}
                onDragEnd={() => {
                  setDraggedNodeId(null)
                  setDropTargetFolderId(null)
                }}
                onDragOver={(e) => {
                  if (readOnly || !isFolder) return
                  if (draggedNodeId && draggedNodeId !== node.id) {
                    e.preventDefault()
                    e.stopPropagation()
                    setDropTargetFolderId(node.id)
                  }
                }}
                onDragLeave={() => {
                  if (dropTargetFolderId === node.id) {
                    setDropTargetFolderId(null)
                  }
                }}
                onDrop={(e) => {
                  if (readOnly || !isFolder) return
                  if (e.dataTransfer.types.includes('Files') && !draggedNodeId) {
                    void handleExternalDrop(e, node.id)
                    return
                  }
                  if (draggedNodeId && draggedNodeId !== node.id) {
                    e.preventDefault()
                    e.stopPropagation()
                    onMoveRequest?.(draggedNodeId, node.id)
                    setDraggedNodeId(null)
                    setDropTargetFolderId(null)
                    setExpandedFolders((prev) => ({ ...prev, [node.id]: true }))
                  }
                }}
                onContextMenu={(e) => {
                  e.preventDefault()
                  setContextMenu({ node, x: e.clientX, y: e.clientY })
                }}
                className={`group flex items-center justify-between gap-1 rounded-md pr-1 text-xs transition-colors ${
                  isDropTarget
                    ? 'border border-accent bg-accent/20 text-ink'
                    : isActive
                      ? 'bg-accent/15 font-medium text-ink ring-1 ring-inset ring-accent/35'
                      : isSelectedFolder
                        ? 'bg-surface-elevated/70 text-ink'
                        : 'text-ink-muted hover:bg-surface-elevated/80 hover:text-ink'
                }`}
              >
                <button
                  type="button"
                  onClick={() => {
                    if (isFolder) {
                      toggleFolder(node.id)
                    } else {
                      setSelectedFolderId(node.parentId)
                      onSelectFile(node)
                    }
                  }}
                  style={{ paddingLeft: `${paddingLeft}px` }}
                  className="flex min-h-7 min-w-0 flex-1 items-center gap-1.5 py-1 text-left"
                >
                  {isFolder ? (
                    <>
                      {isExpanded ? (
                        <ChevronDown
                          className="h-3.5 w-3.5 shrink-0 text-ink-subtle"
                          aria-hidden="true"
                        />
                      ) : (
                        <ChevronRight
                          className="h-3.5 w-3.5 shrink-0 text-ink-subtle"
                          aria-hidden="true"
                        />
                      )}
                      {isExpanded ? (
                        <FolderOpen
                          className="h-3.5 w-3.5 shrink-0 text-sky-400"
                          aria-hidden="true"
                        />
                      ) : (
                        <Folder
                          className="h-3.5 w-3.5 shrink-0 text-sky-400"
                          aria-hidden="true"
                        />
                      )}
                    </>
                  ) : (
                    <>
                      <span className="w-3.5 shrink-0" aria-hidden="true" />
                      <FileTypeIcon fileName={node.name} />
                    </>
                  )}
                  <span className="truncate font-mono text-[12px]">{node.name}</span>
                  {isDirty && (
                    <span
                      className="ml-1 h-1.5 w-1.5 shrink-0 rounded-full bg-amber-400"
                      title="Unsaved changes"
                    >
                      <span className="sr-only">(unsaved)</span>
                    </span>
                  )}
                </button>

                <div className="flex shrink-0 items-center gap-0.5 opacity-85 transition-opacity group-focus-within:opacity-100 group-hover:opacity-100 sm:opacity-0">
                  {!readOnly && isFolder && (
                    <>
                      <button
                        type="button"
                        onClick={() => {
                          setExpandedFolders((prev) => ({
                            ...prev,
                            [node.id]: true,
                          }))
                          onCreateRequest('FILE', node.id, node.path)
                        }}
                        aria-label={`New file inside ${node.name}`}
                        title="New file inside folder"
                        className="inline-flex h-6 w-6 items-center justify-center rounded text-ink-subtle hover:bg-surface hover:text-ink"
                      >
                        <FilePlus2 className="h-3.5 w-3.5" aria-hidden="true" />
                      </button>
                      <button
                        type="button"
                        onClick={() => {
                          setExpandedFolders((prev) => ({
                            ...prev,
                            [node.id]: true,
                          }))
                          onCreateRequest('FOLDER', node.id, node.path)
                        }}
                        aria-label={`New folder inside ${node.name}`}
                        title="New folder inside folder"
                        className="inline-flex h-6 w-6 items-center justify-center rounded text-ink-subtle hover:bg-surface hover:text-ink"
                      >
                        <FolderPlus className="h-3.5 w-3.5" aria-hidden="true" />
                      </button>
                    </>
                  )}
                  {!readOnly && (
                    <>
                      <button
                        type="button"
                        onClick={() => onRenameRequest(node)}
                        aria-label={`Rename ${node.name}`}
                        title={`Rename ${node.name}`}
                        className="inline-flex h-6 w-6 items-center justify-center rounded text-ink-subtle hover:bg-surface hover:text-ink"
                      >
                        <Pencil className="h-3 w-3" aria-hidden="true" />
                      </button>
                      <button
                        type="button"
                        onClick={() => onDeleteRequest(node)}
                        aria-label={`Delete ${node.name}`}
                        title={`Delete ${node.name}`}
                        className="inline-flex h-6 w-6 items-center justify-center rounded text-ink-subtle hover:bg-red-500/15 hover:text-red-300"
                      >
                        <Trash2 className="h-3 w-3" aria-hidden="true" />
                      </button>
                    </>
                  )}
                  <button
                    type="button"
                    aria-label={`More actions for ${node.name}`}
                    title={`Actions for ${node.name}`}
                    onClick={(e) => {
                      const rect = e.currentTarget.getBoundingClientRect()
                      setContextMenu({ node, x: rect.right, y: rect.bottom + 4 })
                    }}
                    className="inline-flex h-6 w-6 items-center justify-center rounded text-ink-subtle hover:bg-surface hover:text-ink"
                  >
                    <MoreVertical className="h-3 w-3" aria-hidden="true" />
                  </button>
                </div>
              </div>

              {isFolder && isExpanded && node.children.length > 0 && (
                <div className="mt-0.5">{renderNodes(node.children, depth + 1)}</div>
              )}
              {isFolder && isExpanded && node.children.length === 0 && (
                <p
                  style={{ paddingLeft: `${paddingLeft + 24}px` }}
                  className="py-1 text-[11px] italic text-ink-subtle"
                >
                  Empty folder
                </p>
              )}
            </li>
          )
        })}
      </ul>
    )
  }

  return (
    <aside
      aria-label="Workspace file explorer"
      style={{ width: typeof window !== 'undefined' && window.innerWidth >= 1024 ? `${widthPx}px` : undefined }}
      onDragOver={handleExternalDragOver}
      onDragLeave={(e) => {
        if (e.currentTarget === e.target || !e.currentTarget.contains(e.relatedTarget as Node)) {
          setIsExternalDragOver(false)
        }
      }}
      onDrop={(e) => void handleExternalDrop(e, selectedFolderId)}
      className="relative flex max-h-56 w-full shrink-0 flex-col border-b border-border bg-sidebar sm:max-h-60 lg:h-full lg:max-h-none lg:border-r lg:border-b-0"
    >
      <input
        ref={fileInputRef}
        type="file"
        multiple
        data-testid="import-files-input"
        onChange={(e) => void handleImportFileList(e.target.files)}
        className="hidden"
      />
      <input
        ref={folderInputRef}
        type="file"
        multiple
        data-testid="import-folder-input"
        {...({ webkitdirectory: '', directory: '' } as Record<string, string>)}
        onChange={(e) => void handleImportFileList(e.target.files)}
        className="hidden"
      />

      <div className="flex items-center justify-between border-b border-border/80 px-3 py-2">
        <span className="text-[11px] font-semibold tracking-wider text-ink-muted uppercase">
          Explorer
        </span>
        <div className="flex items-center gap-0.5">
          {!readOnly && (
            <>
              <button
                type="button"
                onClick={() => onCreateRequest('FILE', selectedFolderId, selectedFolderPath)}
                aria-label="New file"
                title="New file"
                className="inline-flex min-h-7 min-w-7 items-center justify-center rounded text-ink-muted transition-colors hover:bg-surface-elevated hover:text-ink"
              >
                <FilePlus2 className="h-3.5 w-3.5" aria-hidden="true" />
              </button>
              <button
                type="button"
                onClick={() => onCreateRequest('FOLDER', selectedFolderId, selectedFolderPath)}
                aria-label="New folder"
                title="New folder"
                className="inline-flex min-h-7 min-w-7 items-center justify-center rounded text-ink-muted transition-colors hover:bg-surface-elevated hover:text-ink"
              >
                <FolderPlus className="h-3.5 w-3.5" aria-hidden="true" />
              </button>
              <button
                type="button"
                onClick={() => triggerImportFiles(selectedFolderId)}
                aria-label="Import files"
                title="Import files from computer"
                className="inline-flex min-h-7 min-w-7 items-center justify-center rounded text-ink-muted transition-colors hover:bg-surface-elevated hover:text-ink"
              >
                <Upload className="h-3.5 w-3.5" aria-hidden="true" />
              </button>
              <button
                type="button"
                onClick={() => triggerImportFolder(selectedFolderId)}
                aria-label="Import folder"
                title="Import folder hierarchy from computer"
                className="inline-flex min-h-7 min-w-7 items-center justify-center rounded text-ink-muted transition-colors hover:bg-surface-elevated hover:text-ink"
              >
                <FolderUp className="h-3.5 w-3.5" aria-hidden="true" />
              </button>
            </>
          )}
          <button
            type="button"
            onClick={() =>
              Object.keys(expandedFolders).length > 0 ? collapseAll() : expandAll()
            }
            aria-label={
              Object.keys(expandedFolders).length > 0 ? 'Collapse all folders' : 'Expand all folders'
            }
            title={
              Object.keys(expandedFolders).length > 0 ? 'Collapse all folders' : 'Expand all folders'
            }
            className="inline-flex min-h-7 min-w-7 items-center justify-center rounded text-ink-muted transition-colors hover:bg-surface-elevated hover:text-ink"
          >
            {Object.keys(expandedFolders).length > 0 ? (
              <ChevronsDownUp className="h-3.5 w-3.5" aria-hidden="true" />
            ) : (
              <ChevronsUpDown className="h-3.5 w-3.5" aria-hidden="true" />
            )}
          </button>
          <button
            type="button"
            onClick={onRefresh}
            aria-label="Refresh file tree"
            title="Refresh file tree"
            className="inline-flex min-h-7 min-w-7 items-center justify-center rounded text-ink-muted transition-colors hover:bg-surface-elevated hover:text-ink"
          >
            <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
          </button>
        </div>
      </div>

      <div className="px-2.5 pt-2 pb-1">
        <div className="relative">
          <Search
            className="pointer-events-none absolute top-1/2 left-2.5 h-3 w-3 -translate-y-1/2 text-ink-subtle"
            aria-hidden="true"
          />
          <input
            ref={searchInputRef}
            type="search"
            aria-label="Search files"
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            placeholder="Filter workspace files..."
            className="w-full rounded-md border border-border/80 bg-canvas py-1.5 pr-2 pl-7 text-[11px] text-ink placeholder:text-ink-subtle focus:border-accent focus:outline-none"
          />
        </div>
        {selectedFolderPath && !readOnly && (
          <div className="mt-1 flex items-center justify-between text-[10px] text-ink-subtle">
            <span className="truncate font-mono">Target: {selectedFolderPath}</span>
            <button
              type="button"
              onClick={() => setSelectedFolderId(null)}
              className="text-accent hover:underline"
            >
              Reset to /
            </button>
          </div>
        )}
      </div>

      {(readingLabel || importProgressLabel) && (
        <div
          role="status"
          aria-live="polite"
          className="border-b border-accent/30 bg-accent/10 px-2.5 py-1.5 text-[11px] text-accent"
        >
          {readingLabel || importProgressLabel}
        </div>
      )}

      {isExternalDragOver && (
        <div className="pointer-events-none absolute inset-0 z-30 flex flex-col items-center justify-center border-2 border-dashed border-accent bg-accent/15 p-4 text-center backdrop-blur-[1px]">
          <FolderUp className="mb-1.5 h-6 w-6 text-accent" aria-hidden="true" />
          <p className="text-xs font-semibold text-ink">
            Drop files or folders to import
          </p>
          <p className="mt-0.5 text-[11px] text-ink-muted">
            Target: {selectedFolderPath ?? '/ (workspace root)'}
          </p>
        </div>
      )}

      <div
        className="flex-1 overflow-y-auto p-2"
        onDragOver={(e) => {
          if (draggedNodeId && !readOnly) {
            e.preventDefault()
          }
        }}
        onDrop={(e) => {
          if (draggedNodeId && !readOnly) {
            e.preventDefault()
            onMoveRequest?.(draggedNodeId, null)
            setDraggedNodeId(null)
            setDropTargetFolderId(null)
          }
        }}
      >
        {isLoading ? (
          <div role="status" aria-live="polite" className="space-y-2 p-2">
            <div className="h-6 animate-pulse rounded bg-surface" />
            <div className="h-6 animate-pulse rounded bg-surface" />
            <div className="h-6 animate-pulse rounded bg-surface" />
            <span className="sr-only">Loading files...</span>
          </div>
        ) : isError ? (
          <div
            role="alert"
            className="space-y-2 rounded-md border border-red-500/30 bg-red-500/10 p-3 text-xs text-red-300"
          >
            <div className="flex items-center gap-1.5 font-medium">
              <AlertCircle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span>Failed to load files</span>
            </div>
            <p className="text-[11px] text-red-200/80">
              {errorMessage || 'Could not retrieve workspace file tree.'}
            </p>
            <button
              type="button"
              onClick={onRefresh}
              className="rounded border border-red-400/40 px-2 py-1 text-[11px] font-medium text-red-200 hover:bg-red-500/20"
            >
              Retry
            </button>
          </div>
        ) : visibleNodes.length === 0 ? (
          <div className="flex flex-col items-center justify-center px-3 py-8 text-center">
            <Folder className="mb-2 h-7 w-7 text-ink-subtle" aria-hidden="true" />
            <p className="text-xs font-medium text-ink">
              {searchQuery ? 'No matching files' : 'No files yet'}
            </p>
            <p className="mt-1 text-[11px] leading-relaxed text-ink-subtle">
              {searchQuery
                ? 'Try a different search filter.'
                : readOnly
                  ? 'This shared workspace currently has no files.'
                  : 'Create, drag & drop, or import local files/folders.'}
            </p>
            {!readOnly && !searchQuery && (
              <div className="mt-3 flex flex-wrap justify-center gap-1.5">
                <button
                  type="button"
                  onClick={() => onCreateRequest('FILE', null, null)}
                  className="inline-flex min-h-7 items-center gap-1 rounded border border-border-strong bg-surface-elevated px-2.5 py-1 text-[11px] font-medium text-ink hover:bg-border/60"
                >
                  <FilePlus2 className="h-3 w-3" aria-hidden="true" />
                  New file
                </button>
                <button
                  type="button"
                  onClick={() => onCreateRequest('FOLDER', null, null)}
                  className="inline-flex min-h-7 items-center gap-1 rounded border border-border bg-surface px-2.5 py-1 text-[11px] font-medium text-ink-muted hover:bg-surface-elevated hover:text-ink"
                >
                  <FolderPlus className="h-3 w-3" aria-hidden="true" />
                  New folder
                </button>
                <button
                  type="button"
                  onClick={() => triggerImportFiles(null)}
                  className="inline-flex min-h-7 items-center gap-1 rounded border border-border bg-surface px-2.5 py-1 text-[11px] font-medium text-ink-muted hover:bg-surface-elevated hover:text-ink"
                >
                  <Upload className="h-3 w-3" aria-hidden="true" />
                  Import files
                </button>
              </div>
            )}
          </div>
        ) : (
          renderNodes(visibleNodes, 0)
        )}
      </div>

      {onResizeWidth && (
        <div
          role="separator"
          aria-orientation="vertical"
          aria-label="Resize file explorer"
          onPointerDown={handleResizePointerDown}
          className="hidden lg:block lg:w-1 lg:cursor-ew-resize lg:bg-transparent lg:hover:bg-accent/60 lg:absolute lg:top-0 lg:right-0 lg:bottom-0"
        />
      )}

      <FileContextMenu
        menu={contextMenu}
        readOnly={readOnly}
        hasCopiedItem={copiedNode !== null}
        onClose={() => setContextMenu(null)}
        onOpenFile={onSelectFile}
        onCreateRequest={onCreateRequest}
        onImportFilesHere={triggerImportFiles}
        onImportFolderHere={triggerImportFolder}
        onRename={onRenameRequest}
        onDuplicate={(node) => onDuplicateRequest?.(node)}
        onCopyItem={(node) => setCopiedNode(node)}
        onPasteInto={(targetParentId) => {
          if (copiedNode) {
            onDuplicateRequest?.(copiedNode)
            if (targetParentId) {
              setExpandedFolders((prev) => ({ ...prev, [targetParentId]: true }))
            }
          }
        }}
        onCopyPath={(node) => {
          if (typeof navigator !== 'undefined' && navigator.clipboard) {
            void navigator.clipboard.writeText(node.path)
          }
          onCopyPath?.(node.path)
        }}
        onMoveToRoot={(node) => onMoveRequest?.(node.id, null)}
        onReveal={(node) => {
          const ancestors = findAncestorFolderIds(nodes, node.id)
          if (ancestors) {
            setExpandedFolders((prev) => {
              const next = { ...prev }
              for (const id of ancestors) next[id] = true
              return next
            })
          }
          if (node.type === 'FILE') onSelectFile(node)
          else setSelectedFolderId(node.id)
        }}
        onDelete={onDeleteRequest}
      />
    </aside>
  )
}
