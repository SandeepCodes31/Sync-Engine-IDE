import { X } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import type { OpenEditorTab } from '../../types/editor'
import { FileTypeIcon } from './FileTypeIcon'

interface EditorTabsProps {
  tabs: OpenEditorTab[]
  activeFileId: string | null
  canReopenClosed?: boolean
  onSelectTab: (fileId: string) => void
  onCloseTab: (tab: OpenEditorTab) => void
  onCloseOtherTabs?: (keepFileId: string) => void
  onCloseAllTabs?: () => void
  onReorderTabs?: (fromFileId: string, toFileId: string) => void
  onReopenClosedTab?: () => void
  onRevealInExplorer?: (fileId: string) => void
  onCopyPath?: (path: string) => void
}

interface TabMenuState {
  tab: OpenEditorTab
  x: number
  y: number
}

export function EditorTabs({
  tabs,
  activeFileId,
  canReopenClosed = false,
  onSelectTab,
  onCloseTab,
  onCloseOtherTabs,
  onCloseAllTabs,
  onReorderTabs,
  onReopenClosedTab,
  onRevealInExplorer,
  onCopyPath,
}: EditorTabsProps) {
  const [draggedTabId, setDraggedTabId] = useState<string | null>(null)
  const [tabMenu, setTabMenu] = useState<TabMenuState | null>(null)
  const menuRef = useRef<HTMLDivElement | null>(null)

  useEffect(() => {
    if (!tabMenu) return
    const handlePointerDown = (e: PointerEvent) => {
      if (menuRef.current && !menuRef.current.contains(e.target as Node)) {
        setTabMenu(null)
      }
    }
    const handleKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setTabMenu(null)
    }
    document.addEventListener('pointerdown', handlePointerDown)
    document.addEventListener('keydown', handleKey)
    return () => {
      document.removeEventListener('pointerdown', handlePointerDown)
      document.removeEventListener('keydown', handleKey)
    }
  }, [tabMenu])

  if (tabs.length === 0) {
    return null
  }

  return (
    <>
      <div
        role="tablist"
        aria-label="Open files"
        className="flex items-center overflow-x-auto border-b border-border bg-sidebar"
      >
        {tabs.map((tab) => {
          const isActive = tab.fileId === activeFileId
          return (
            <div
              key={tab.fileId}
              draggable={Boolean(onReorderTabs)}
              onDragStart={(e) => {
                setDraggedTabId(tab.fileId)
                e.dataTransfer.effectAllowed = 'move'
              }}
              onDragOver={(e) => {
                if (draggedTabId && draggedTabId !== tab.fileId) {
                  e.preventDefault()
                }
              }}
              onDrop={(e) => {
                if (draggedTabId && draggedTabId !== tab.fileId) {
                  e.preventDefault()
                  onReorderTabs?.(draggedTabId, tab.fileId)
                }
                setDraggedTabId(null)
              }}
              onDragEnd={() => setDraggedTabId(null)}
              onContextMenu={(e) => {
                e.preventDefault()
                setTabMenu({ tab, x: e.clientX, y: e.clientY })
              }}
              className={`group flex shrink-0 items-center border-r border-border text-xs transition-colors ${
                isActive
                  ? 'border-t-2 border-t-accent bg-canvas text-ink'
                  : 'border-t-2 border-t-transparent bg-sidebar text-ink-muted hover:bg-surface hover:text-ink'
              }`}
            >
              <button
                type="button"
                role="tab"
                aria-selected={isActive}
                onClick={() => onSelectTab(tab.fileId)}
                title={tab.path}
                className="flex min-h-9 items-center gap-2 py-1.5 pr-1.5 pl-3 font-mono text-[12px]"
              >
                <FileTypeIcon fileName={tab.name} />
                <span>{tab.name}</span>
                {tab.isDirty && (
                  <span
                    className="h-2 w-2 rounded-full bg-amber-400"
                    title="Unsaved changes"
                  >
                    <span className="sr-only">(unsaved)</span>
                  </span>
                )}
              </button>

              <button
                type="button"
                onClick={() => onCloseTab(tab)}
                aria-label={`Close ${tab.name}`}
                title={`Close ${tab.name}`}
                className="mr-1.5 inline-flex h-5 w-5 items-center justify-center rounded text-ink-subtle transition-colors hover:bg-surface-elevated hover:text-ink"
              >
                <X className="h-3 w-3" aria-hidden="true" />
              </button>
            </div>
          )
        })}
      </div>

      {tabMenu && (
        <div
          ref={menuRef}
          role="menu"
          aria-label={`Tab actions for ${tabMenu.tab.name}`}
          style={{
            left: `${Math.max(8, Math.min(tabMenu.x, (typeof window !== 'undefined' ? window.innerWidth : 800) - 210))}px`,
            top: `${Math.max(8, Math.min(tabMenu.y, (typeof window !== 'undefined' ? window.innerHeight : 600) - 220))}px`,
          }}
          className="fixed z-50 w-52 rounded-lg border border-border-strong bg-surface p-1 text-xs shadow-2xl"
        >
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              onCloseTab(tabMenu.tab)
              setTabMenu(null)
            }}
            className="w-full rounded px-2.5 py-1.5 text-left text-ink hover:bg-surface-elevated"
          >
            Close
          </button>
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              onCloseOtherTabs?.(tabMenu.tab.fileId)
              setTabMenu(null)
            }}
            className="w-full rounded px-2.5 py-1.5 text-left text-ink hover:bg-surface-elevated"
          >
            Close Others
          </button>
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              onCloseAllTabs?.()
              setTabMenu(null)
            }}
            className="w-full rounded px-2.5 py-1.5 text-left text-ink hover:bg-surface-elevated"
          >
            Close All
          </button>
          {canReopenClosed && onReopenClosedTab && (
            <button
              type="button"
              role="menuitem"
              onClick={() => {
                onReopenClosedTab()
                setTabMenu(null)
              }}
              className="w-full rounded px-2.5 py-1.5 text-left text-ink hover:bg-surface-elevated"
            >
              Reopen Closed Tab
            </button>
          )}
          <div className="my-1 border-t border-border" />
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              if (typeof navigator !== 'undefined' && navigator.clipboard) {
                void navigator.clipboard.writeText(tabMenu.tab.path)
              }
              onCopyPath?.(tabMenu.tab.path)
              setTabMenu(null)
            }}
            className="w-full rounded px-2.5 py-1.5 text-left text-ink hover:bg-surface-elevated"
          >
            Copy Path
          </button>
          <button
            type="button"
            role="menuitem"
            onClick={() => {
              onRevealInExplorer?.(tabMenu.tab.fileId)
              setTabMenu(null)
            }}
            className="w-full rounded px-2.5 py-1.5 text-left text-ink hover:bg-surface-elevated"
          >
            Reveal in Explorer
          </button>
        </div>
      )}
    </>
  )
}
