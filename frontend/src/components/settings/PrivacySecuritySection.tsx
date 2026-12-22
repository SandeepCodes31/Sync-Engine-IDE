import {
  AlertCircle,
  CheckCircle2,
  Eye,
  EyeOff,
  KeyRound,
  Laptop,
  LogOut,
  Shield,
  Trash2,
} from 'lucide-react'
import { type FormEvent, useState } from 'react'
import {
  useActiveSessionsQuery,
  useChangePasswordMutation,
  useRevokeOtherSessionsMutation,
  useRevokeSessionMutation,
} from '../../hooks/useSettings'
import { ApiClientError } from '../../services/apiClient'
import type { PrivacyPreferences } from '../../types/settings'
import { formatRelativeTime, formatShortDate } from '../../utils/date'
import { getPasswordStrength } from '../../utils/theme'
import { Badge } from '../ui/Badge'
import { Button } from '../ui/Button'
import { Card } from '../ui/Card'
import { ConfirmDialog } from '../ui/ConfirmDialog'
import { Input } from '../ui/Input'
import { SettingToggleRow, SettingsSectionShell } from './SettingsSectionShell'

interface PrivacySecuritySectionProps {
  draft: PrivacyPreferences
  onChange: (next: PrivacyPreferences) => void
  onSavePrivacy: () => void
  onResetPrivacy: () => void
  hasPrivacyChanges: boolean
  isSavingPrivacy: boolean
  privacyError: string | null
  privacySuccess: string | null
}

