import {
  AlertCircle,
  BookmarkPlus,
  Eye,
  GitCompare,
  History,
  Loader2,
  RefreshCw,
  RotateCcw,
  X,
} from 'lucide-react'
import { useState, type FormEvent } from 'react'
import type { RevisionSummary, RevisionType } from '../../types/revision'
import { Button } from '../ui/Button'

interface RevisionHistoryPanelProps {
  activeFileName: string | null
  revisions: RevisionSummary[]
  totalElements: number
  hasNext: boolean
  isLoading: boolean
  isLoadingMore: boolean
  errorMessage: string | null
  isUnauthorized: boolean
  selectedPreviewId: string | null
  compareBaseId: string | null
  compareTargetId: string | null
  isCreatingCheckpoint: boolean
  isOffline: boolean
  readOnly?: boolean
  onClose: () => void
  onRetry: () => void
  onLoadMore: () => void
  onSelectPreview: (revision: RevisionSummary) => void
  onSelectCompareBase: (revisionId: string) => void
  onSelectCompareTarget: (revisionId: string) => void
  onComparePair: (baseId: string, targetId: string) => void
  onRequestRestore: (revision: RevisionSummary) => void
  onCreateCheckpoint: (message: string) => Promise<void>
}

function formatTypeBadge(type: RevisionType): { label: string; className: string } {
  switch (type) {
    case 'INITIAL':
      return {
        label: 'Created',
        className: 'border-sky-500/40 bg-sky-500/10 text-sky-300',
      }
    case 'MANUAL':
      return {
        label: 'Checkpoint',
        className: 'border-emerald-500/40 bg-emerald-500/10 text-emerald-300',
      }
    case 'RESTORATION':
      return {
        label: 'Restored',
        className: 'border-amber-500/40 bg-amber-500/10 text-amber-300',
      }
    default:
      return {
        label: 'Auto',
        className: 'border-border bg-canvas text-ink-muted',
      }
  }
}

