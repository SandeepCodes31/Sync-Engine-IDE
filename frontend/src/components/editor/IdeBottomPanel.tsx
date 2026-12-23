import {
  AlertTriangle,
  ArrowDownToLine,
  CheckCircle2,
  Clock,
  Eraser,
  Eye,
  History,
  Loader2,
  Maximize2,
  Minimize2,
  Play,
  RefreshCw,
  RotateCcw,
  Square,
  Terminal,
  X,
  XCircle,
} from 'lucide-react'
import { useState } from 'react'
import { useSettingsStore } from '../../store/settingsStore'
import {
  formatExecutionStatusLabel,
  formatSandboxStatusLabel,
  isTerminalExecutionStatus,
  type EditorProblemItem,
  type ExecutionCapabilities,
  type ExecutionHistoryItem,
  type ExecutionResult,
  type ExecutionStatus,
} from '../../types/execution'
import type { RevisionSummary } from '../../types/revision'
import { formatRelativeTime } from '../../utils/date'
import { Button } from '../ui/Button'
import {
  IntegratedTerminal,
  type IntegratedTerminalHandle,
} from './IntegratedTerminal'

export type IdeBottomTab = 'problems' | 'output' | 'terminal' | 'history'

interface IdeBottomPanelProps {
  fileName: string
  hasActiveFile: boolean
  activeTab: IdeBottomTab
  onSelectTab: (tab: IdeBottomTab) => void
  heightPx: number
  isMaximized: boolean
  onChangeHeight: (nextHeight: number) => void
  onToggleMaximize: () => void
  terminalRef: React.Ref<IntegratedTerminalHandle>
  terminalPromptLabel?: string
  result: ExecutionResult | null
  uiError: string | null
  problems: EditorProblemItem[]
  historyItems: ExecutionHistoryItem[]
  revisions: RevisionSummary[]
  revisionTotal: number
  isRevisionsLoading: boolean
  revisionsError: string | null
  canRestoreRevision: boolean
  capabilities: ExecutionCapabilities | null
  isLoadingCapabilities: boolean
  stdinValue: string
  onChangeStdin: (next: string) => void
  onRefreshHistory: () => void
  onInspectRevision: (revision: RevisionSummary) => void
  onRestoreRevision: (revision: RevisionSummary) => void
  onOpenRevisionDrawer: () => void
  onSendStdin: (input: string, eof?: boolean) => void
  onClearTerminal: () => void
  onRunRestart: () => void
  onCancel: () => void
  onClose: () => void
  onSelectProblem: (problem: EditorProblemItem) => void
}

function getStatusBadgeClasses(status: ExecutionStatus | null | undefined): string {
  switch (status) {
    case 'QUEUED':
    case 'STARTING':
    case 'COMPILING':
    case 'RUNNING':
      return 'border-sky-500/40 bg-sky-500/10 text-sky-300'
    case 'COMPLETED':
      return 'border-emerald-500/40 bg-emerald-500/10 text-emerald-300'
    case 'COMPILATION_ERROR':
    case 'RUNTIME_ERROR':
    case 'FAILED':
      return 'border-red-500/40 bg-red-500/10 text-red-300'
    case 'TIMEOUT':
    case 'CANCELLED':
      return 'border-amber-500/40 bg-amber-500/10 text-amber-300'
    default:
      return 'border-border bg-surface text-ink-muted'
  }
}

function renderStatusIcon(status: ExecutionStatus | null | undefined) {
  if (
    status === 'QUEUED' ||
    status === 'STARTING' ||
    status === 'COMPILING' ||
    status === 'RUNNING'
  ) {
    return <Loader2 className="h-3 w-3 animate-spin" aria-hidden="true" />
  }
  if (status === 'COMPLETED') {
    return <CheckCircle2 className="h-3 w-3" aria-hidden="true" />
  }
  if (status === 'TIMEOUT') {
    return <Clock className="h-3 w-3" aria-hidden="true" />
  }
  if (
    status === 'COMPILATION_ERROR' ||
    status === 'RUNTIME_ERROR' ||
    status === 'FAILED'
  ) {
    return <XCircle className="h-3 w-3" aria-hidden="true" />
  }
  return <Terminal className="h-3 w-3" aria-hidden="true" />
}

