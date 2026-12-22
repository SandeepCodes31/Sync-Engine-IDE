import { useState } from 'react'
import { settingsService } from '../../services/settingsService'
import { useSettingsStore } from '../../store/settingsStore'
import { Button } from '../ui/Button'
import { Dialog } from '../ui/Dialog'

interface IdeSettingsDialogProps {
  open: boolean
  onClose: () => void
}

function clampInt(raw: string, min: number, max: number, fallback: number): number {
  const num = Number(raw)
  if (!Number.isFinite(num) || raw.trim() === '') return fallback
  return Math.max(min, Math.min(max, Math.round(num)))
}

export function IdeSettingsDialog({ open, onClose }: IdeSettingsDialogProps) {
  return (
    <Dialog
      open={open}
      title="Editor & Terminal Settings"
      sizeClassName="w-[min(94vw,34rem)]"
      onClose={onClose}
    >
      {open ? <IdeSettingsDialogBody onClose={onClose} /> : null}
    </Dialog>
  )
}

function IdeSettingsDialogBody({ onClose }: { onClose: () => void }) {
  const editorPrefs = useSettingsStore((s) => s.editor)
  const setEditor = useSettingsStore((s) => s.setEditor)
  const appearancePrefs = useSettingsStore((s) => s.appearance)
  const setAppearance = useSettingsStore((s) => s.setAppearance)
  const terminalPrefs = useSettingsStore((s) => s.terminal)
  const setTerminal = useSettingsStore((s) => s.setTerminal)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [savedBanner, setSavedBanner] = useState(false)

  const [fontSizeDraft, setFontSizeDraft] = useState(String(editorPrefs.fontSize))
  const [autoSaveDelayDraft, setAutoSaveDelayDraft] = useState(String(editorPrefs.autoSaveDelayMs))
  const [termFontSizeDraft, setTermFontSizeDraft] = useState(String(terminalPrefs.fontSize))

  const handleSave = async () => {
    const nextFontSize = clampInt(fontSizeDraft, 11, 24, editorPrefs.fontSize)
    const nextDelay = clampInt(autoSaveDelayDraft, 500, 10000, editorPrefs.autoSaveDelayMs)
    const nextTermFont = clampInt(termFontSizeDraft, 10, 20, terminalPrefs.fontSize)
    const nextEditor = {
      ...editorPrefs,
      fontSize: nextFontSize,
      autoSaveDelayMs: nextDelay,
    }
    const nextTerminal = {
      ...terminalPrefs,
      fontSize: nextTermFont,
    }
    setFontSizeDraft(String(nextFontSize))
    setAutoSaveDelayDraft(String(nextDelay))
    setTermFontSizeDraft(String(nextTermFont))
    setSaving(true)
    setError(null)
    setSavedBanner(false)
    try {
      const [updatedEditor, updatedAppearance] = await Promise.all([
        settingsService.updateEditorPreferences(nextEditor),
        settingsService.updateAppearancePreferences(appearancePrefs),
      ])
      setEditor(updatedEditor)
      setAppearance(updatedAppearance)
      setTerminal(nextTerminal)
      setSavedBanner(true)
      onClose()
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to save editor preferences.')
    } finally {
      setSaving(false)
    }
  }

  return (
      <div className="max-h-[75vh] space-y-4 overflow-y-auto pr-1 text-xs">
        {error && (
          <div
            role="alert"
            className="rounded border border-red-500/40 bg-red-500/10 px-3 py-2 text-red-300"
          >
            {error}
          </div>
        )}
        {savedBanner && (
          <div
            role="status"
            className="rounded border border-emerald-500/40 bg-emerald-500/10 px-3 py-2 text-emerald-300"
          >
            Preferences saved cleanly.
          </div>
        )}

        <div className="space-y-3">
          <p className="font-mono text-[11px] font-semibold uppercase tracking-wider text-ink-subtle">
            Editor Appearance
          </p>
          <div className="grid grid-cols-2 gap-3">
            <label className="space-y-1">
              <span className="block text-ink-muted">Font Size (px)</span>
              <input
                type="number"
                min={11}
                max={24}
                value={fontSizeDraft}
                onChange={(e) => {
                  const val = e.target.value
                  setFontSizeDraft(val)
                  const parsed = Number(val)
                  if (val.trim() !== '' && Number.isFinite(parsed) && parsed >= 11 && parsed <= 24) {
                    setEditor({ ...editorPrefs, fontSize: Math.round(parsed) })
                  }
                }}
                onBlur={() => {
                  const clamped = clampInt(fontSizeDraft, 11, 24, editorPrefs.fontSize)
                  setFontSizeDraft(String(clamped))
                  setEditor({ ...editorPrefs, fontSize: clamped })
                }}
                className="w-full rounded border border-border bg-canvas px-2.5 py-1.5 text-ink"
              />
            </label>

            <label className="space-y-1">
              <span className="block text-ink-muted">Tab Size</span>
              <select
                value={editorPrefs.tabSize}
                onChange={(e) =>
                  setEditor({
                    ...editorPrefs,
                    tabSize: Number(e.target.value) === 2 ? 2 : 4,
                  })
                }
                className="w-full rounded border border-border bg-canvas px-2.5 py-1.5 text-ink"
              >
                <option value={2}>2 spaces</option>
                <option value={4}>4 spaces</option>
              </select>
            </label>

            <label className="space-y-1">
              <span className="block text-ink-muted">Word Wrap</span>
              <select
                value={editorPrefs.wordWrap}
                onChange={(e) =>
                  setEditor({
                    ...editorPrefs,
                    wordWrap: e.target.value as 'off' | 'on' | 'bounded',
                  })
                }
                className="w-full rounded border border-border bg-canvas px-2.5 py-1.5 text-ink"
              >
                <option value="off">Off</option>
                <option value="on">On</option>
                <option value="bounded">Bounded</option>
              </select>
            </label>

            <label className="space-y-1">
              <span className="block text-ink-muted">Line Numbers</span>
              <select
                value={editorPrefs.lineNumbers}
                onChange={(e) =>
                  setEditor({
                    ...editorPrefs,
                    lineNumbers: e.target.value as 'on' | 'off' | 'relative',
                  })
                }
                className="w-full rounded border border-border bg-canvas px-2.5 py-1.5 text-ink"
              >
                <option value="on">On</option>
                <option value="relative">Relative</option>
                <option value="off">Off</option>
              </select>
            </label>
          </div>

          <div className="space-y-2 pt-1">
            <label className="flex items-center justify-between">
              <span className="text-ink">Show Minimap</span>
              <input
                type="checkbox"
                checked={editorPrefs.minimapEnabled}
                onChange={(e) =>
                  setEditor({ ...editorPrefs, minimapEnabled: e.target.checked })
                }
              />
            </label>
            <label className="flex items-center justify-between">
              <span className="text-ink">Bracket Pair Colorization</span>
              <input
                type="checkbox"
                checked={editorPrefs.bracketPairColorization}
                onChange={(e) =>
                  setEditor({
                    ...editorPrefs,
                    bracketPairColorization: e.target.checked,
                  })
                }
              />
            </label>
            <label className="flex items-center justify-between">
              <span className="text-ink">Format on Save (Ctrl+S)</span>
              <input
                type="checkbox"
                checked={editorPrefs.formatOnSave}
                onChange={(e) =>
                  setEditor({ ...editorPrefs, formatOnSave: e.target.checked })
                }
              />
            </label>
          </div>
        </div>

        <div className="space-y-3 border-t border-border pt-3">
          <p className="font-mono text-[11px] font-semibold uppercase tracking-wider text-ink-subtle">
            Editor Behavior &amp; Layout
          </p>
          <div className="grid grid-cols-2 gap-3">
            <label className="space-y-1">
              <span className="block text-ink-muted">Cursor Style</span>
              <select
                value={editorPrefs.cursorStyle}
                onChange={(e) =>
                  setEditor({
                    ...editorPrefs,
                    cursorStyle: e.target.value as 'line' | 'block' | 'underline',
                  })
                }
                className="w-full rounded border border-border bg-canvas px-2.5 py-1.5 text-ink"
              >
                <option value="line">Line</option>
                <option value="block">Block</option>
                <option value="underline">Underline</option>
              </select>
            </label>

            <label className="space-y-1">
              <span className="block text-ink-muted">Layout Density</span>
              <select
                value={appearancePrefs.uiDensity}
                onChange={(e) =>
                  setAppearance({
                    ...appearancePrefs,
                    uiDensity: e.target.value as 'comfortable' | 'compact',
                  })
                }
                className="w-full rounded border border-border bg-canvas px-2.5 py-1.5 text-ink"
              >
                <option value="comfortable">Comfortable</option>
                <option value="compact">Compact</option>
              </select>
            </label>

            <label className="flex items-center justify-between col-span-2">
              <span className="text-ink">Auto Save</span>
              <input
                type="checkbox"
                checked={editorPrefs.autoSaveEnabled}
                onChange={(e) =>
                  setEditor({ ...editorPrefs, autoSaveEnabled: e.target.checked })
                }
              />
            </label>

            {editorPrefs.autoSaveEnabled && (
              <label className="col-span-2 space-y-1">
                <span className="block text-ink-muted">Auto-Save Delay (ms)</span>
                <input
                  type="number"
                  min={500}
                  max={10000}
                  step={100}
                  value={autoSaveDelayDraft}
                  onChange={(e) => {
                    const val = e.target.value
                    setAutoSaveDelayDraft(val)
                    const parsed = Number(val)
                    if (val.trim() !== '' && Number.isFinite(parsed) && parsed >= 500 && parsed <= 10000) {
                      setEditor({ ...editorPrefs, autoSaveDelayMs: Math.round(parsed) })
                    }
                  }}
                  onBlur={() => {
                    const clamped = clampInt(autoSaveDelayDraft, 500, 10000, editorPrefs.autoSaveDelayMs)
                    setAutoSaveDelayDraft(String(clamped))
                    setEditor({ ...editorPrefs, autoSaveDelayMs: clamped })
                  }}
                  className="w-full rounded border border-border bg-canvas px-2.5 py-1.5 text-ink"
                />
              </label>
            )}
          </div>
        </div>

        <div className="space-y-3 border-t border-border pt-3">
          <p className="font-mono text-[11px] font-semibold uppercase tracking-wider text-ink-subtle">
            Terminal Preferences
          </p>
          <div className="grid grid-cols-2 gap-3">
            <label className="space-y-1">
              <span className="block text-ink-muted">Terminal Font Size (px)</span>
              <input
                type="number"
                min={10}
                max={20}
                value={termFontSizeDraft}
                onChange={(e) => {
                  const val = e.target.value
                  setTermFontSizeDraft(val)
                  const parsed = Number(val)
                  if (val.trim() !== '' && Number.isFinite(parsed) && parsed >= 10 && parsed <= 20) {
                    setTerminal({ ...terminalPrefs, fontSize: Math.round(parsed) })
                  }
                }}
                onBlur={() => {
                  const clamped = clampInt(termFontSizeDraft, 10, 20, terminalPrefs.fontSize)
                  setTermFontSizeDraft(String(clamped))
                  setTerminal({ ...terminalPrefs, fontSize: clamped })
                }}
                className="w-full rounded border border-border bg-canvas px-2.5 py-1.5 text-ink"
              />
            </label>

            <label className="space-y-1">
              <span className="block text-ink-muted">Terminal Cursor Style</span>
              <select
                value={terminalPrefs.cursorStyle}
                onChange={(e) =>
                  setTerminal({
                    ...terminalPrefs,
                    cursorStyle: e.target.value as 'block' | 'underline' | 'bar',
                  })
                }
                className="w-full rounded border border-border bg-canvas px-2.5 py-1.5 text-ink"
              >
                <option value="block">Block</option>
                <option value="bar">Bar</option>
                <option value="underline">Underline</option>
              </select>
            </label>
          </div>
          <label className="flex items-center justify-between">
            <span className="text-ink">Terminal Cursor Blink</span>
            <input
              type="checkbox"
              checked={terminalPrefs.cursorBlink}
              onChange={(e) =>
                setTerminal({ ...terminalPrefs, cursorBlink: e.target.checked })
              }
            />
          </label>
        </div>

        <div className="flex justify-end gap-2 border-t border-border pt-3">
          <Button type="button" variant="secondary" onClick={onClose} disabled={saving}>
            Close
          </Button>
          <Button
            type="button"
            variant="primary"
            onClick={() => void handleSave()}
            disabled={saving}
          >
            {saving ? 'Saving...' : 'Save Preferences'}
          </Button>
        </div>
      </div>
  )
}
