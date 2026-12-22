import type { EditorPreferences } from '../../types/settings'
import { SettingToggleRow, SettingsSectionShell } from './SettingsSectionShell'

interface EditorSettingsSectionProps {
  draft: EditorPreferences
  onChange: (next: EditorPreferences) => void
  onSave: () => void
  onReset: () => void
  hasChanges: boolean
  isSaving: boolean
  saveError: string | null
  saveSuccess: string | null
}

export function EditorSettingsSection({
  draft,
  onChange,
  onSave,
  onReset,
  hasChanges,
  isSaving,
  saveError,
  saveSuccess,
}: EditorSettingsSectionProps) {
  const indentSpaces = ' '.repeat(draft.tabSize)
  const previewLines = [
    'export function syncDocument(docId: string): string {',
    `${indentSpaces}const replica = "rga-" + docId.slice(0, 6);`,
    `${indentSpaces}return replica.trim(); // Real-time CRDT state synchronized cleanly`,
    '}',
  ]

  return (
    <SettingsSectionShell
      title="Editor Preferences"
      description="Personal Monaco Editor preferences apply strictly to your account without modifying collaborator editors or CRDT synchronization."
      hasChanges={hasChanges}
      isSaving={isSaving}
      saveError={saveError}
      saveSuccess={saveSuccess}
      onSave={onSave}
      onReset={onReset}
      saveLabel="Save editor preferences"
    >
      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
        <div className="flex flex-col gap-1.5">
          <label htmlFor="editor-font-size" className="text-xs font-medium text-ink-muted">
            Font size
          </label>
          <select
            id="editor-font-size"
            value={draft.fontSize}
            onChange={(e) =>
              onChange({ ...draft, fontSize: Number(e.target.value) })
            }
            className="h-9 rounded-md border border-border bg-canvas px-3 text-sm text-ink focus:border-accent"
          >
            {[12, 13, 14, 15, 16, 18, 20].map((size) => (
              <option key={size} value={size}>
                {size} px
              </option>
            ))}
          </select>
        </div>

        <div className="flex flex-col gap-1.5">
          <label htmlFor="editor-tab-size" className="text-xs font-medium text-ink-muted">
            Tab size
          </label>
          <select
            id="editor-tab-size"
            value={draft.tabSize}
            onChange={(e) =>
              onChange({ ...draft, tabSize: Number(e.target.value) === 4 ? 4 : 2 })
            }
            className="h-9 rounded-md border border-border bg-canvas px-3 text-sm text-ink focus:border-accent"
          >
            <option value={2}>2 spaces</option>
            <option value={4}>4 spaces</option>
          </select>
        </div>

        <div className="flex flex-col gap-1.5">
          <label htmlFor="editor-word-wrap" className="text-xs font-medium text-ink-muted">
            Word wrap
          </label>
          <select
            id="editor-word-wrap"
            value={draft.wordWrap}
            onChange={(e) =>
              onChange({
                ...draft,
                wordWrap: e.target.value as EditorPreferences['wordWrap'],
              })
            }
            className="h-9 rounded-md border border-border bg-canvas px-3 text-sm text-ink focus:border-accent"
          >
            <option value="off">Off</option>
            <option value="on">On</option>
            <option value="bounded">Bounded</option>
          </select>
        </div>

        <div className="flex flex-col gap-1.5">
          <label htmlFor="editor-line-numbers" className="text-xs font-medium text-ink-muted">
            Line numbers
          </label>
          <select
            id="editor-line-numbers"
            value={draft.lineNumbers}
            onChange={(e) =>
              onChange({
                ...draft,
                lineNumbers: e.target.value as EditorPreferences['lineNumbers'],
              })
            }
            className="h-9 rounded-md border border-border bg-canvas px-3 text-sm text-ink focus:border-accent"
          >
            <option value="on">On</option>
            <option value="relative">Relative</option>
            <option value="off">Off</option>
          </select>
        </div>

        <div className="flex flex-col gap-1.5">
          <label htmlFor="editor-cursor-style" className="text-xs font-medium text-ink-muted">
            Cursor style
          </label>
          <select
            id="editor-cursor-style"
            value={draft.cursorStyle}
            onChange={(e) =>
              onChange({
                ...draft,
                cursorStyle: e.target.value as EditorPreferences['cursorStyle'],
              })
            }
            className="h-9 rounded-md border border-border bg-canvas px-3 text-sm text-ink focus:border-accent"
          >
            <option value="line">Line</option>
            <option value="block">Block</option>
            <option value="underline">Underline</option>
          </select>
        </div>

        <div className="flex flex-col gap-1.5">
          <label htmlFor="editor-autosave-delay" className="text-xs font-medium text-ink-muted">
            Auto-save delay
          </label>
          <select
            id="editor-autosave-delay"
            disabled={!draft.autoSaveEnabled}
            value={draft.autoSaveDelayMs}
            onChange={(e) =>
              onChange({ ...draft, autoSaveDelayMs: Number(e.target.value) })
            }
            className="h-9 rounded-md border border-border bg-canvas px-3 text-sm text-ink focus:border-accent disabled:opacity-50"
          >
            <option value={800}>800 ms (fast)</option>
            <option value={1400}>1.4 s (default)</option>
            <option value={3000}>3.0 s</option>
            <option value={5000}>5.0 s</option>
          </select>
        </div>
      </div>

      <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
        <SettingToggleRow
          id="toggle-minimap"
          label="Show minimap"
          description="Display the code overview rail on desktop viewports."
          checked={draft.minimapEnabled}
          onChange={(minimapEnabled) => onChange({ ...draft, minimapEnabled })}
        />
        <SettingToggleRow
          id="toggle-bracket-colors"
          label="Bracket pair colorization"
          description="Highlight matching nested brackets with distinct accents."
          checked={draft.bracketPairColorization}
          onChange={(bracketPairColorization) =>
            onChange({ ...draft, bracketPairColorization })
          }
        />
        <SettingToggleRow
          id="toggle-auto-save"
          label="Auto-save converged edits"
          description="Automatically flush converged CRDT snapshots to MongoDB after idle delay."
          checked={draft.autoSaveEnabled}
          onChange={(autoSaveEnabled) => onChange({ ...draft, autoSaveEnabled })}
        />
        <SettingToggleRow
          id="toggle-format-on-save"
          label="Trim trailing whitespace on save"
          description="Normalize trailing spaces on manual Ctrl/Cmd+S checkpoints."
          checked={draft.formatOnSave}
          onChange={(formatOnSave) => onChange({ ...draft, formatOnSave })}
        />
      </div>

      <div className="rounded-lg border border-border bg-canvas p-3.5">
        <div className="mb-2 flex items-center justify-between text-[11px] text-ink-subtle">
          <span className="font-mono">Live Editor Preview — main.ts</span>
          <span>
            {draft.fontSize}px • {draft.tabSize} spaces • wrap {draft.wordWrap} •
            minimap {draft.minimapEnabled ? 'on' : 'off'}
          </span>
        </div>
        <div className="flex gap-3 overflow-hidden rounded border border-border bg-sidebar p-3 font-mono">
          <div className="min-w-0 flex-1 space-y-1" style={{ fontSize: `${draft.fontSize}px` }}>
            {previewLines.map((line, index) => (
              <div
                key={index}
                className={`flex gap-3 ${
                  draft.wordWrap === 'off' ? 'whitespace-pre overflow-x-auto' : 'whitespace-pre-wrap break-words'
                }`}
              >
                {draft.lineNumbers !== 'off' && (
                  <span className="w-5 shrink-0 select-none text-right text-ink-subtle">
                    {draft.lineNumbers === 'relative'
                      ? index === 1
                        ? '2'
                        : Math.abs(index - 1)
                      : index + 1}
                  </span>
                )}
                <code className="text-ink">
                  {line}
                  {index === 1 && (
                    <span
                      aria-hidden="true"
                      className={
                        draft.cursorStyle === 'block'
                          ? 'ml-0.5 inline-block h-4 w-2 bg-accent/80 align-middle'
                          : draft.cursorStyle === 'underline'
                            ? 'ml-0.5 inline-block h-4 w-2 border-b-2 border-accent align-middle'
                            : 'ml-0.5 inline-block h-4 w-0.5 bg-accent align-middle'
                      }
                    />
                  )}
                </code>
              </div>
            ))}
          </div>
          {draft.minimapEnabled && (
            <div
              aria-hidden="true"
              className="hidden w-12 shrink-0 flex-col gap-1 border-l border-border pl-2 opacity-50 sm:flex"
            >
              <span className="h-1 w-9 rounded bg-ink-muted" />
              <span className="h-1 w-7 rounded bg-accent" />
              <span className="h-1 w-10 rounded bg-ink-muted" />
              <span className="h-1 w-4 rounded bg-ink-muted" />
            </div>
          )}
        </div>
      </div>
    </SettingsSectionShell>
  )
}
