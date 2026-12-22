import Editor, { DiffEditor } from '@monaco-editor/react'
import { AlertTriangle, Eye, GitCompare, RotateCcw, ShieldCheck, X } from 'lucide-react'
import { useState } from 'react'
import type { RevisionDetail, RevisionDiff } from '../../types/revision'
import { Button } from '../ui/Button'

interface RevisionPreviewAndDiffProps {
  language: string
  previewDetail: RevisionDetail | null
  diffResult: RevisionDiff | null
  isLoadingContent: boolean
  inspectError: string | null
  canRestore: boolean
  onRestoreRevision: (revisionId: string, revisionNumber: number) => void
  onExit: () => void
}

function formatTimestamp(iso: string): string {
  try {
    return new Date(iso).toLocaleString()
  } catch {
    return iso
  }
}

export function RevisionPreviewAndDiff({
  language,
  previewDetail,
  diffResult,
  isLoadingContent,
  inspectError,
  canRestore,
  onRestoreRevision,
  onExit,
}: RevisionPreviewAndDiffProps) {
  const [diffViewMode, setDiffViewMode] = useState<'monaco' | 'summary'>('monaco')

  if (isLoadingContent) {
    return (
      <section
        aria-label="Revision inspection loading"
        className="flex min-h-0 flex-1 flex-col items-center justify-center bg-canvas px-6 text-xs text-ink-muted"
      >
        Loading historical revision...
      </section>
    )
  }

  if (inspectError) {
    return (
      <section
        aria-label="Revision inspection error"
        role="alert"
        className="flex min-h-0 flex-1 flex-col items-center justify-center gap-3 bg-canvas px-6 text-center"
      >
        <p className="text-sm font-medium text-red-300">{inspectError}</p>
        <Button variant="secondary" size="sm" onClick={onExit}>
          Return to Live Editor
        </Button>
      </section>
    )
  }

  if (diffResult) {
    const baseText = diffResult.lines
      .filter((line) => line.type !== 'ADDED')
      .map((line) => line.baseLine ?? '')
      .join('\n')
    const targetText = diffResult.lines
      .filter((line) => line.type !== 'DELETED')
      .map((line) => line.targetLine ?? '')
      .join('\n')

    return (
      <section
        aria-label="Revision comparison view"
        className="flex min-h-0 flex-1 flex-col bg-canvas"
      >
        <div className="flex flex-wrap items-center justify-between gap-2 border-b border-border bg-surface/80 px-4 py-2 text-xs">
          <div className="flex flex-wrap items-center gap-2">
            <span className="inline-flex items-center gap-1.5 font-semibold text-ink">
              <GitCompare className="h-3.5 w-3.5 text-accent" aria-hidden="true" />
              Comparing Revision #{diffResult.baseRevision.revisionNumber} → Revision #
              {diffResult.targetRevision.revisionNumber}
            </span>
            <span className="text-ink-subtle">
              ({formatTimestamp(diffResult.baseRevision.createdAt)} →{' '}
              {formatTimestamp(diffResult.targetRevision.createdAt)})
            </span>
            {diffResult.identical ? (
              <span className="rounded border border-border bg-canvas px-2 py-0.5 text-[11px] text-ink-muted">
                No differences
              </span>
            ) : (
              <span className="inline-flex items-center gap-2 font-mono text-[11px]">
                <span className="text-emerald-300">+{diffResult.addedLines} added</span>
                <span className="text-red-300">-{diffResult.deletedLines} deleted</span>
                <span className="text-amber-300">~{diffResult.modifiedLines} modified</span>
              </span>
            )}
          </div>

          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={() =>
                setDiffViewMode((prev) => (prev === 'monaco' ? 'summary' : 'monaco'))
              }
              className="rounded border border-border bg-surface px-2 py-1 text-[11px] text-ink-muted hover:bg-surface-elevated hover:text-ink"
            >
              {diffViewMode === 'monaco' ? 'Structured Lines' : 'Monaco Diff'}
            </button>
            <Button
              variant="secondary"
              size="sm"
              leadingIcon={<X className="h-3.5 w-3.5" />}
              onClick={onExit}
            >
              Exit compare
            </Button>
          </div>
        </div>

        <div className="min-h-0 flex-1 overflow-auto">
          {diffViewMode === 'monaco' ? (
            <DiffEditor
              height="100%"
              theme="vs-dark"
              language={language}
              original={baseText}
              modified={targetText}
              options={{
                readOnly: true,
                originalEditable: false,
                renderSideBySide: true,
                minimap: { enabled: false },
                automaticLayout: true,
              }}
            />
          ) : (
            <div className="divide-y divide-border/50 font-mono text-xs">
              {diffResult.lines.length === 0 ? (
                <p className="p-4 text-ink-muted">Both revisions are empty.</p>
              ) : (
                diffResult.lines.map((line, index) => {
                  const rowBg =
                    line.type === 'ADDED'
                      ? 'bg-emerald-500/10 text-emerald-200'
                      : line.type === 'DELETED'
                        ? 'bg-red-500/10 text-red-200'
                        : line.type === 'MODIFIED'
                          ? 'bg-amber-500/10 text-amber-200'
                          : 'text-ink-muted'
                  const marker =
                    line.type === 'ADDED'
                      ? '+'
                      : line.type === 'DELETED'
                        ? '-'
                        : line.type === 'MODIFIED'
                          ? '~'
                          : ' '
                  const displayLine =
                    line.type === 'MODIFIED'
                      ? `${line.baseLine ?? ''}  ⇒  ${line.targetLine ?? ''}`
                      : (line.targetLine ?? line.baseLine ?? '')
                  return (
                    <div
                      key={`${index}-${line.type}-${line.baseLineNumber ?? 'x'}-${line.targetLineNumber ?? 'y'}`}
                      className={`flex items-baseline gap-3 px-4 py-1 ${rowBg}`}
                    >
                      <span className="w-8 shrink-0 text-right text-[11px] opacity-60">
                        {line.baseLineNumber ?? ''}
                      </span>
                      <span className="w-8 shrink-0 text-right text-[11px] opacity-60">
                        {line.targetLineNumber ?? ''}
                      </span>
                      <span className="w-3 shrink-0 font-bold">{marker}</span>
                      <span className="whitespace-pre-wrap break-all">{displayLine}</span>
                    </div>
                  )
                })
              )}
            </div>
          )}
        </div>
      </section>
    )
  }

  if (!previewDetail) {
    return null
  }

  return (
    <section
      aria-label="Historical revision preview"
      className="flex min-h-0 flex-1 flex-col bg-canvas"
    >
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-amber-500/30 bg-amber-500/10 px-4 py-2 text-xs text-amber-100">
        <div className="flex flex-wrap items-center gap-2">
          <Eye className="h-3.5 w-3.5 shrink-0 text-amber-300" aria-hidden="true" />
          <span className="font-semibold">
            Read-only Historical Preview — Revision #{previewDetail.revisionNumber}
          </span>
          <span className="text-amber-200/80">
            by {previewDetail.authorDisplayName} • {formatTimestamp(previewDetail.createdAt)}
          </span>
          {previewDetail.integrityVerified ? (
            <span
              title="SHA-256 snapshot integrity verified"
              className="inline-flex items-center gap-1 rounded border border-emerald-500/40 bg-emerald-500/10 px-1.5 py-0.5 text-[10px] text-emerald-300"
            >
              <ShieldCheck className="h-3 w-3" aria-hidden="true" />
              Verified
            </span>
          ) : (
            <span className="inline-flex items-center gap-1 rounded border border-red-500/40 bg-red-500/10 px-1.5 py-0.5 text-[10px] text-red-200">
              <AlertTriangle className="h-3 w-3" aria-hidden="true" />
              Checksum mismatch
            </span>
          )}
        </div>

        <div className="flex items-center gap-2">
          <Button
            variant="primary"
            size="sm"
            disabled={!canRestore}
            leadingIcon={<RotateCcw className="h-3 w-3" />}
            onClick={() =>
              onRestoreRevision(previewDetail.id, previewDetail.revisionNumber)
            }
          >
            Restore this revision
          </Button>
          <Button
            variant="secondary"
            size="sm"
            leadingIcon={<X className="h-3 w-3" />}
            onClick={onExit}
          >
            Exit preview
          </Button>
        </div>
      </div>

      <div className="min-h-0 flex-1">
        <Editor
          height="100%"
          theme="vs-dark"
          language={language}
          value={previewDetail.content}
          options={{
            readOnly: true,
            domReadOnly: true,
            fontSize: 13,
            minimap: { enabled: false },
            lineNumbers: 'on',
            automaticLayout: true,
            scrollBeyondLastLine: false,
            padding: { top: 12, bottom: 12 },
          }}
        />
      </div>
    </section>
  )
}
