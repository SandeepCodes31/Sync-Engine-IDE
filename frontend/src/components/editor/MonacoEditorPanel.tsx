import Editor, { type OnMount } from '@monaco-editor/react'
import { Code2, FilePlus2 } from 'lucide-react'
import type * as monaco from 'monaco-editor'
import { useCallback, useEffect, useRef, useState } from 'react'
import type { CollaborativeEditorLike } from '../../collaboration'
import type { MonacoTextModelLike } from '../../crdt'
import { useSettingsStore } from '../../store/settingsStore'
import type { OpenEditorTab } from '../../types/editor'
import type { EditorProblemItem } from '../../types/execution'
import { resolveMonacoTheme } from '../../utils/theme'
import { Button } from '../ui/Button'
import {
  collectMonacoMarkers,
  registerMonacoIdeEnhancements,
} from './monacoEnhancements'

export interface MonacoControllerHandle {
  focus: () => void
  triggerFind: () => void
  triggerReplace: () => void
  formatDocument: () => void
  toggleLineComment: () => void
  goToLine: () => void
  selectAll: () => void
  undo: () => void
  redo: () => void
  getSelectedText: () => string
  revealPosition: (lineNumber: number, column: number) => void
}

interface MonacoEditorPanelProps {
  activeTab: OpenEditorTab | null
  allTabs?: OpenEditorTab[]
  hidden?: boolean
  readOnly?: boolean
  bindCollaborativeModel: (
    fileId: string,
    model: MonacoTextModelLike,
    editor?: CollaborativeEditorLike,
  ) => { dispose: () => void } | null
  onSaveFile: (fileId: string) => void
  onCreateFirstFile: () => void
  onProblemsChange?: (problems: EditorProblemItem[]) => void
  onControllerReady?: (controller: MonacoControllerHandle | null) => void
  onRunSelection?: (selectedText: string) => void
}

