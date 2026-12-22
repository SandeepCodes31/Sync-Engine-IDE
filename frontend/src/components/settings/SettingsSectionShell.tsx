import { AlertCircle, CheckCircle2, RotateCcw, Save } from 'lucide-react'
import type { ReactNode } from 'react'
import { Button } from '../ui/Button'
import { Card } from '../ui/Card'

interface SettingsSectionShellProps {
  title: string
  description: string
  hasChanges?: boolean
  isSaving?: boolean
  saveError?: string | null
  saveSuccess?: string | null
  onSave?: () => void
  onReset?: () => void
  saveLabel?: string
  showFooterActions?: boolean
  children: ReactNode
}

export function SettingsSectionShell({
  title,
  description,
  hasChanges = false,
  isSaving = false,
  saveError = null,
  saveSuccess = null,
  onSave,
  onReset,
  saveLabel = 'Save changes',
  showFooterActions = true,
  children,
}: SettingsSectionShellProps) {
  return (
    <Card className="p-5 sm:p-6">
      <div className="border-b border-border pb-4">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="text-base font-semibold tracking-tight text-ink">
              {title}
            </h2>
            <p className="mt-1 text-xs leading-relaxed text-ink-muted">
              {description}
            </p>
          </div>
          {hasChanges && (
            <span className="inline-flex items-center rounded-full border border-amber-400/40 bg-amber-500/10 px-2.5 py-0.5 text-[11px] font-medium text-amber-300">
              Unsaved changes
            </span>
          )}
        </div>
      </div>

      {saveError && (
        <div
          role="alert"
          className="mt-4 flex items-center gap-2 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-300"
        >
          <AlertCircle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
          <span>{saveError}</span>
        </div>
      )}

      {saveSuccess && (
        <div
          role="status"
          aria-live="polite"
          className="mt-4 flex items-center gap-2 rounded-md border border-emerald-500/40 bg-emerald-500/10 px-3 py-2 text-xs text-emerald-300"
        >
          <CheckCircle2 className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
          <span>{saveSuccess}</span>
        </div>
      )}

      <div className="mt-5 space-y-5">{children}</div>

      {showFooterActions && onSave && onReset && (
        <div className="mt-6 flex flex-wrap items-center justify-end gap-2 border-t border-border pt-4">
          <Button
            type="button"
            variant="secondary"
            size="sm"
            disabled={!hasChanges || isSaving}
            leadingIcon={<RotateCcw className="h-3.5 w-3.5" />}
            onClick={onReset}
          >
            Discard changes
          </Button>
          <Button
            type="button"
            variant="primary"
            size="sm"
            disabled={!hasChanges || isSaving}
            leadingIcon={<Save className="h-3.5 w-3.5" />}
            onClick={onSave}
          >
            {isSaving ? 'Saving...' : saveLabel}
          </Button>
        </div>
      )}
    </Card>
  )
}

interface SettingToggleRowProps {
  id: string
  label: string
  description: string
  checked: boolean
  disabled?: boolean
  onChange: (next: boolean) => void
}

export function SettingToggleRow({
  id,
  label,
  description,
  checked,
  disabled = false,
  onChange,
}: SettingToggleRowProps) {
  return (
    <div
      className={`flex items-start justify-between gap-4 rounded-lg border border-border bg-canvas/60 px-3.5 py-3 ${
        disabled ? 'opacity-60' : ''
      }`}
    >
      <div className="min-w-0 flex-1">
        <label htmlFor={id} className="block text-sm font-medium text-ink">
          {label}
        </label>
        <p className="mt-0.5 text-xs leading-relaxed text-ink-muted">
          {description}
        </p>
      </div>
      <button
        id={id}
        type="button"
        role="switch"
        aria-checked={checked}
        disabled={disabled}
        onClick={() => onChange(!checked)}
        className={`relative mt-0.5 inline-flex h-5 w-9 shrink-0 items-center rounded-full border transition-colors ${
          checked
            ? 'border-accent bg-accent-strong'
            : 'border-border-strong bg-surface-elevated'
        } disabled:cursor-not-allowed`}
      >
        <span
          aria-hidden="true"
          className={`inline-block h-3.5 w-3.5 rounded-full bg-white shadow transition-transform ${
            checked ? 'translate-x-4.5' : 'translate-x-0.5'
          }`}
        />
      </button>
    </div>
  )
}
