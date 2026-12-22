import { Command, FileCode2, Search } from 'lucide-react'
import { useMemo, useState } from 'react'
import type { WorkspaceFileTreeNode } from '../../types/editor'
import { Dialog } from '../ui/Dialog'
import { FileTypeIcon } from './FileTypeIcon'

export interface IdeCommandAction {
  id: string
  label: string
  category?: string
  shortcut?: string
  disabled?: boolean
  run: () => void
}

interface CommandPaletteDialogProps {
  open: boolean
  initialMode: 'files' | 'commands'
  treeNodes: WorkspaceFileTreeNode[]
  commands: IdeCommandAction[]
  onSelectFile: (node: WorkspaceFileTreeNode) => void
  onClose: () => void
}

function flattenFiles(nodes: WorkspaceFileTreeNode[]): WorkspaceFileTreeNode[] {
  const out: WorkspaceFileTreeNode[] = []
  for (const n of nodes) {
    if (n.type === 'FILE') out.push(n)
    if (n.children.length > 0) out.push(...flattenFiles(n.children))
  }
  return out
}

export function CommandPaletteDialog({
  open,
  initialMode,
  treeNodes,
  commands,
  onSelectFile,
  onClose,
}: CommandPaletteDialogProps) {
  return (
    <Dialog
      open={open}
      title={initialMode === 'commands' ? 'Command Palette' : 'Quick Open File'}
      onClose={onClose}
    >
      {open ? (
        <CommandPaletteBody
          key={`${initialMode}-${String(open)}`}
          initialMode={initialMode}
          treeNodes={treeNodes}
          commands={commands}
          onSelectFile={onSelectFile}
          onClose={onClose}
        />
      ) : null}
    </Dialog>
  )
}

function CommandPaletteBody({
  initialMode,
  treeNodes,
  commands,
  onSelectFile,
  onClose,
}: Omit<CommandPaletteDialogProps, 'open'>) {
  const [query, setQuery] = useState(initialMode === 'commands' ? '>' : '')
  const [highlightedIdx, setHighlightedIdx] = useState(0)

  const isCommandMode = query.startsWith('>')
  const effectiveQuery = (isCommandMode ? query.slice(1) : query).trim().toLowerCase()

  const files = useMemo(() => flattenFiles(treeNodes), [treeNodes])

  const filteredItems = useMemo(() => {
    if (isCommandMode) {
      return commands
        .filter(
          (c) =>
            !c.disabled &&
            (c.label.toLowerCase().includes(effectiveQuery) ||
              (c.category?.toLowerCase().includes(effectiveQuery) ?? false)),
        )
        .map((cmd) => ({ kind: 'command' as const, id: cmd.id, cmd }))
    }
    return files
      .filter(
        (f) =>
          f.name.toLowerCase().includes(effectiveQuery) ||
          f.path.toLowerCase().includes(effectiveQuery),
      )
      .slice(0, 40)
      .map((file) => ({ kind: 'file' as const, id: file.id, file }))
  }, [isCommandMode, commands, effectiveQuery, files])

  const clampedIdx = Math.min(highlightedIdx, Math.max(0, filteredItems.length - 1))

  const executeSelection = (idx: number) => {
    const item = filteredItems[idx]
    if (!item) return
    onClose()
    if (item.kind === 'file') {
      onSelectFile(item.file)
    } else {
      item.cmd.run()
    }
  }

  return (
    <div className="space-y-3">
      <div className="relative">
        {isCommandMode ? (
          <Command
            className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-accent"
            aria-hidden="true"
          />
        ) : (
          <Search
            className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-ink-subtle"
            aria-hidden="true"
          />
        )}
        <input
          type="text"
          autoFocus
          aria-label={isCommandMode ? 'Search IDE commands' : 'Search workspace files'}
          value={query}
          onChange={(e) => {
            setQuery(e.target.value)
            setHighlightedIdx(0)
          }}
          onKeyDown={(e) => {
            if (e.key === 'ArrowDown') {
              e.preventDefault()
              setHighlightedIdx((i) =>
                filteredItems.length === 0 ? 0 : (i + 1) % filteredItems.length,
              )
            } else if (e.key === 'ArrowUp') {
              e.preventDefault()
              setHighlightedIdx((i) =>
                filteredItems.length === 0
                  ? 0
                  : (i - 1 + filteredItems.length) % filteredItems.length,
              )
            } else if (e.key === 'Enter') {
              e.preventDefault()
              executeSelection(clampedIdx)
            }
          }}
          placeholder={
            isCommandMode
              ? 'Type a command name (e.g. Run, Save, Terminal, Format)...'
              : 'Type file name to open, or ">" for commands...'
          }
          className="w-full rounded-md border border-border-strong bg-canvas py-2 pr-3 pl-8 font-mono text-xs text-ink placeholder:text-ink-subtle focus:border-accent focus:outline-none"
        />
      </div>

      <div className="max-h-72 overflow-y-auto rounded-md border border-border bg-canvas/70">
        {filteredItems.length === 0 ? (
          <div className="flex flex-col items-center justify-center py-6 text-center text-xs text-ink-subtle">
            <FileCode2 className="mb-1.5 h-5 w-5 opacity-60" aria-hidden="true" />
            No matching {isCommandMode ? 'commands' : 'files'} found.
          </div>
        ) : (
          <ul role="listbox" aria-label="Search results" className="divide-y divide-border/50">
            {filteredItems.map((item, idx) => {
              const selected = idx === clampedIdx
              if (item.kind === 'file') {
                return (
                  <li key={item.id} role="option" aria-selected={selected}>
                    <button
                      type="button"
                      onClick={() => executeSelection(idx)}
                      className={`flex w-full items-center justify-between gap-2 px-3 py-2 text-left text-xs transition-colors ${
                        selected
                          ? 'bg-accent-soft text-accent'
                          : 'text-ink hover:bg-surface-elevated'
                      }`}
                    >
                      <div className="flex min-w-0 items-center gap-2">
                        <FileTypeIcon fileName={item.file.name} />
                        <span className="truncate font-mono font-medium">
                          {item.file.name}
                        </span>
                      </div>
                      <span className="truncate font-mono text-[11px] text-ink-subtle">
                        {item.file.path}
                      </span>
                    </button>
                  </li>
                )
              }
              return (
                <li key={item.id} role="option" aria-selected={selected}>
                  <button
                    type="button"
                    onClick={() => executeSelection(idx)}
                    className={`flex w-full items-center justify-between gap-2 px-3 py-2 text-left text-xs transition-colors ${
                      selected
                        ? 'bg-accent-soft text-accent'
                        : 'text-ink hover:bg-surface-elevated'
                    }`}
                  >
                    <span className="font-medium">
                      {item.cmd.category ? `${item.cmd.category}: ` : ''}
                      {item.cmd.label}
                    </span>
                    {item.cmd.shortcut && (
                      <kbd className="rounded border border-border bg-surface px-1.5 py-0.5 font-mono text-[10px] text-ink-muted">
                        {item.cmd.shortcut}
                      </kbd>
                    )}
                  </button>
                </li>
              )
            })}
          </ul>
        )}
      </div>
    </div>
  )
}
