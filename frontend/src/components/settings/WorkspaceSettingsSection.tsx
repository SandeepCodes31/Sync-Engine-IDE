import type {
  StarterLanguage,
  WorkspaceDefaultPreferences,
} from '../../types/settings'
import { SettingToggleRow, SettingsSectionShell } from './SettingsSectionShell'

interface WorkspaceSettingsSectionProps {
  draft: WorkspaceDefaultPreferences
  onChange: (next: WorkspaceDefaultPreferences) => void
  onSave: () => void
  onReset: () => void
  hasChanges: boolean
  isSaving: boolean
  saveError: string | null
  saveSuccess: string | null
}

export function WorkspaceSettingsSection({
  draft,
  onChange,
  onSave,
  onReset,
  hasChanges,
  isSaving,
  saveError,
  saveSuccess,
}: WorkspaceSettingsSectionProps) {
  return (
    <SettingsSectionShell
      title="Workspace Defaults"
      description="Configure defaults applied when you create new workspaces or invite new collaborators. Existing workspaces are never modified automatically."
      hasChanges={hasChanges}
      isSaving={isSaving}
      saveError={saveError}
      saveSuccess={saveSuccess}
      onSave={onSave}
      onReset={onReset}
      saveLabel="Save defaults"
    >
      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
        <div className="flex flex-col gap-1.5">
          <label htmlFor="ws-default-role" className="text-xs font-medium text-ink-muted">
            Default invitation role
          </label>
          <select
            id="ws-default-role"
            value={draft.defaultRoleForInvites}
            onChange={(e) =>
              onChange({
                ...draft,
                defaultRoleForInvites: e.target
                  .value as WorkspaceDefaultPreferences['defaultRoleForInvites'],
              })
            }
            className="h-9 rounded-md border border-border bg-canvas px-3 text-sm text-ink focus:border-accent"
          >
            <option value="MEMBER">MEMBER (Editor)</option>
            <option value="VIEWER">VIEWER (Read-only)</option>
            <option value="ADMIN">ADMIN (Manager)</option>
          </select>
          <p className="text-xs text-ink-subtle">
            Pre-selected role in Share & Invite dialogs (OWNER cannot be defaulted)
          </p>
        </div>

        <div className="flex flex-col gap-1.5">
          <label htmlFor="ws-default-lang" className="text-xs font-medium text-ink-muted">
            Default starter language
          </label>
          <select
            id="ws-default-lang"
            value={draft.defaultLanguage}
            onChange={(e) =>
              onChange({
                ...draft,
                defaultLanguage: e.target.value as StarterLanguage,
              })
            }
            className="h-9 rounded-md border border-border bg-canvas px-3 text-sm text-ink focus:border-accent"
          >
            <option value="typescript">TypeScript (main.ts)</option>
            <option value="javascript">JavaScript (index.js)</option>
            <option value="java">Java (Main.java)</option>
            <option value="python">Python (main.py)</option>
            <option value="cpp">C++ (main.cpp)</option>
            <option value="plaintext">Plain text (README.txt)</option>
          </select>
          <p className="text-xs text-ink-subtle">
            Language used when generating a starter file in new workspaces
          </p>
        </div>
      </div>

      <div className="space-y-3">
        <SettingToggleRow
          id="toggle-starter-file"
          label="Auto-create starter file in new workspaces"
          description="When creating a workspace, automatically create an initial source file in your default starter language."
          checked={draft.defaultStarterFileEnabled}
          onChange={(defaultStarterFileEnabled) =>
            onChange({ ...draft, defaultStarterFileEnabled })
          }
        />

        <SettingToggleRow
          id="toggle-confirm-delete"
          label="Always require confirmation before destructive actions"
          description="Show safety confirmation prompts before deleting files, folders, or workspaces."
          checked={draft.confirmBeforeDelete}
          onChange={(confirmBeforeDelete) =>
            onChange({ ...draft, confirmBeforeDelete })
          }
        />

        <SettingToggleRow
          id="toggle-auto-open-last"
          label="Show quick resume banner for last workspace"
          description="Surface a one-click resume action on the Dashboard for your most recently active workspace."
          checked={draft.autoOpenLastWorkspace}
          onChange={(autoOpenLastWorkspace) =>
            onChange({ ...draft, autoOpenLastWorkspace })
          }
        />
      </div>
    </SettingsSectionShell>
  )
}
