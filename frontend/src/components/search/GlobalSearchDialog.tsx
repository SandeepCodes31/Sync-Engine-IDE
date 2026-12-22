import {
  AlertCircle,
  ArrowRight,
  FileCode2,
  Folder,
  FolderGit2,
  Loader2,
  RefreshCw,
  Search,
  Users,
} from 'lucide-react'
import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { useNavigate } from 'react-router-dom'
import { useWorkspacesQuery } from '../../hooks/useWorkspaces'
import { searchService } from '../../services/searchService'
import type { GlobalSearchResponse } from '../../types/search'
import { Badge } from '../ui/Badge'
import { Button } from '../ui/Button'
import { Dialog } from '../ui/Dialog'

interface GlobalSearchDialogProps {
  open: boolean
  onClose: () => void
}

interface NavigableItem {
  key: string
  category: 'Workspaces' | 'Files' | 'Folders' | 'Collaborators'
  label: string
  secondary: string
  badge: string | null
  to: string
}

function highlightMatch(text: string, query: string): ReactNode {
  const needle = query.trim()
  if (!needle) return text
  const lowerText = text.toLowerCase()
  const lowerNeedle = needle.toLowerCase()
  const parts: ReactNode[] = []
  let start = 0
  let idx = lowerText.indexOf(lowerNeedle, start)
  while (idx !== -1) {
    if (idx > start) {
      parts.push(text.slice(start, idx))
    }
    parts.push(
      <mark
        key={`${idx}-${needle}`}
        className="rounded-xs bg-accent-soft px-0.5 text-accent font-medium"
      >
        {text.slice(idx, idx + needle.length)}
      </mark>,
    )
    start = idx + needle.length
    idx = lowerText.indexOf(lowerNeedle, start)
  }
  if (start < text.length) {
    parts.push(text.slice(start))
  }
  return parts.length > 0 ? parts : text
}

function categoryIcon(category: NavigableItem['category']) {
  switch (category) {
    case 'Workspaces':
      return <FolderGit2 className="h-4 w-4 text-accent" aria-hidden="true" />
    case 'Files':
      return <FileCode2 className="h-4 w-4 text-sky-400" aria-hidden="true" />
    case 'Folders':
      return <Folder className="h-4 w-4 text-amber-300" aria-hidden="true" />
    case 'Collaborators':
      return <Users className="h-4 w-4 text-emerald-400" aria-hidden="true" />
  }
}