export function MonacoEditorPanel({
  activeTab,
  allTabs = [],
  hidden = false,
  readOnly = false,
  bindCollaborativeModel,
  onSaveFile,
  onCreateFirstFile,
  onProblemsChange,
  onControllerReady,
  onRunSelection,
}: MonacoEditorPanelProps) {
  const [editorInstance, setEditorInstance] =
    useState<monaco.editor.IStandaloneCodeEditor | null>(null)
  const [monacoInstance, setMonacoInstance] = useState<typeof monaco | null>(null)
  const [cursorPosition, setCursorPosition] = useState<{
    lineNumber: number
    column: number
  }>({ lineNumber: 1, column: 1 })
  const [selectionLength, setSelectionLength] = useState(0)

  const adapterRef = useRef<{ dispose: () => void } | null>(null)
  const activeTabIdRef = useRef<string | null>(activeTab?.fileId ?? null)
  const onSaveRef = useRef(onSaveFile)
  const onRunSelectionRef = useRef(onRunSelection)
  const readOnlyRef = useRef(readOnly)
  const allTabsRef = useRef(allTabs)
  const onProblemsChangeRef = useRef(onProblemsChange)
  const viewStatesRef = useRef<Map<string, monaco.editor.ICodeEditorViewState>>(
    new Map(),
  )
  const previousFileIdRef = useRef<string | null>(null)

  const editorPrefs = useSettingsStore((s) => s.editor)
  const appearancePrefs = useSettingsStore((s) => s.appearance)
  const resolvedAppTheme = useSettingsStore((s) => s.resolvedTheme)
  const monacoTheme = resolveMonacoTheme(appearancePrefs.editorTheme, resolvedAppTheme)
  const activeFileId = activeTab?.fileId ?? null
  const activeFilePath = activeTab?.path ?? null

  useEffect(() => {
    activeTabIdRef.current = activeFileId
  }, [activeFileId])

  useEffect(() => {
    onSaveRef.current = onSaveFile
  }, [onSaveFile])

  useEffect(() => {
    onRunSelectionRef.current = onRunSelection
  }, [onRunSelection])

  useEffect(() => {
    allTabsRef.current = allTabs
  }, [allTabs])

  useEffect(() => {
    onProblemsChangeRef.current = onProblemsChange
  }, [onProblemsChange])

  useEffect(() => {
    readOnlyRef.current = readOnly
    if (editorInstance && typeof editorInstance.updateOptions === 'function') {
      editorInstance.updateOptions({
        readOnly,
        fontSize: editorPrefs.fontSize,
        tabSize: editorPrefs.tabSize,
        wordWrap: editorPrefs.wordWrap,
        minimap: {
          enabled:
            editorPrefs.minimapEnabled &&
            (typeof window === 'undefined' || window.innerWidth >= 1024),
        },
        lineNumbers: editorPrefs.lineNumbers,
        bracketPairColorization: {
          enabled: editorPrefs.bracketPairColorization,
        },
        cursorStyle: editorPrefs.cursorStyle,
      })
    }
  }, [editorInstance, readOnly, editorPrefs])

  // Expose imperative IDE controller actions & track cursor/selection telemetry
  useEffect(() => {
    if (!editorInstance) {
      onControllerReady?.(null)
      return
    }

    const runAction = (actionId: string) => {
      if (typeof editorInstance.getAction === 'function') {
        const action = editorInstance.getAction(actionId)
        if (action && typeof action.run === 'function') {
          void action.run()
          return true
        }
      }
      if (typeof editorInstance.trigger === 'function') {
        editorInstance.trigger('ide-command', actionId, null)
        return true
      }
      return false
    }

    const handle: MonacoControllerHandle = {
      focus: () => {
        if (typeof editorInstance.focus === 'function') {
          editorInstance.focus()
        }
      },
      triggerFind: () => {
        runAction('actions.find')
      },
      triggerReplace: () => {
        runAction('editor.action.startFindReplaceAction')
      },
      formatDocument: () => {
        if (!readOnlyRef.current) {
          runAction('editor.action.formatDocument')
        }
      },
      toggleLineComment: () => {
        if (!readOnlyRef.current) {
          runAction('editor.action.commentLine')
        }
      },
      goToLine: () => {
        runAction('editor.action.gotoLine')
      },
      selectAll: () => {
        const model =
          typeof editorInstance.getModel === 'function'
            ? editorInstance.getModel()
            : null
        if (
          model &&
          typeof model.getFullModelRange === 'function' &&
          typeof editorInstance.setSelection === 'function'
        ) {
          editorInstance.setSelection(model.getFullModelRange())
          editorInstance.focus?.()
        } else {
          runAction('editor.action.selectAll')
        }
      },
      undo: () => {
        if (!readOnlyRef.current) {
          editorInstance.trigger?.('ide-command', 'undo', null)
        }
      },
      redo: () => {
        if (!readOnlyRef.current) {
          editorInstance.trigger?.('ide-command', 'redo', null)
        }
      },
      getSelectedText: () => {
        if (
          typeof editorInstance.getModel !== 'function' ||
          typeof editorInstance.getSelection !== 'function'
        ) {
          return ''
        }
        const model = editorInstance.getModel()
        const sel = editorInstance.getSelection()
        if (!model || !sel || typeof model.getValueInRange !== 'function') {
          return ''
        }
        return model.getValueInRange(sel)
      },
      revealPosition: (lineNumber: number, column: number) => {
        if (typeof editorInstance.setPosition === 'function') {
          editorInstance.setPosition({ lineNumber, column })
        }
        if (typeof editorInstance.revealLineInCenter === 'function') {
          editorInstance.revealLineInCenter(lineNumber)
        }
        editorInstance.focus?.()
      },
    }

    onControllerReady?.(handle)

    const disposables: Array<{ dispose: () => void }> = []
    if (typeof editorInstance.onDidChangeCursorPosition === 'function') {
      disposables.push(
        editorInstance.onDidChangeCursorPosition((ev) => {
          setCursorPosition({
            lineNumber: ev.position.lineNumber,
            column: ev.position.column,
          })
        }),
      )
    }
    if (typeof editorInstance.onDidChangeCursorSelection === 'function') {
      disposables.push(
        editorInstance.onDidChangeCursorSelection((ev) => {
          const model = editorInstance.getModel?.()
          if (model && typeof model.getValueInRange === 'function') {
            const text = model.getValueInRange(ev.selection)
            setSelectionLength(text.length)
          } else {
            setSelectionLength(0)
          }
        }),
      )
    }

    return () => {
      for (const d of disposables) {
        d.dispose()
      }
      onControllerReady?.(null)
    }
  }, [editorInstance, onControllerReady])

  // Subscribe to Monaco diagnostic markers -> feed IDE Problems panel
  useEffect(() => {
    if (!monacoInstance?.editor || typeof monacoInstance.editor.onDidChangeMarkers !== 'function') {
      return
    }
    const publishMarkers = () => {
      const lookup = new Map<string, { fileId: string; name: string }>()
      for (const tab of allTabsRef.current) {
        const normalized = tab.path.startsWith('/') ? tab.path : `/${tab.path}`
        lookup.set(tab.path, { fileId: tab.fileId, name: tab.name })
        lookup.set(normalized, { fileId: tab.fileId, name: tab.name })
      }
      onProblemsChangeRef.current?.(collectMonacoMarkers(monacoInstance, lookup))
    }

    publishMarkers()
    const sub = monacoInstance.editor.onDidChangeMarkers(() => {
      publishMarkers()
    })
    return () => {
      sub.dispose()
    }
  }, [monacoInstance, allTabs])

  const handleEditorMount: OnMount = useCallback((editor, monacoApi) => {
    setEditorInstance(editor)
    setMonacoInstance(monacoApi)
    registerMonacoIdeEnhancements(monacoApi)

    // Ensure JS/TS diagnostics remain enabled so Problems tab captures live syntax & type markers
    const tsLang = (monacoApi.languages as unknown as {
      typescript?: {
        typescriptDefaults?: { setDiagnosticsOptions?: (opts: Record<string, boolean>) => void }
        javascriptDefaults?: { setDiagnosticsOptions?: (opts: Record<string, boolean>) => void }
      }
    })?.typescript
    tsLang?.typescriptDefaults?.setDiagnosticsOptions?.({
      noSemanticValidation: false,
      noSyntaxValidation: false,
    })
    tsLang?.javascriptDefaults?.setDiagnosticsOptions?.({
      noSemanticValidation: false,
      noSyntaxValidation: false,
    })

    editor.addCommand(monacoApi.KeyMod.CtrlCmd | monacoApi.KeyCode.KeyS, () => {
      if (!readOnlyRef.current && activeTabIdRef.current) {
        onSaveRef.current(activeTabIdRef.current)
      }
    })

    if (typeof editor.addAction === 'function') {
      editor.addAction({
        id: 'syncengine.runSelectedCode',
        label: 'Run Selected Code in Terminal',
        contextMenuGroupId: 'navigation',
        contextMenuOrder: 1.5,
        run: (ed) => {
          const model = ed.getModel()
          const sel = ed.getSelection()
          if (!model || !sel) return
          const selected = model.getValueInRange(sel)
          if (selected.trim()) {
            onRunSelectionRef.current?.(selected)
          }
        },
      })
    }
  }, [])

  // Bind the active file's Phase 7 Yjs CRDT document and preserve per-file viewState
  useEffect(() => {
    if (
      previousFileIdRef.current &&
      previousFileIdRef.current !== activeFileId &&
      editorInstance &&
      typeof editorInstance.saveViewState === 'function'
    ) {
      const savedState = editorInstance.saveViewState()
      if (savedState) {
        viewStatesRef.current.set(previousFileIdRef.current, savedState)
      }
    }
    previousFileIdRef.current = activeFileId

    adapterRef.current?.dispose()
    adapterRef.current = null

    if (!editorInstance || !activeFileId || !activeFilePath) {
      return
    }

    let cancelled = false
    const bindModel = () => {
      if (cancelled) return
      const model = editorInstance.getModel()
      if (!model) return
      adapterRef.current?.dispose()
      adapterRef.current = bindCollaborativeModel(
        activeFileId,
        model as unknown as MonacoTextModelLike,
        editorInstance as unknown as CollaborativeEditorLike,
      )

      const restored = viewStatesRef.current.get(activeFileId)
      if (restored && typeof editorInstance.restoreViewState === 'function') {
        editorInstance.restoreViewState(restored)
      }
      if (typeof editorInstance.getPosition === 'function') {
        const pos = editorInstance.getPosition()
        if (pos) {
          setCursorPosition({
            lineNumber: pos.lineNumber,
            column: pos.column,
          })
        }
      }
    }

    // Wait one microtask if @monaco-editor/react is still swapping models for the new path
    queueMicrotask(bindModel)
    const viewStates = viewStatesRef.current

    return () => {
      cancelled = true
      if (
        activeFileId &&
        editorInstance &&
        typeof editorInstance.saveViewState === 'function'
      ) {
        const savedState = editorInstance.saveViewState()
        if (savedState) {
          viewStates.set(activeFileId, savedState)
        }
      }
      adapterRef.current?.dispose()
      adapterRef.current = null
    }
  }, [editorInstance, activeFileId, activeFilePath, bindCollaborativeModel])

  if (!activeTab) {
    if (hidden) return null
    return (
      <div className="flex flex-1 flex-col items-center justify-center bg-canvas px-6 py-12 text-center">
        <div className="mb-3 flex h-12 w-12 items-center justify-center rounded-xl border border-border bg-surface text-accent">
          <Code2 className="h-6 w-6" aria-hidden="true" />
        </div>
        <h2 className="text-base font-semibold text-ink">
          {readOnly
            ? 'Select a file to inspect'
            : 'Select or create a file to begin editing'}
        </h2>
        <p className="mt-1.5 max-w-md text-xs leading-relaxed text-ink-muted">
          {readOnly
            ? 'Choose a file from the workspace explorer on the left to view live collaborative edits in read-only mode.'
            : 'Choose a file from the explorer, press Ctrl+P for Quick Open, or Ctrl+Shift+P for Command Palette.'}
        </p>
        {!readOnly && (
          <div className="mt-4">
            <Button
              variant="primary"
              size="sm"
              leadingIcon={<FilePlus2 className="h-3.5 w-3.5" />}
              onClick={onCreateFirstFile}
            >
              Create New File
            </Button>
          </div>
        )}
      </div>
    )
  }

  return (
    <div className={hidden ? 'hidden' : 'flex min-h-0 flex-1 flex-col bg-canvas'}>
      <div className="min-h-0 flex-1">
        <Editor
          height="100%"
          theme={monacoTheme}
          path={activeTab.path}
          language={activeTab.language}
          onMount={handleEditorMount}
          loading={
            <div className="flex h-full items-center justify-center text-xs text-ink-muted">
              Loading Monaco Editor...
            </div>
          }
          options={{
            fontSize: editorPrefs.fontSize,
            fontFamily:
              "ui-monospace, SFMono-Regular, Menlo, Consolas, 'Liberation Mono', monospace",
            tabSize: editorPrefs.tabSize,
            insertSpaces: true,
            minimap: {
              enabled:
                editorPrefs.minimapEnabled &&
                (typeof window === 'undefined' || window.innerWidth >= 1024),
            },
            lineNumbers: editorPrefs.lineNumbers,
            folding: true,
            foldingHighlight: true,
            autoClosingBrackets: 'always',
            autoClosingQuotes: 'always',
            autoIndent: 'full',
            formatOnPaste: true,
            bracketPairColorization: {
              enabled: editorPrefs.bracketPairColorization,
            },
            guides: {
              bracketPairs: editorPrefs.bracketPairColorization,
              indentation: true,
            },
            parameterHints: { enabled: true },
            quickSuggestions: true,
            suggestOnTriggerCharacters: true,
            renderLineHighlight: 'all',
            multiCursorModifier: 'alt',
            mouseWheelZoom: true,
            cursorStyle: editorPrefs.cursorStyle,
            automaticLayout: true,
            scrollBeyondLastLine: false,
            smoothScrolling: !appearancePrefs.reducedMotion,
            wordWrap: editorPrefs.wordWrap,
            readOnly,
            padding: { top: 12, bottom: 12 },
          }}
        />
      </div>
      <footer className="flex items-center justify-between border-t border-border bg-sidebar px-4 py-1 text-[11px] text-ink-subtle">
        <div className="flex min-w-0 items-center gap-3">
          <span className="truncate font-mono">{activeTab.path}</span>
          <span className="hidden sm:inline">
            Ln {cursorPosition.lineNumber}, Col {cursorPosition.column}
            {selectionLength > 0 ? ` (${selectionLength} selected)` : ''}
          </span>
        </div>
        <div className="flex shrink-0 items-center gap-3">
          <span className="hidden md:inline">Spaces: {editorPrefs.tabSize}</span>
          <span>
            {activeTab.language} • rev {activeTab.revision} • seq{' '}
            {activeTab.crdtSequence}
          </span>
        </div>
      </footer>
    </div>
  )
}