export function IdeBottomPanel({
  fileName,
  hasActiveFile,
  activeTab,
  onSelectTab,
  heightPx,
  isMaximized,
  onChangeHeight,
  onToggleMaximize,
  terminalRef,
  terminalPromptLabel,
  result,
  uiError,
  problems,
  historyItems,
  revisions,
  revisionTotal,
  isRevisionsLoading,
  revisionsError,
  canRestoreRevision,
  capabilities,
  isLoadingCapabilities,
  stdinValue,
  onChangeStdin,
  onRefreshHistory,
  onInspectRevision,
  onRestoreRevision,
  onOpenRevisionDrawer,
  onSendStdin,
  onClearTerminal,
  onRunRestart,
  onCancel,
  onClose,
  onSelectProblem,
}: IdeBottomPanelProps) {
  const terminalPrefs = useSettingsStore((s) => s.terminal)
  const setTerminalPrefs = useSettingsStore((s) => s.setTerminal)
  const [autoScroll, setAutoScroll] = useState(true)
  const [historySubTab, setHistorySubTab] = useState<'revisions' | 'executions'>('revisions')

  const status = result?.status ?? null
  const isActiveRun = status !== null && !isTerminalExecutionStatus(status)
  const hasOutputErrors = Boolean(
    uiError ||
      result?.compileOutput ||
      result?.stderr ||
      result?.errorMessage ||
      status === 'COMPILATION_ERROR' ||
      status === 'RUNTIME_ERROR' ||
      status === 'TIMEOUT' ||
      status === 'FAILED',
  )
  const hasExecutionOutputContent = Boolean(
    uiError ||
      result?.compileOutput ||
      result?.stdout ||
      result?.stderr ||
      result?.errorMessage ||
      result,
  )

  const handleResizePointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (e.button !== 0) return
    e.preventDefault()
    const target = e.currentTarget
    target.setPointerCapture(e.pointerId)
    const startY = e.clientY
    const startHeight = heightPx

    const onMove = (ev: PointerEvent) => {
      const delta = startY - ev.clientY
      const clamped = Math.max(150, Math.min(540, startHeight + delta))
      onChangeHeight(clamped)
    }

    const onUp = (ev: PointerEvent) => {
      try {
        target.releasePointerCapture(ev.pointerId)
      } catch {
        // Ignore capture release errors
      }
      window.removeEventListener('pointermove', onMove)
      window.removeEventListener('pointerup', onUp)
    }

    window.addEventListener('pointermove', onMove)
    window.addEventListener('pointerup', onUp)
  }

  return (
    <section
      aria-label="Integrated IDE Terminal and Output Panel"
      style={{ height: isMaximized ? '55vh' : `${heightPx}px` }}
      className="flex shrink-0 flex-col border-t border-border bg-sidebar text-xs"
    >
      <div
        role="separator"
        aria-orientation="horizontal"
        aria-label="Resize terminal panel"
        onPointerDown={handleResizePointerDown}
        className="h-1.5 w-full cursor-ns-resize bg-border/40 transition-colors hover:bg-accent/60"
      />

      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-border px-3 py-1">
        <div className="flex flex-wrap items-center gap-1" role="tablist" aria-label="Bottom panel views">
          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'problems'}
            onClick={() => onSelectTab('problems')}
            className={`inline-flex items-center gap-1.5 rounded px-2.5 py-1 text-[11px] font-medium uppercase tracking-wide transition-colors ${
              activeTab === 'problems'
                ? 'border-b-2 border-accent bg-surface-elevated text-ink'
                : 'text-ink-muted hover:text-ink'
            }`}
          >
            <AlertTriangle
              className={`h-3.5 w-3.5 ${problems.length > 0 ? 'text-red-400' : ''}`}
              aria-hidden="true"
            />
            Problems
            {problems.length > 0 && (
              <span className="rounded-full bg-red-500/20 px-1.5 py-0.2 text-[10px] text-red-300">
                {problems.length}
              </span>
            )}
          </button>

          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'output'}
            onClick={() => onSelectTab('output')}
            className={`inline-flex items-center gap-1.5 rounded px-2.5 py-1 text-[11px] font-medium uppercase tracking-wide transition-colors ${
              activeTab === 'output'
                ? 'border-b-2 border-accent bg-surface-elevated text-ink'
                : 'text-ink-muted hover:text-ink'
            }`}
          >
            Output
            {hasOutputErrors && (
              <span className="h-1.5 w-1.5 rounded-full bg-red-400" aria-hidden="true" />
            )}
          </button>

          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'terminal'}
            onClick={() => onSelectTab('terminal')}
            className={`inline-flex items-center gap-1.5 rounded px-2.5 py-1 text-[11px] font-medium uppercase tracking-wide transition-colors ${
              activeTab === 'terminal'
                ? 'border-b-2 border-accent bg-surface-elevated text-ink'
                : 'text-ink-muted hover:text-ink'
            }`}
          >
            <Terminal className="h-3.5 w-3.5" aria-hidden="true" />
            Terminal
          </button>

          <button
            type="button"
            role="tab"
            aria-selected={activeTab === 'history'}
            onClick={() => onSelectTab('history')}
            className={`inline-flex items-center gap-1.5 rounded px-2.5 py-1 text-[11px] font-medium uppercase tracking-wide transition-colors ${
              activeTab === 'history'
                ? 'border-b-2 border-accent bg-surface-elevated text-ink'
                : 'text-ink-muted hover:text-ink'
            }`}
          >
            <History className="h-3.5 w-3.5" aria-hidden="true" />
            History
          </button>
        </div>

        <div className="flex flex-wrap items-center gap-1.5">
          {!result && (capabilities || isLoadingCapabilities) && (
            <span
              role="status"
              data-testid="execution-status-badge"
              title={capabilities?.sandboxMessage ?? undefined}
              className={`inline-flex items-center gap-1.5 rounded border px-2 py-0.5 text-[11px] font-medium ${
                capabilities?.sandboxAvailable
                  ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-300'
                  : 'border-amber-500/40 bg-amber-500/10 text-amber-200'
              }`}
            >
              {isLoadingCapabilities && <Loader2 className="h-3 w-3 animate-spin" aria-hidden="true" />}
              <span>
                {formatSandboxStatusLabel(
                  capabilities?.sandboxStatus,
                  isLoadingCapabilities,
                  capabilities?.sandboxAvailable,
                )}
              </span>
            </span>
          )}
          {result && (
            <span
              role="status"
              aria-live="polite"
              data-testid="execution-status-badge"
              className={`inline-flex items-center gap-1.5 rounded border px-2 py-0.5 text-[11px] font-medium ${getStatusBadgeClasses(
                status,
              )}`}
            >
              {renderStatusIcon(status)}
              <span>{formatExecutionStatusLabel(status)}</span>
            </span>
          )}

          {result && result.exitCode !== null && (
            <span className="rounded border border-border bg-canvas px-2 py-0.5 font-mono text-[11px] text-ink-muted">
              exit {result.exitCode}
            </span>
          )}

          {result && result.executionTimeMs > 0 && (
            <span className="rounded border border-border bg-canvas px-2 py-0.5 font-mono text-[11px] text-ink-muted">
              {result.executionTimeMs} ms
            </span>
          )}

          {activeTab === 'terminal' && (
            <>
              <button
                type="button"
                onClick={() =>
                  setTerminalPrefs({
                    ...terminalPrefs,
                    fontSize: Math.max(10, terminalPrefs.fontSize - 1),
                  })
                }
                title="Decrease terminal font size"
                aria-label="Decrease terminal font size"
                className="rounded px-1.5 py-0.5 font-mono text-[11px] text-ink-muted hover:bg-surface-elevated hover:text-ink"
              >
                A-
              </button>
              <button
                type="button"
                onClick={() =>
                  setTerminalPrefs({
                    ...terminalPrefs,
                    fontSize: Math.min(20, terminalPrefs.fontSize + 1),
                  })
                }
                title="Increase terminal font size"
                aria-label="Increase terminal font size"
                className="rounded px-1.5 py-0.5 font-mono text-[11px] text-ink-muted hover:bg-surface-elevated hover:text-ink"
              >
                A+
              </button>
              <button
                type="button"
                onClick={() => setAutoScroll((v) => !v)}
                aria-pressed={autoScroll}
                title={autoScroll ? 'Auto-scroll enabled' : 'Auto-scroll paused'}
                className={`rounded p-1 transition-colors ${
                  autoScroll
                    ? 'bg-accent/15 text-accent'
                    : 'text-ink-muted hover:bg-surface-elevated hover:text-ink'
                }`}
              >
                <ArrowDownToLine className="h-3.5 w-3.5" aria-hidden="true" />
              </button>
              <button
                type="button"
                onClick={onClearTerminal}
                title="Clear terminal"
                aria-label="Clear terminal"
                className="rounded p-1 text-ink-muted hover:bg-surface-elevated hover:text-ink"
              >
                <Eraser className="h-3.5 w-3.5" aria-hidden="true" />
              </button>
            </>
          )}

          {isActiveRun ? (
            <Button
              variant="secondary"
              size="sm"
              leadingIcon={<Square className="h-3 w-3 text-amber-300" />}
              onClick={onCancel}
              aria-label="Stop execution"
            >
              Stop
            </Button>
          ) : (
            <button
              type="button"
              disabled={!hasActiveFile}
              onClick={onRunRestart}
              title={hasActiveFile ? `Re-run ${fileName} (F5)` : 'Open a file to run'}
              aria-label="Restart execution"
              className="inline-flex items-center gap-1 rounded border border-border bg-surface px-2 py-0.5 text-[11px] text-ink-muted hover:bg-surface-elevated hover:text-ink disabled:opacity-50"
            >
              <Play className="h-3 w-3 text-accent" aria-hidden="true" />
              Restart
            </button>
          )}

          <button
            type="button"
            onClick={onToggleMaximize}
            aria-label={isMaximized ? 'Restore panel size' : 'Maximize panel size'}
            title={isMaximized ? 'Restore panel size' : 'Maximize panel size'}
            className="rounded p-1 text-ink-muted hover:bg-surface-elevated hover:text-ink"
          >
            {isMaximized ? (
              <Minimize2 className="h-3.5 w-3.5" aria-hidden="true" />
            ) : (
              <Maximize2 className="h-3.5 w-3.5" aria-hidden="true" />
            )}
          </button>

          <button
            type="button"
            onClick={onClose}
            aria-label="Close terminal panel"
            title="Close panel (Ctrl+`)"
            className="rounded p-1 text-ink-muted hover:bg-surface-elevated hover:text-ink"
          >
            <X className="h-3.5 w-3.5" aria-hidden="true" />
          </button>
        </div>
      </div>

      <div className="min-h-0 flex-1 overflow-hidden bg-canvas">
        <div className={activeTab === 'terminal' ? 'flex h-full min-h-0 flex-col' : 'hidden'}>
          <div className="flex items-start gap-2 border-b border-border bg-sidebar/50 px-3 py-1.5">
            <div className="mt-0.5 flex shrink-0 flex-col gap-0.5">
              <label
                htmlFor="execution-stdin-input"
                className="font-mono text-[10px] font-semibold uppercase tracking-wide text-ink-muted"
              >
                Pre-supplied Input (stdin)
              </label>
              {stdinValue.length > 0 && (
                <div className="flex items-center gap-1.5 text-[10px] text-ink-subtle">
                  <span>
                    {stdinValue.split(/\r?\n/).length}{' '}
                    {stdinValue.split(/\r?\n/).length === 1 ? 'line' : 'lines'}
                  </span>
                  <button
                    type="button"
                    onClick={() => onChangeStdin('')}
                    className="text-accent hover:underline"
                  >
                    Clear
                  </button>
                </div>
              )}
            </div>
            <textarea
              id="execution-stdin-input"
              data-testid="execution-stdin-input"
              aria-label="Program standard input (stdin)"
              rows={2}
              value={stdinValue}
              onChange={(e) => onChangeStdin(e.target.value)}
              placeholder="Enter all required input lines before clicking Run (one line per prompt)..."
              className="min-h-[2.25rem] max-h-24 min-w-0 flex-1 resize-y rounded border border-border bg-canvas px-2 py-1 font-mono text-[11px] text-ink placeholder:text-ink-subtle focus:border-accent focus:outline-none"
            />
            {capabilities && !capabilities.interactiveStdinSupported && (
              <span className="mt-1 hidden shrink-0 text-[10px] text-ink-subtle sm:inline">
                Sent upfront on Run (non-interactive)
              </span>
            )}
          </div>
          <div className="min-h-0 flex-1 overflow-hidden">
            <IntegratedTerminal
              terminalRef={terminalRef}
              fontSize={terminalPrefs.fontSize}
              autoScroll={autoScroll}
              onAutoScrollChange={setAutoScroll}
              isVisible={activeTab === 'terminal'}
              isProcessRunning={isActiveRun}
              interactiveStdinSupported={Boolean(capabilities?.interactiveStdinSupported)}
              promptLabel={terminalPromptLabel}
              onSendStdinLine={onSendStdin}
              onInterruptProcess={onCancel}
            />
          </div>
        </div>

        {activeTab === 'problems' && (
          <div className="h-full overflow-auto p-3" data-testid="bottom-panel-problems">
            {problems.length === 0 && !uiError && !result?.compileOutput && !result?.errorMessage ? (
              <p className="text-ink-subtle">No problems detected in active editor files.</p>
            ) : (
              <ul className="space-y-1.5">
                {uiError && (
                  <li className="rounded border border-red-500/30 bg-red-500/10 px-3 py-2 text-red-200">
                    {uiError}
                  </li>
                )}
                {result?.errorMessage && (
                  <li className="rounded border border-red-500/30 bg-red-500/10 px-3 py-2 text-red-200">
                    {result.errorMessage}
                  </li>
                )}
                {result?.compileOutput && (
                  <li className="rounded border border-red-500/30 bg-surface p-2.5 font-mono text-red-200">
                    <div className="mb-1 text-[10px] font-semibold uppercase text-red-300">
                      Compiler Diagnostic ({fileName})
                    </div>
                    <pre
                      data-testid="execution-compile-output"
                      className="whitespace-pre-wrap break-words"
                    >
                      {result.compileOutput}
                    </pre>
                  </li>
                )}
                {problems.map((p) => (
                  <li key={p.id}>
                    <button
                      type="button"
                      onClick={() => onSelectProblem(p)}
                      className="flex w-full items-start justify-between gap-3 rounded border border-border bg-surface px-3 py-2 text-left hover:bg-surface-elevated"
                    >
                      <div className="min-w-0 flex-1">
                        <span
                          className={`mr-2 font-semibold uppercase ${
                            p.severity === 'error'
                              ? 'text-red-400'
                              : p.severity === 'warning'
                                ? 'text-amber-300'
                                : 'text-sky-300'
                          }`}
                        >
                          {p.severity}
                        </span>
                        <span className="text-ink">{p.message}</span>
                      </div>
                      <span className="shrink-0 font-mono text-[11px] text-ink-subtle">
                        {p.fileName}:{p.line}:{p.column}
                      </span>
                    </button>
                  </li>
                ))}
              </ul>
            )}
          </div>
        )}

        {activeTab === 'output' && (
          <div className="h-full space-y-2.5 overflow-auto p-3" data-testid="bottom-panel-output">
            {!hasExecutionOutputContent ? (
              <p className="text-ink-subtle">
                No execution output yet. Click Run (F5) or run a file command in Terminal to view output.
              </p>
            ) : (
              <>
                {uiError && (
                  <div
                    role="alert"
                    className="rounded border border-red-500/30 bg-red-500/10 px-3 py-2 text-red-200"
                  >
                    {uiError}
                  </div>
                )}
                {result?.compileOutput && (
                  <div>
                    <h3 className="mb-1 text-[11px] font-semibold uppercase tracking-wide text-red-300">
                      Compiler Output
                    </h3>
                    <pre className="whitespace-pre-wrap break-words rounded border border-red-500/20 bg-surface p-2.5 font-mono text-red-200">
                      {result.compileOutput}
                    </pre>
                  </div>
                )}
                {result?.stdout ? (
                  <div>
                    <h3 className="mb-1 text-[11px] font-semibold uppercase tracking-wide text-ink-muted">
                      Standard Output ({fileName})
                    </h3>
                    <pre className="whitespace-pre-wrap break-words rounded border border-border bg-surface p-2.5 font-mono text-ink">
                      {result.stdout}
                    </pre>
                  </div>
                ) : (
                  result &&
                  !result.stderr &&
                  !result.compileOutput &&
                  isTerminalExecutionStatus(result.status) && (
                    <p className="text-ink-subtle">
                      Execution finished ({formatExecutionStatusLabel(result.status)}) with no standard output.
                    </p>
                  )
                )}
                {result?.stderr && (
                  <div>
                    <h3 className="mb-1 text-[11px] font-semibold uppercase tracking-wide text-amber-300">
                      Standard Error
                    </h3>
                    <pre
                      data-testid="execution-stderr"
                      className="whitespace-pre-wrap break-words rounded border border-border bg-surface p-2.5 font-mono text-red-200"
                    >
                      {result.stderr}
                    </pre>
                  </div>
                )}
              </>
            )}
          </div>
        )}

        {activeTab === 'history' && (
          <div className="flex h-full flex-col overflow-hidden p-3" data-testid="bottom-panel-history">
            <div className="mb-2.5 flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-1.5">
                <button
                  type="button"
                  onClick={() => setHistorySubTab('revisions')}
                  className={`rounded border px-2 py-0.5 text-[11px] font-medium transition-colors ${
                    historySubTab === 'revisions'
                      ? 'border-accent/50 bg-accent-soft text-ink'
                      : 'border-border bg-surface text-ink-muted hover:text-ink'
                  }`}
                >
                  File Revisions ({hasActiveFile ? revisionTotal || revisions.length : 0})
                </button>
                <button
                  type="button"
                  onClick={() => setHistorySubTab('executions')}
                  className={`rounded border px-2 py-0.5 text-[11px] font-medium transition-colors ${
                    historySubTab === 'executions'
                      ? 'border-accent/50 bg-accent-soft text-ink'
                      : 'border-border bg-surface text-ink-muted hover:text-ink'
                  }`}
                >
                  Execution Runs ({historyItems.length})
                </button>
              </div>

              <div className="flex items-center gap-2">
                {hasActiveFile && (
                  <button
                    type="button"
                    onClick={onOpenRevisionDrawer}
                    className="rounded border border-border bg-surface px-2 py-0.5 text-[11px] text-accent hover:bg-surface-elevated"
                  >
                    Open Diff &amp; Timeline
                  </button>
                )}
                <button
                  type="button"
                  onClick={onRefreshHistory}
                  aria-label="Refresh history"
                  className="inline-flex items-center gap-1 rounded border border-border bg-surface px-2 py-0.5 text-[11px] text-ink-muted hover:bg-surface-elevated hover:text-ink"
                >
                  <RefreshCw className="h-3 w-3" aria-hidden="true" />
                  Refresh
                </button>
              </div>
            </div>

            <div className="min-h-0 flex-1 overflow-auto">
              {historySubTab === 'revisions' ? (
                !hasActiveFile ? (
                  <p className="text-ink-subtle">
                    Open a file in the editor to view its persisted revision history.
                  </p>
                ) : isRevisionsLoading ? (
                  <p className="text-ink-muted">Loading revisions for {fileName}...</p>
                ) : revisionsError ? (
                  <div className="rounded border border-red-500/30 bg-red-500/10 px-3 py-2 text-red-200">
                    {revisionsError}
                  </div>
                ) : revisions.length === 0 ? (
                  <p className="text-ink-subtle">
                    No persisted revisions recorded for {fileName} yet. Edit or save to create revisions.
                  </p>
                ) : (
                  <div className="space-y-1.5">
                    {revisions.map((rev) => (
                      <div
                        key={rev.id}
                        className="flex flex-wrap items-center justify-between gap-2 rounded border border-border bg-surface px-3 py-2"
                      >
                        <div className="min-w-0 flex-1">
                          <div className="flex flex-wrap items-center gap-2">
                            <span className="font-mono font-semibold text-accent">
                              Rev #{rev.revisionNumber}
                            </span>
                            <span className="truncate font-medium text-ink">
                              {rev.message || rev.type}
                            </span>
                            <span className="text-ink-subtle">by {rev.authorDisplayName}</span>
                          </div>
                          <p className="mt-0.5 text-[10px] text-ink-subtle">
                            {formatRelativeTime(rev.createdAt)} • {rev.visibleLength} chars • {rev.lineCount} lines
                          </p>
                        </div>

                        <div className="flex shrink-0 items-center gap-1.5">
                          <button
                            type="button"
                            onClick={() => onInspectRevision(rev)}
                            className="inline-flex items-center gap-1 rounded border border-border bg-canvas px-2 py-1 text-[11px] text-ink-muted hover:border-border-strong hover:text-ink"
                          >
                            <Eye className="h-3 w-3" aria-hidden="true" />
                            Inspect
                          </button>
                          {canRestoreRevision && (
                            <button
                              type="button"
                              onClick={() => onRestoreRevision(rev)}
                              className="inline-flex items-center gap-1 rounded border border-border bg-canvas px-2 py-1 text-[11px] text-accent hover:border-accent/50 hover:bg-accent/10"
                            >
                              <RotateCcw className="h-3 w-3" aria-hidden="true" />
                              Restore
                            </button>
                          )}
                        </div>
                      </div>
                    ))}
                  </div>
                )
              ) : historyItems.length === 0 ? (
                <p className="text-ink-subtle">
                  No execution history recorded in this session yet.
                </p>
              ) : (
                <div className="space-y-1.5">
                  {historyItems.map((item) => (
                    <div
                      key={item.executionId}
                      className="flex flex-wrap items-center justify-between gap-2 rounded border border-border bg-surface px-3 py-2"
                    >
                      <div className="flex items-center gap-2">
                        <span
                          className={`rounded border px-1.5 py-0.5 text-[10px] font-medium ${getStatusBadgeClasses(
                            item.status,
                          )}`}
                        >
                          {formatExecutionStatusLabel(item.status)}
                        </span>
                        <span className="font-mono text-ink">
                          {item.fileName ?? item.language}
                        </span>
                        <span className="text-ink-subtle">by {item.actorUsername}</span>
                      </div>
                      <div className="flex items-center gap-2 font-mono text-[11px] text-ink-muted">
                        {item.exitCode !== null && <span>exit {item.exitCode}</span>}
                        <span>{item.executionTimeMs} ms</span>
                      </div>
                    </div>
                  ))}
                </div>
              )}
            </div>
          </div>
        )}
      </div>
    </section>
  )
}