export function RevisionHistoryPanel({
  activeFileName,
  revisions,
  totalElements,
  hasNext,
  isLoading,
  isLoadingMore,
  errorMessage,
  isUnauthorized,
  selectedPreviewId,
  compareBaseId,
  compareTargetId,
  isCreatingCheckpoint,
  isOffline,
  readOnly = false,
  onClose,
  onRetry,
  onLoadMore,
  onSelectPreview,
  onSelectCompareBase,
  onSelectCompareTarget,
  onComparePair,
  onRequestRestore,
  onCreateCheckpoint,
}: RevisionHistoryPanelProps) {
  const [checkpointMessage, setCheckpointMessage] = useState('')

  const handleSubmitCheckpoint = async (e: FormEvent) => {
    e.preventDefault()
    await onCreateCheckpoint(checkpointMessage)
    setCheckpointMessage('')
  }

  return (
    <aside
      aria-label="Revision History"
      className="flex max-h-72 shrink-0 flex-col border-t border-border bg-sidebar lg:max-h-none lg:w-80 lg:border-t-0 lg:border-l"
    >
      <div className="flex items-center justify-between border-b border-border px-3 py-2">
        <div className="flex min-w-0 items-center gap-2">
          <History className="h-3.5 w-3.5 shrink-0 text-accent" aria-hidden="true" />
          <span className="truncate text-xs font-semibold text-ink">
            History {totalElements > 0 ? `(${totalElements})` : ''}
          </span>
        </div>
        <div className="flex items-center gap-1">
          <button
            type="button"
            onClick={onRetry}
            aria-label="Refresh revision history"
            title="Refresh history"
            className="rounded p-1 text-ink-muted hover:bg-surface-elevated hover:text-ink"
          >
            <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
          </button>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close revision history panel"
            title="Close History"
            className="rounded p-1 text-ink-muted hover:bg-surface-elevated hover:text-ink"
          >
            <X className="h-3.5 w-3.5" aria-hidden="true" />
          </button>
        </div>
      </div>

      {activeFileName && (
        <div className="border-b border-border/60 bg-surface/50 px-3 py-1.5 text-[11px] text-ink-muted">
          File: <span className="font-mono text-ink">{activeFileName}</span>
        </div>
      )}

      {activeFileName && !isUnauthorized && !readOnly && (
        <form
          onSubmit={(e) => void handleSubmitCheckpoint(e)}
          className="space-y-1.5 border-b border-border px-3 py-2"
        >
          <input
            type="text"
            maxLength={240}
            value={checkpointMessage}
            onChange={(e) => setCheckpointMessage(e.target.value)}
            placeholder="Checkpoint name (optional)..."
            aria-label="Manual checkpoint description"
            disabled={isOffline || isCreatingCheckpoint}
            className="w-full rounded-md border border-border bg-canvas px-2.5 py-1.5 text-xs text-ink placeholder:text-ink-subtle focus:border-accent focus:outline-none disabled:opacity-50"
          />
          <Button
            type="submit"
            variant="secondary"
            size="sm"
            className="w-full"
            disabled={isOffline || isCreatingCheckpoint}
            leadingIcon={<BookmarkPlus className="h-3 w-3" />}
          >
            {isCreatingCheckpoint ? 'Saving checkpoint...' : 'Create checkpoint'}
          </Button>
        </form>
      )}

      {compareBaseId && compareTargetId && (
        <div className="flex items-center justify-between border-b border-border bg-surface px-3 py-1.5 text-[11px]">
          <span className="text-ink-muted">2 revisions selected</span>
          <Button
            variant="primary"
            size="sm"
            leadingIcon={<GitCompare className="h-3 w-3" />}
            onClick={() => onComparePair(compareBaseId, compareTargetId)}
          >
            Compare selected
          </Button>
        </div>
      )}

      <div className="flex-1 space-y-2 overflow-y-auto px-2.5 py-2">
        {isLoading ? (
          <div
            role="status"
            aria-live="polite"
            className="flex items-center justify-center gap-2 py-8 text-xs text-ink-muted"
          >
            <Loader2 className="h-3.5 w-3.5 animate-spin text-accent" aria-hidden="true" />
            <span>Loading revision history...</span>
          </div>
        ) : isUnauthorized ? (
          <div
            role="alert"
            className="rounded-md border border-red-500/40 bg-red-500/10 p-3 text-xs text-red-200"
          >
            <p className="font-semibold">Permission denied</p>
            <p className="mt-1 opacity-90">
              {errorMessage ?? 'You do not have permission to view this document history.'}
            </p>
          </div>
        ) : errorMessage ? (
          <div
            role="alert"
            className="space-y-2 rounded-md border border-red-500/40 bg-red-500/10 p-3 text-xs text-red-200"
          >
            <div className="flex items-start gap-1.5">
              <AlertCircle className="mt-0.5 h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span>{errorMessage}</span>
            </div>
            <Button variant="secondary" size="sm" onClick={onRetry}>
              Retry
            </Button>
          </div>
        ) : revisions.length === 0 ? (
          <p className="rounded-md border border-dashed border-border px-3 py-6 text-center text-xs text-ink-muted">
            No revision history recorded for this file yet.
          </p>
        ) : (
          <>
            {revisions.map((rev, idx) => {
              const badge = formatTypeBadge(rev.type)
              const isPreviewSelected = selectedPreviewId === rev.id
              const isBase = compareBaseId === rev.id
              const isTarget = compareTargetId === rev.id
              const previousRev = revisions[idx + 1]

              return (
                <div
                  key={rev.id}
                  className={`space-y-1.5 rounded-md border p-2.5 text-xs transition-colors ${
                    isPreviewSelected
                      ? 'border-accent bg-accent/5'
                      : 'border-border bg-surface/60 hover:border-border-strong'
                  }`}
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="font-semibold text-ink">
                      Revision #{rev.revisionNumber}
                    </span>
                    <span
                      className={`rounded border px-1.5 py-0.5 text-[10px] font-medium ${badge.className}`}
                    >
                      {badge.label}
                    </span>
                  </div>

                  {rev.message && (
                    <p className="line-clamp-2 text-[11px] text-ink-muted">{rev.message}</p>
                  )}

                  <div className="flex items-center justify-between text-[10px] text-ink-subtle">
                    <span>
                      {rev.authorType === 'SYSTEM'
                        ? 'System'
                        : rev.authorDisplayName}
                    </span>
                    <span>{new Date(rev.createdAt).toLocaleString()}</span>
                  </div>

                  <div className="flex flex-wrap items-center gap-1 pt-1">
                    <button
                      type="button"
                      onClick={() => onSelectPreview(rev)}
                      className="inline-flex items-center gap-1 rounded border border-border bg-canvas px-2 py-0.5 text-[11px] text-ink-muted hover:border-border-strong hover:text-ink"
                    >
                      <Eye className="h-3 w-3" aria-hidden="true" />
                      Preview
                    </button>

                    {previousRev && (
                      <button
                        type="button"
                        onClick={() => onComparePair(previousRev.id, rev.id)}
                        title={`Compare #${previousRev.revisionNumber} vs #${rev.revisionNumber}`}
                        className="inline-flex items-center gap-1 rounded border border-border bg-canvas px-2 py-0.5 text-[11px] text-ink-muted hover:border-border-strong hover:text-ink"
                      >
                        <GitCompare className="h-3 w-3" aria-hidden="true" />
                        Diff prev
                      </button>
                    )}

                    <button
                      type="button"
                      onClick={() => onSelectCompareBase(rev.id)}
                      className={`rounded border px-1.5 py-0.5 text-[10px] ${
                        isBase
                          ? 'border-accent bg-accent/15 text-accent'
                          : 'border-border bg-canvas text-ink-subtle hover:text-ink'
                      }`}
                    >
                      {isBase ? 'Base ✓' : 'Base'}
                    </button>

                    <button
                      type="button"
                      onClick={() => onSelectCompareTarget(rev.id)}
                      className={`rounded border px-1.5 py-0.5 text-[10px] ${
                        isTarget
                          ? 'border-accent bg-accent/15 text-accent'
                          : 'border-border bg-canvas text-ink-subtle hover:text-ink'
                      }`}
                    >
                      {isTarget ? 'Target ✓' : 'Target'}
                    </button>

                    {!readOnly && (
                      <button
                        type="button"
                        disabled={isOffline}
                        onClick={() => onRequestRestore(rev)}
                        className="ml-auto inline-flex items-center gap-1 rounded border border-amber-500/40 bg-amber-500/10 px-2 py-0.5 text-[11px] text-amber-200 hover:bg-amber-500/20 disabled:opacity-50"
                      >
                        <RotateCcw className="h-3 w-3" aria-hidden="true" />
                        Restore
                      </button>
                    )}
                  </div>
                </div>
              )
            })}

            {hasNext && (
              <Button
                variant="secondary"
                size="sm"
                className="w-full"
                disabled={isLoadingMore}
                onClick={onLoadMore}
              >
                {isLoadingMore ? 'Loading more...' : 'Load older revisions'}
              </Button>
            )}
          </>
        )}
      </div>
    </aside>
  )
}