export function PrivacySecuritySection({
  draft,
  onChange,
  onSavePrivacy,
  onResetPrivacy,
  hasPrivacyChanges,
  isSavingPrivacy,
  privacyError,
  privacySuccess,
}: PrivacySecuritySectionProps) {
  const { data: sessionsData, isLoading: isLoadingSessions, isError: sessionsError } =
    useActiveSessionsQuery(true)
  const changePasswordMutation = useChangePasswordMutation()
  const revokeSessionMutation = useRevokeSessionMutation()
  const revokeOtherMutation = useRevokeOtherSessionsMutation()

  const [currentPassword, setCurrentPassword] = useState('')
  const [newPassword, setNewPassword] = useState('')
  const [confirmNewPassword, setConfirmNewPassword] = useState('')
  const [showCurrent, setShowCurrent] = useState(false)
  const [showNew, setShowNew] = useState(false)
  const [showConfirm, setShowConfirm] = useState(false)
  const [pwError, setPwError] = useState<string | null>(null)
  const [pwFieldErrors, setPwFieldErrors] = useState<Record<string, string>>({})
  const [pwSuccess, setPwSuccess] = useState<string | null>(null)

  const [sessionError, setSessionError] = useState<string | null>(null)
  const [sessionSuccess, setSessionSuccess] = useState<string | null>(null)
  const [confirmRevokeOthers, setConfirmRevokeOthers] = useState(false)
  const [sessionIdToRevoke, setSessionIdToRevoke] = useState<string | null>(null)

  const strength = getPasswordStrength(newPassword)

  const validatePasswordForm = (): boolean => {
    const errors: Record<string, string> = {}
    if (!currentPassword) {
      errors.currentPassword = 'Current password is required'
    }
    if (!newPassword) {
      errors.newPassword = 'New password is required'
    } else if (newPassword.length < 8 || newPassword.length > 72) {
      errors.newPassword = 'Password must be between 8 and 72 characters'
    } else if (!/^(?=.*[A-Za-z])(?=.*\d).+$/.test(newPassword)) {
      errors.newPassword = 'Password must include at least one letter and one number'
    } else if (newPassword === currentPassword) {
      errors.newPassword = 'New password must be different from your current password'
    }
    if (!confirmNewPassword) {
      errors.confirmNewPassword = 'Please confirm your new password'
    } else if (confirmNewPassword !== newPassword) {
      errors.confirmNewPassword = 'Passwords do not match'
    }
    setPwFieldErrors(errors)
    return Object.keys(errors).length === 0
  }

  const handlePasswordSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (changePasswordMutation.isPending) return
    setPwError(null)
    setPwSuccess(null)
    if (!validatePasswordForm()) return

    try {
      const res = await changePasswordMutation.mutateAsync({
        currentPassword,
        newPassword,
        confirmNewPassword,
      })
      setCurrentPassword('')
      setNewPassword('')
      setConfirmNewPassword('')
      setPwFieldErrors({})
      setPwSuccess(res.message)
    } catch (error) {
      if (error instanceof ApiClientError) {
        if (error.validationErrors) {
          setPwFieldErrors(error.validationErrors)
        }
        setPwError(error.message)
      } else {
        setPwError('Unable to update password right now. Please try again.')
      }
    }
  }

  const handleRevokeSingle = async () => {
    if (!sessionIdToRevoke || revokeSessionMutation.isPending) return
    setSessionError(null)
    setSessionSuccess(null)
    try {
      await revokeSessionMutation.mutateAsync(sessionIdToRevoke)
      setSessionIdToRevoke(null)
      setSessionSuccess('Selected session has been signed out.')
    } catch (error) {
      setSessionError(
        error instanceof Error ? error.message : 'Unable to revoke session.',
      )
      setSessionIdToRevoke(null)
    }
  }

  const handleRevokeOthers = async () => {
    if (revokeOtherMutation.isPending) return
    setSessionError(null)
    setSessionSuccess(null)
    try {
      const res = await revokeOtherMutation.mutateAsync()
      setConfirmRevokeOthers(false)
      setSessionSuccess(
        res.revokedSessionCount > 0
          ? `Signed out of ${res.revokedSessionCount} other active session(s).`
          : 'No other active sessions were found; existing access tokens were rotated.',
      )
    } catch (error) {
      setSessionError(
        error instanceof Error ? error.message : 'Unable to revoke other sessions.',
      )
      setConfirmRevokeOthers(false)
    }
  }

  const sessions = sessionsData?.sessions ?? []
  const otherSessionsCount = sessions.filter((s) => !s.current).length

  return (
    <div className="space-y-5">
      <SettingsSectionShell
        title="Privacy Controls"
        description="Control your collaboration visibility, member directory email exposure, and incoming workspace invitations. Server-enforced across REST, WebSocket, and Redis."
        hasChanges={hasPrivacyChanges}
        isSaving={isSavingPrivacy}
        saveError={privacyError}
        saveSuccess={privacySuccess}
        onSave={onSavePrivacy}
        onReset={onResetPrivacy}
        saveLabel="Save privacy settings"
      >
        <div className="space-y-3">
          <SettingToggleRow
            id="toggle-privacy-presence"
            label="Show online presence in collaborator sidebars"
            description="When disabled, other collaborators will not see your online badge or document viewer count while you work."
            checked={draft.showOnlinePresence}
            onChange={(showOnlinePresence) =>
              onChange({ ...draft, showOnlinePresence })
            }
          />

          <SettingToggleRow
            id="toggle-privacy-doc"
            label="Share active file indicator with collaborators"
            description="Display which document you currently have open inside workspace collaborator lists."
            checked={draft.showCurrentDocumentInPresence}
            disabled={!draft.showOnlinePresence}
            onChange={(showCurrentDocumentInPresence) =>
              onChange({ ...draft, showCurrentDocumentInPresence })
            }
          />

          <SettingToggleRow
            id="toggle-privacy-email"
            label="Show email in workspace member directories"
            description="Hide your email address from other workspace members and user search results when turned off."
            checked={draft.showEmailInMemberDirectory}
            onChange={(showEmailInMemberDirectory) =>
              onChange({ ...draft, showEmailInMemberDirectory })
            }
          />

          <SettingToggleRow
            id="toggle-privacy-invites"
            label="Allow incoming workspace invitations"
            description="Let other Sync Engine developers invite you to collaborate on their workspaces."
            checked={draft.allowWorkspaceInvitations}
            onChange={(allowWorkspaceInvitations) =>
              onChange({ ...draft, allowWorkspaceInvitations })
            }
          />

          <SettingToggleRow
            id="toggle-privacy-activity"
            label="Show presence join/leave events in Recent Activity"
            description="Include room join and leave events under your account in shared workspace activity streams."
            checked={draft.showActivityInRecentFeed}
            onChange={(showActivityInRecentFeed) =>
              onChange({ ...draft, showActivityInRecentFeed })
            }
          />
        </div>
      </SettingsSectionShell>

      <Card className="p-5 sm:p-6">
        <div className="border-b border-border pb-4">
          <div className="flex items-center gap-2">
            <KeyRound className="h-4 w-4 text-accent" aria-hidden="true" />
            <h2 className="text-base font-semibold tracking-tight text-ink">
              Sync Engine Account Password
            </h2>
          </div>
          <p className="mt-1 text-xs leading-relaxed text-ink-muted">
            Update your personal Sync Engine login password. Changing your password rotates your active token and signs out all other active sessions.
          </p>
        </div>

        <form onSubmit={handlePasswordSubmit} noValidate className="mt-4 space-y-4">
          {pwError && (
            <div
              role="alert"
              className="flex items-center gap-2 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-300"
            >
              <AlertCircle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span>{pwError}</span>
            </div>
          )}

          {pwSuccess && (
            <div
              role="status"
              className="flex items-center gap-2 rounded-md border border-emerald-500/40 bg-emerald-500/10 px-3 py-2 text-xs text-emerald-300"
            >
              <CheckCircle2 className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span>{pwSuccess}</span>
            </div>
          )}

          <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
            <div className="relative sm:col-span-2">
              <Input
                label="Current password"
                type={showCurrent ? 'text' : 'password'}
                autoComplete="current-password"
                value={currentPassword}
                error={pwFieldErrors.currentPassword}
                onChange={(e) => setCurrentPassword(e.target.value)}
                className="pr-10"
              />
              <button
                type="button"
                aria-label={showCurrent ? 'Hide current password' : 'Show current password'}
                onClick={() => setShowCurrent((v) => !v)}
                className="absolute top-7 right-2.5 inline-flex h-6 w-6 items-center justify-center rounded text-ink-muted hover:text-ink"
              >
                {showCurrent ? (
                  <EyeOff className="h-3.5 w-3.5" aria-hidden="true" />
                ) : (
                  <Eye className="h-3.5 w-3.5" aria-hidden="true" />
                )}
              </button>
            </div>

            <div className="relative">
              <Input
                label="New password"
                type={showNew ? 'text' : 'password'}
                autoComplete="new-password"
                value={newPassword}
                error={pwFieldErrors.newPassword}
                hint="8–72 chars with at least one letter and one digit"
                onChange={(e) => setNewPassword(e.target.value)}
                className="pr-10"
              />
              <button
                type="button"
                aria-label={showNew ? 'Hide new password' : 'Show new password'}
                onClick={() => setShowNew((v) => !v)}
                className="absolute top-7 right-2.5 inline-flex h-6 w-6 items-center justify-center rounded text-ink-muted hover:text-ink"
              >
                {showNew ? (
                  <EyeOff className="h-3.5 w-3.5" aria-hidden="true" />
                ) : (
                  <Eye className="h-3.5 w-3.5" aria-hidden="true" />
                )}
              </button>
              <div className="mt-1.5 flex items-center justify-between text-[11px]">
                <span className="text-ink-subtle">Strength:</span>
                <span className={`font-medium ${strength.toneClass}`}>
                  {strength.label}
                </span>
              </div>
            </div>

            <div className="relative">
              <Input
                label="Confirm new password"
                type={showConfirm ? 'text' : 'password'}
                autoComplete="new-password"
                value={confirmNewPassword}
                error={pwFieldErrors.confirmNewPassword}
                onChange={(e) => setConfirmNewPassword(e.target.value)}
                className="pr-10"
              />
              <button
                type="button"
                aria-label={showConfirm ? 'Hide password confirmation' : 'Show password confirmation'}
                onClick={() => setShowConfirm((v) => !v)}
                className="absolute top-7 right-2.5 inline-flex h-6 w-6 items-center justify-center rounded text-ink-muted hover:text-ink"
              >
                {showConfirm ? (
                  <EyeOff className="h-3.5 w-3.5" aria-hidden="true" />
                ) : (
                  <Eye className="h-3.5 w-3.5" aria-hidden="true" />
                )}
              </button>
            </div>
          </div>

          <div className="flex justify-end border-t border-border pt-4">
            <Button
              type="submit"
              variant="primary"
              size="sm"
              disabled={changePasswordMutation.isPending}
              leadingIcon={<Shield className="h-3.5 w-3.5" />}
            >
              {changePasswordMutation.isPending ? 'Updating...' : 'Update password'}
            </Button>
          </div>
        </form>
      </Card>

      <Card className="p-5 sm:p-6">
        <div className="flex flex-wrap items-start justify-between gap-3 border-b border-border pb-4">
          <div>
            <div className="flex items-center gap-2">
              <Laptop className="h-4 w-4 text-accent" aria-hidden="true" />
              <h2 className="text-base font-semibold tracking-tight text-ink">
                Active Sessions
              </h2>
            </div>
            <p className="mt-1 text-xs leading-relaxed text-ink-muted">
              Refresh-token sessions currently active under your account. Revoke individual devices or sign out everywhere else.
            </p>
          </div>

          <Button
            type="button"
            variant="secondary"
            size="sm"
            disabled={revokeOtherMutation.isPending || isLoadingSessions}
            leadingIcon={<LogOut className="h-3.5 w-3.5" />}
            onClick={() => setConfirmRevokeOthers(true)}
            className="border-red-500/40 bg-red-600/15 text-red-300 hover:border-red-400 hover:bg-red-600/25"
          >
            Sign out other sessions{otherSessionsCount > 0 ? ` (${otherSessionsCount})` : ''}
          </Button>
        </div>

        {sessionError && (
          <div
            role="alert"
            className="mt-4 flex items-center gap-2 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-300"
          >
            <AlertCircle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{sessionError}</span>
          </div>
        )}

        {sessionSuccess && (
          <div
            role="status"
            className="mt-4 flex items-center gap-2 rounded-md border border-emerald-500/40 bg-emerald-500/10 px-3 py-2 text-xs text-emerald-300"
          >
            <CheckCircle2 className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{sessionSuccess}</span>
          </div>
        )}

        <div className="mt-4 space-y-2.5">
          {isLoadingSessions ? (
            <div className="space-y-2" role="status">
              <div className="h-14 animate-pulse rounded-lg border border-border bg-canvas/50" />
              <div className="h-14 animate-pulse rounded-lg border border-border bg-canvas/50" />
            </div>
          ) : sessionsError ? (
            <p className="text-xs text-red-300">Unable to load active sessions.</p>
          ) : sessions.length === 0 ? (
            <p className="text-xs text-ink-muted">No active refresh sessions recorded.</p>
          ) : (
            sessions.map((session) => (
              <div
                key={session.sessionId}
                className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-border bg-canvas/50 px-3.5 py-3"
              >
                <div className="min-w-0 space-y-0.5">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="text-sm font-medium text-ink">
                      {session.deviceSummary}
                    </span>
                    {session.current && <Badge variant="accent">Current session</Badge>}
                  </div>
                  <p className="text-xs text-ink-subtle">
                    IP {session.ipAddressMasked} • Last active{' '}
                    {formatRelativeTime(session.lastUsedAt || session.createdAt)} •
                    Expires {formatShortDate(session.expiresAt)}
                  </p>
                </div>

                {!session.current && (
                  <Button
                    type="button"
                    variant="secondary"
                    size="sm"
                    disabled={revokeSessionMutation.isPending}
                    leadingIcon={<Trash2 className="h-3.5 w-3.5" />}
                    onClick={() => setSessionIdToRevoke(session.sessionId)}
                  >
                    Revoke
                  </Button>
                )}
              </div>
            ))
          )}
        </div>
      </Card>

      <ConfirmDialog
        open={confirmRevokeOthers}
        title="Sign out of all other sessions?"
        description="This immediately revokes every other browser session and rotates your authentication token version while keeping this browser signed in."
        confirmLabel="Sign out other sessions"
        isPending={revokeOtherMutation.isPending}
        onConfirm={() => void handleRevokeOthers()}
        onClose={() => setConfirmRevokeOthers(false)}
      />

      <ConfirmDialog
        open={sessionIdToRevoke !== null}
        title="Revoke active session?"
        description="The selected session will no longer be able to refresh authentication and will be signed out."
        confirmLabel="Revoke session"
        isPending={revokeSessionMutation.isPending}
        onConfirm={() => void handleRevokeSingle()}
        onClose={() => setSessionIdToRevoke(null)}
      />
    </div>
  )
}