export function GlobalSearchDialog({ open, onClose }: GlobalSearchDialogProps) {
  const navigate = useNavigate()
  const inputRef = useRef<HTMLInputElement>(null)
  const [query, setQuery] = useState('')
  const [results, setResults] = useState<GlobalSearchResponse | null>(null)
  const [isLoading, setIsLoading] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [activeIndex, setActiveIndex] = useState(0)
  const [retryToken, setRetryToken] = useState(0)

  const { data: recentWorkspaces } = useWorkspacesQuery(open)

  const handleClose = useCallback(() => {
    setQuery('')
    setResults(null)
    setError(null)
    setIsLoading(false)
    setActiveIndex(0)
    onClose()
  }, [onClose])

  const handleQueryChange = (nextValue: string) => {
    setQuery(nextValue)
    if (!nextValue.trim()) {
      setResults(null)
      setError(null)
      setIsLoading(false)
      setActiveIndex(0)
    } else {
      setIsLoading(true)
      setError(null)
    }
  }

  useEffect(() => {
    if (!open) return
    const timer = window.setTimeout(() => {
      inputRef.current?.focus()
    }, 10)
    return () => window.clearTimeout(timer)
  }, [open])

  useEffect(() => {
    if (!open) return
    const trimmed = query.trim()
    if (!trimmed) {
      return
    }

    const controller = new AbortController()
    const debounceTimer = window.setTimeout(() => {
      setIsLoading(true)
      setError(null)
      void searchService
        .globalSearch(trimmed, 8, controller.signal)
        .then((data) => {
          if (controller.signal.aborted) return
          setResults(data)
          setIsLoading(false)
          setActiveIndex(0)
        })
        .catch((err) => {
          if (controller.signal.aborted) return
          setError(err instanceof Error ? err.message : 'Search failed.')
          setIsLoading(false)
        })
    }, 200)

    return () => {
      window.clearTimeout(debounceTimer)
      controller.abort()
    }
  }, [open, query, retryToken])

  const flatItems = useMemo<NavigableItem[]>(() => {
    const trimmed = query.trim()
    if (!trimmed) {
      const list = Array.isArray(recentWorkspaces) ? recentWorkspaces : []
      return list.slice(0, 4).map((ws) => ({
        key: `quick-ws-${ws.id}`,
        category: 'Workspaces',
        label: ws.name,
        secondary: ws.description || `${ws.memberCount} member(s)`,
        badge: ws.currentUserRole,
        to: `/workspaces/${encodeURIComponent(ws.id)}`,
      }))
    }
    if (!results) return []

    const items: NavigableItem[] = []
    for (const ws of results.workspaces) {
      items.push({
        key: `ws-${ws.id}`,
        category: 'Workspaces',
        label: ws.name,
        secondary: ws.description || `${ws.memberCount} member(s)`,
        badge: ws.role,
        to: `/workspaces/${encodeURIComponent(ws.id)}`,
      })
    }
    for (const file of results.files) {
      items.push({
        key: `file-${file.id}`,
        category: 'Files',
        label: file.name,
        secondary: `${file.workspaceName} · ${file.path}`,
        badge: file.language || 'file',
        to: `/workspaces/${encodeURIComponent(file.workspaceId)}/editor?fileId=${encodeURIComponent(file.id)}`,
      })
    }
    for (const folder of results.folders) {
      items.push({
        key: `folder-${folder.id}`,
        category: 'Folders',
        label: folder.name,
        secondary: `${folder.workspaceName} · ${folder.path}`,
        badge: 'Folder',
        to: `/workspaces/${encodeURIComponent(folder.workspaceId)}/editor`,
      })
    }
    for (const member of results.collaborators) {
      items.push({
        key: `member-${member.workspaceId}-${member.userId}`,
        category: 'Collaborators',
        label: `@${member.username}`,
        secondary: member.workspaceName,
        badge: member.role,
        to: `/workspaces/${encodeURIComponent(member.workspaceId)}`,
      })
    }
    return items
  }, [query, recentWorkspaces, results])

  const groupedItems = useMemo(() => {
    const groups: Array<{ category: NavigableItem['category']; items: Array<NavigableItem & { index: number }> }> = []
    const indexByCategory = new Map<NavigableItem['category'], number>()
    flatItems.forEach((item, index) => {
      let groupIdx = indexByCategory.get(item.category)
      if (groupIdx === undefined) {
        groupIdx = groups.length
        indexByCategory.set(item.category, groupIdx)
        groups.push({ category: item.category, items: [] })
      }
      groups[groupIdx].items.push({ ...item, index })
    })
    return groups
  }, [flatItems])

  const handleSelectItem = useCallback(
    (item: NavigableItem) => {
      handleClose()
      navigate(item.to)
    },
    [handleClose, navigate],
  )

  const handleInputKeyDown = (event: React.KeyboardEvent<HTMLInputElement>) => {
    if (event.key === 'Escape') {
      event.preventDefault()
      handleClose()
      return
    }
    if (flatItems.length === 0) return

    if (event.key === 'ArrowDown') {
      event.preventDefault()
      setActiveIndex((prev) => (prev + 1) % flatItems.length)
    } else if (event.key === 'ArrowUp') {
      event.preventDefault()
      setActiveIndex((prev) => (prev - 1 + flatItems.length) % flatItems.length)
    } else if (event.key === 'Enter') {
      const target = flatItems[activeIndex]
      if (target) {
        event.preventDefault()
        handleSelectItem(target)
      }
    }
  }

  const trimmedQuery = query.trim()

  return (
    <Dialog
      open={open}
      title="Search Sync Engine"
      onClose={handleClose}
      sizeClassName="w-[min(94vw,38rem)]"
    >
      <div className="space-y-3">
        <div className="relative">
          <Search
            className="pointer-events-none absolute top-1/2 left-3 h-4 w-4 -translate-y-1/2 text-ink-subtle"
            aria-hidden="true"
          />
          <input
            ref={inputRef}
            type="search"
            value={query}
            onChange={(e) => handleQueryChange(e.target.value)}
            onKeyDown={handleInputKeyDown}
            placeholder="Search workspaces, files, folders, or collaborators..."
            aria-label="Global search"
            aria-autocomplete="list"
            className="min-h-10 w-full rounded-md border border-border-strong bg-canvas pr-9 pl-9 text-sm text-ink placeholder:text-ink-subtle focus:border-accent"
          />
          {isLoading && (
            <Loader2
              className="absolute top-1/2 right-3 h-4 w-4 -translate-y-1/2 animate-spin text-accent"
              aria-hidden="true"
            />
          )}
        </div>

        <div className="max-h-96 overflow-y-auto rounded-md border border-border bg-canvas/50">
          {error ? (
            <div
              role="alert"
              className="flex items-center justify-between gap-3 p-4 text-xs text-red-300"
            >
              <div className="flex items-center gap-2">
                <AlertCircle className="h-4 w-4 shrink-0" aria-hidden="true" />
                <span>{error}</span>
              </div>
              <Button
                variant="secondary"
                size="sm"
                leadingIcon={<RefreshCw className="h-3 w-3" />}
                onClick={() => setRetryToken((t) => t + 1)}
              >
                Retry
              </Button>
            </div>
          ) : isLoading && trimmedQuery && !results ? (
            <div role="status" className="space-y-2 p-3">
              <div className="h-10 animate-pulse rounded bg-surface" />
              <div className="h-10 animate-pulse rounded bg-surface" />
              <div className="h-10 animate-pulse rounded bg-surface" />
              <span className="sr-only">Searching...</span>
            </div>
          ) : trimmedQuery && !isLoading && flatItems.length === 0 ? (
            <div className="p-6 text-center text-xs text-ink-muted">
              No matching workspaces, files, folders, or collaborators found for{' '}
              <span className="font-mono text-ink">"{trimmedQuery}"</span>.
            </div>
          ) : flatItems.length === 0 ? (
            <div className="p-6 text-center text-xs text-ink-muted">
              Type to search across your accessible workspaces, files, folders, and collaborators.
            </div>
          ) : (
            <div className="divide-y divide-border">
              {groupedItems.map((group) => (
                <div key={group.category} className="p-2">
                  <p className="px-2 py-1 text-[11px] font-semibold uppercase tracking-wider text-ink-subtle">
                    {!trimmedQuery && group.category === 'Workspaces'
                      ? 'Recent Workspaces'
                      : group.category}
                  </p>
                  <ul role="listbox" aria-label={group.category} className="space-y-0.5">
                    {group.items.map((item) => {
                      const isActive = item.index === activeIndex
                      return (
                        <li key={item.key}>
                          <button
                            type="button"
                            role="option"
                            aria-selected={isActive}
                            onMouseEnter={() => setActiveIndex(item.index)}
                            onClick={() => handleSelectItem(item)}
                            className={`flex w-full items-center justify-between gap-3 rounded-md px-2.5 py-2 text-left transition-colors ${
                              isActive
                                ? 'bg-surface-elevated text-ink'
                                : 'text-ink-muted hover:bg-surface-elevated/60 hover:text-ink'
                            }`}
                          >
                            <div className="flex min-w-0 items-center gap-2.5">
                              <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded border border-border bg-surface">
                                {categoryIcon(item.category)}
                              </span>
                              <div className="min-w-0">
                                <p className="truncate text-xs font-medium text-ink">
                                  {highlightMatch(item.label, trimmedQuery)}
                                </p>
                                <p className="truncate text-[11px] text-ink-subtle">
                                  {highlightMatch(item.secondary, trimmedQuery)}
                                </p>
                              </div>
                            </div>
                            <div className="flex shrink-0 items-center gap-2">
                              {item.badge && (
                                <Badge variant="neutral">{item.badge}</Badge>
                              )}
                              <ArrowRight
                                className={`h-3.5 w-3.5 ${
                                  isActive ? 'text-accent' : 'text-ink-subtle'
                                }`}
                                aria-hidden="true"
                              />
                            </div>
                          </button>
                        </li>
                      )
                    })}
                  </ul>
                </div>
              ))}
            </div>
          )}
        </div>

        <div className="flex flex-wrap items-center justify-between gap-2 text-[11px] text-ink-subtle">
          <span>Use ↑↓ to navigate, Enter to open, Esc to close</span>
          {results && trimmedQuery && (
            <span>
              {results.totalResults}{' '}
              {results.totalResults === 1 ? 'result' : 'results'}
            </span>
          )}
        </div>
      </div>
    </Dialog>
  )
}
