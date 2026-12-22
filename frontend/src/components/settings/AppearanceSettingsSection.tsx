import { Monitor, Moon, Sun } from 'lucide-react'
import type {
  AppearancePreferences,
  AppThemePreference,
  EditorThemePreference,
  UiDensityPreference,
} from '../../types/settings'
import { SettingToggleRow, SettingsSectionShell } from './SettingsSectionShell'

interface AppearanceSettingsSectionProps {
  draft: AppearancePreferences
  onChange: (next: AppearancePreferences) => void
  onSave: () => void
  onReset: () => void
  hasChanges: boolean
  isSaving: boolean
  saveError: string | null
  saveSuccess: string | null
}

const THEME_OPTIONS: ReadonlyArray<{
  id: AppThemePreference
  label: string
  hint: string
  Icon: typeof Moon
}> = [
  { id: 'dark', label: 'Dark', hint: 'Developer low-glare canvas', Icon: Moon },
  { id: 'light', label: 'Light', hint: 'Crisp high-daylight surface', Icon: Sun },
  { id: 'system', label: 'System', hint: 'Follow OS appearance', Icon: Monitor },
]

export function AppearanceSettingsSection({
  draft,
  onChange,
  onSave,
  onReset,
  hasChanges,
  isSaving,
  saveError,
  saveSuccess,
}: AppearanceSettingsSectionProps) {
  return (
    <SettingsSectionShell
      title="Appearance"
      description="Switch between Dark, Light, or System color themes, adjust Monaco color theme, and tune interface density."
      hasChanges={hasChanges}
      isSaving={isSaving}
      saveError={saveError}
      saveSuccess={saveSuccess}
      onSave={onSave}
      onReset={onReset}
      saveLabel="Save appearance"
    >
      <div>
        <p className="mb-2 text-xs font-medium text-ink-muted">Interface theme</p>
        <div
          className="grid grid-cols-1 gap-3 sm:grid-cols-3"
          role="radiogroup"
          aria-label="Interface theme"
        >
          {THEME_OPTIONS.map(({ id, label, hint, Icon }) => {
            const active = draft.theme === id
            return (
              <button
                key={id}
                type="button"
                role="radio"
                aria-checked={active}
                onClick={() => onChange({ ...draft, theme: id })}
                className={`flex items-start gap-3 rounded-lg border p-3.5 text-left transition-colors ${
                  active
                    ? 'border-accent bg-accent-soft text-ink'
                    : 'border-border bg-canvas/50 text-ink-muted hover:border-border-strong hover:text-ink'
                }`}
              >
                <span
                  className={`mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-md border ${
                    active
                      ? 'border-accent/50 bg-accent-soft text-accent'
                      : 'border-border bg-surface text-ink-subtle'
                  }`}
                >
                  <Icon className="h-4 w-4" aria-hidden="true" />
                </span>
                <span className="min-w-0">
                  <span className="block text-sm font-medium text-ink">{label}</span>
                  <span className="mt-0.5 block text-[11px] text-ink-subtle">
                    {hint}
                  </span>
                </span>
              </button>
            )
          })}
        </div>
      </div>

      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
        <div className="flex flex-col gap-1.5">
          <label htmlFor="appearance-editor-theme" className="text-xs font-medium text-ink-muted">
            Monaco editor color scheme
          </label>
          <select
            id="appearance-editor-theme"
            value={draft.editorTheme}
            onChange={(e) =>
              onChange({
                ...draft,
                editorTheme: e.target.value as EditorThemePreference,
              })
            }
            className="h-9 rounded-md border border-border bg-canvas px-3 text-sm text-ink focus:border-accent"
          >
            <option value="sync-auto">Match interface theme (recommended)</option>
            <option value="vs-dark">Always Dark (vs-dark)</option>
            <option value="vs">Always Light (vs)</option>
            <option value="hc-black">High Contrast Dark (hc-black)</option>
          </select>
        </div>

        <div className="flex flex-col gap-1.5">
          <label htmlFor="appearance-density" className="text-xs font-medium text-ink-muted">
            Interface density
          </label>
          <select
            id="appearance-density"
            value={draft.uiDensity}
            onChange={(e) =>
              onChange({
                ...draft,
                uiDensity: e.target.value as UiDensityPreference,
              })
            }
            className="h-9 rounded-md border border-border bg-canvas px-3 text-sm text-ink focus:border-accent"
          >
            <option value="comfortable">Comfortable (default)</option>
            <option value="compact">Compact</option>
          </select>
        </div>
      </div>

      <SettingToggleRow
        id="toggle-reduced-motion"
        label="Reduce motion & transitions"
        description="Minimize UI animations across dialogs, navigation drawers, and status transitions."
        checked={draft.reducedMotion}
        onChange={(reducedMotion) => onChange({ ...draft, reducedMotion })}
      />
    </SettingsSectionShell>
  )
}
