import {
  AlertCircle,
  Check,
  Clock,
  Copy,
  Link2,
  Mail,
  RefreshCw,
  Search,
  Send,
  Trash2,
  UserPlus,
  X,
} from 'lucide-react'
import { useEffect, useState } from 'react'
import {
  useCreateInvitationLinkMutation,
  useCreateInvitationMutation,
  useRegenerateInvitationLinkMutation,
  useResendInvitationMutation,
  useRevokeInvitationLinkMutation,
  useRevokeInvitationMutation,
  useUserSearchQuery,
  useWorkspaceInvitationLinksQuery,
  useWorkspaceInvitationsQuery,
} from '../../hooks/useSharing'
import { useAddMemberMutation } from '../../hooks/useWorkspaces'
import { ApiClientError } from '../../services/apiClient'
import { useSettingsStore } from '../../store/settingsStore'
import type { UserSearchResult } from '../../types/sharing'
import type { WorkspaceRole } from '../../types/workspace'
import { formatShortDate } from '../../utils/date'
import { notifyError, notifySuccess, notifyWarning } from '../../utils/toast'
import { Avatar } from '../ui/Avatar'
import { Badge } from '../ui/Badge'
import { Button } from '../ui/Button'
import { Dialog } from '../ui/Dialog'
import { Input } from '../ui/Input'

interface ShareWorkspaceDialogProps {
  open: boolean
  workspaceId: string
  workspaceName: string
  currentUserRole: WorkspaceRole
  onClose: () => void
}

type ShareMode = 'direct' | 'invite' | 'link'
type AssignableRole = 'ADMIN' | 'MEMBER' | 'VIEWER'

const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/

export function ShareWorkspaceDialog({
  open,
  workspaceId,
  workspaceName,
  currentUserRole,
  onClose,
}: ShareWorkspaceDialogProps) {
  const defaultInviteRole = useSettingsStore(
    (s) => s.workspace.defaultRoleForInvites,
  )
  return (
    <Dialog
      open={open}
      title={`Share "${workspaceName}"`}
      sizeClassName="w-[min(94vw,36rem)]"
      onClose={onClose}
    >
      {open ? (
        <ShareWorkspaceDialogBody
          key={`${workspaceId}:${defaultInviteRole}`}
          open={open}
          workspaceId={workspaceId}
          workspaceName={workspaceName}
          currentUserRole={currentUserRole}
          defaultInviteRole={defaultInviteRole}
          onClose={onClose}
        />
      ) : null}
    </Dialog>
  )
}

function ShareWorkspaceDialogBody({
  open,
  workspaceId,
  workspaceName,
  currentUserRole,
  defaultInviteRole,
  onClose,
}: ShareWorkspaceDialogProps & { defaultInviteRole: AssignableRole }) {
  const [mode, setMode] = useState<ShareMode>('direct')
  const [searchQuery, setSearchQuery] = useState('')
  const [debouncedQuery, setDebouncedQuery] = useState('')
  const [selectedUser, setSelectedUser] = useState<UserSearchResult | null>(null)
  const [directInput, setDirectInput] = useState('')
  const [inviteEmail, setInviteEmail] = useState('')
  const [personalMessage, setPersonalMessage] = useState('')
  const [role, setRole] = useState<AssignableRole>(defaultInviteRole)
  const [linkRole, setLinkRole] = useState<AssignableRole>(defaultInviteRole)
  const [linkExpiryHours, setLinkExpiryHours] = useState<number>(168)
  const [generatedLinkUrl, setGeneratedLinkUrl] = useState<string | null>(null)
  const [copiedLink, setCopiedLink] = useState(false)
  const [directFieldError, setDirectFieldError] = useState<string | null>(null)
  const [inviteFieldError, setInviteFieldError] = useState<string | null>(null)
  const [unregisteredSuggestionEmail, setUnregisteredSuggestionEmail] = useState<string | null>(null)

  const canAssignAdmin = currentUserRole === 'OWNER'
  const isOwnerOrAdmin = currentUserRole === 'OWNER' || currentUserRole === 'ADMIN'

  useEffect(() => {
    const timer = setTimeout(() => {
      setDebouncedQuery(searchQuery.trim())
    }, 200)
    return () => clearTimeout(timer)
  }, [searchQuery])

  const { data: searchResults = [], isFetching: isSearching } = useUserSearchQuery(
    debouncedQuery,
    workspaceId,
    open && mode === 'direct' && debouncedQuery.length >= 2,
  )
  const { data: pendingInvitations = [] } = useWorkspaceInvitationsQuery(
    workspaceId,
    open && isOwnerOrAdmin,
  )
  const { data: activeLinks = [] } = useWorkspaceInvitationLinksQuery(
    workspaceId,
    open && isOwnerOrAdmin && mode === 'link',
  )

  const addMemberMutation = useAddMemberMutation(workspaceId)
  const createInviteMutation = useCreateInvitationMutation(workspaceId)
  const revokeInviteMutation = useRevokeInvitationMutation(workspaceId)
  const resendInviteMutation = useResendInvitationMutation(workspaceId)
  const createLinkMutation = useCreateInvitationLinkMutation(workspaceId)
  const regenerateLinkMutation = useRegenerateInvitationLinkMutation(workspaceId)
  const revokeLinkMutation = useRevokeInvitationLinkMutation(workspaceId)

  const resetAndClose = () => {
    setDirectFieldError(null)
    setInviteFieldError(null)
    setUnregisteredSuggestionEmail(null)
    setSelectedUser(null)
    setSearchQuery('')
    setDirectInput('')
    setInviteEmail('')
    setPersonalMessage('')
    onClose()
  }

  const handleSelectCandidate = (candidate: UserSearchResult) => {
    setSelectedUser(candidate)
    setDirectInput(candidate.username)
    setDirectFieldError(null)
    setUnregisteredSuggestionEmail(null)
  }

  const switchToEmailInvite = (prefillEmail?: string) => {
    const candidate = (prefillEmail ?? directInput).trim()
    if (EMAIL_PATTERN.test(candidate)) {
      setInviteEmail(candidate)
    }
    setDirectFieldError(null)
    setUnregisteredSuggestionEmail(null)
    setMode('invite')
  }

  const handleDirectShare = async () => {
    setDirectFieldError(null)
    setUnregisteredSuggestionEmail(null)

    const trimmed = directInput.trim()
    if (!selectedUser && !trimmed) {
      setDirectFieldError('Select a registered user or enter an email address or username.')
      return
    }

    try {
      const payload = selectedUser
        ? { userId: selectedUser.id, role }
        : EMAIL_PATTERN.test(trimmed)
          ? { email: trimmed, role }
          : { identifier: trimmed, role }

      const member = await addMemberMutation.mutateAsync(payload)
      notifySuccess(`Shared "${workspaceName}" with @${member.username} as ${member.role}.`)
      setSelectedUser(null)
      setDirectInput('')
      setSearchQuery('')
    } catch (err) {
      if (err instanceof ApiClientError && err.status === 404) {
        const candidateEmail = EMAIL_PATTERN.test(trimmed) ? trimmed : undefined
        if (candidateEmail) {
          setUnregisteredSuggestionEmail(candidateEmail)
        } else {
          setDirectFieldError('No registered account found. You can invite this person by email.')
        }
        return
      }
      const message =
        err instanceof Error ? err.message : 'Unable to share workspace right now.'
      setDirectFieldError(message)
      notifyError(message)
    }
  }

  const handleSendEmailInvite = async () => {
    setInviteFieldError(null)
    const trimmedEmail = inviteEmail.trim()
    if (!trimmedEmail) {
      setInviteFieldError('Recipient email address is required.')
      return
    }
    if (!EMAIL_PATTERN.test(trimmedEmail)) {
      setInviteFieldError('Enter a valid email address.')
      return
    }

    try {
      const created = await createInviteMutation.mutateAsync({
        email: trimmedEmail,
        role,
        personalMessage: personalMessage.trim() || undefined,
      })

      if (created.emailSent) {
        notifySuccess(
          `Invitation email sent to ${created.inviteeEmail ?? trimmedEmail} as ${created.role}.`,
        )
      } else {
        notifyWarning(
          `Invitation saved for ${created.inviteeEmail ?? trimmedEmail}, but email delivery failed: ${
            created.emailError ?? 'Check email provider configuration.'
          }`,
        )
      }
      setInviteEmail('')
      setPersonalMessage('')
    } catch (err) {
      const message =
        err instanceof Error ? err.message : 'Unable to send email invitation right now.'
      setInviteFieldError(message)
      notifyError(message)
    }
  }

  const handleResendInvite = async (invitationId: string, recipientLabel: string) => {
    try {
      const updated = await resendInviteMutation.mutateAsync(invitationId)
      if (updated.emailSent) {
        notifySuccess(`Invitation email resent to ${recipientLabel}.`)
      } else {
        notifyWarning(
          `Resend attempted for ${recipientLabel}, but email delivery failed: ${
            updated.emailError ?? 'Check email provider configuration.'
          }`,
        )
      }
    } catch (err) {
      notifyError(err instanceof Error ? err.message : 'Failed to resend invitation.')
    }
  }

  const handleRevoke = async (invitationId: string, targetLabel: string) => {
    try {
      await revokeInviteMutation.mutateAsync(invitationId)
      notifySuccess(`Revoked pending invitation for ${targetLabel}.`)
    } catch (err) {
      notifyError(err instanceof Error ? err.message : 'Failed to revoke invitation.')
    }
  }

  const handleGenerateLink = async () => {
    try {
      const result = await createLinkMutation.mutateAsync({
        role: linkRole,
        expiresInHours: linkExpiryHours,
      })
      setGeneratedLinkUrl(result.inviteUrl)
      setCopiedLink(false)
      notifySuccess('Shareable invitation link generated.')
    } catch (err) {
      notifyError(err instanceof Error ? err.message : 'Failed to generate invitation link.')
    }
  }

  const handleRegenerateLink = async (invitationId: string) => {
    try {
      const result = await regenerateLinkMutation.mutateAsync({
        invitationId,
        payload: {
          role: linkRole,
          expiresInHours: linkExpiryHours,
        },
      })
      setGeneratedLinkUrl(result.inviteUrl)
      setCopiedLink(false)
      notifySuccess('New invitation link generated. Previous link was revoked.')
    } catch (err) {
      notifyError(err instanceof Error ? err.message : 'Failed to regenerate invitation link.')
    }
  }

  const handleRevokeLink = async (invitationId: string) => {
    try {
      await revokeLinkMutation.mutateAsync(invitationId)
      setGeneratedLinkUrl(null)
      setCopiedLink(false)
      notifySuccess('Shareable invitation link revoked.')
    } catch (err) {
      notifyError(err instanceof Error ? err.message : 'Failed to revoke invitation link.')
    }
  }

  const handleCopyLink = async () => {
    if (!generatedLinkUrl) return
    try {
      await navigator.clipboard.writeText(generatedLinkUrl)
      setCopiedLink(true)
      notifySuccess('Invitation link copied to clipboard.')
      setTimeout(() => setCopiedLink(false), 2500)
    } catch {
      notifyError('Unable to copy link automatically. Please copy it manually.')
    }
  }

  const roleOptions = (
    <>
      <option value="MEMBER">Editor (MEMBER)</option>
      <option value="VIEWER">Viewer (VIEWER)</option>
      {canAssignAdmin && <option value="ADMIN">Admin (ADMIN)</option>}
    </>
  )

  const currentActiveLink = activeLinks[0] ?? null

  return (
      <div className="space-y-4">
        <div
          className="grid grid-cols-3 gap-1 rounded-md border border-border bg-canvas p-1"
          role="tablist"
          aria-label="Sharing methods"
        >
          <button
            type="button"
            role="tab"
            aria-selected={mode === 'direct'}
            onClick={() => setMode('direct')}
            className={`inline-flex items-center justify-center gap-1.5 rounded px-2.5 py-1.5 text-xs font-medium transition-colors ${
              mode === 'direct'
                ? 'bg-accent text-canvas'
                : 'text-ink-muted hover:text-ink'
            }`}
          >
            <UserPlus className="h-3.5 w-3.5" aria-hidden="true" />
            Direct Share
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={mode === 'invite'}
            onClick={() => setMode('invite')}
            className={`inline-flex items-center justify-center gap-1.5 rounded px-2.5 py-1.5 text-xs font-medium transition-colors ${
              mode === 'invite'
                ? 'bg-accent text-canvas'
                : 'text-ink-muted hover:text-ink'
            }`}
          >
            <Mail className="h-3.5 w-3.5" aria-hidden="true" />
            Invite by Email
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={mode === 'link'}
            onClick={() => setMode('link')}
            className={`inline-flex items-center justify-center gap-1.5 rounded px-2.5 py-1.5 text-xs font-medium transition-colors ${
              mode === 'link'
                ? 'bg-accent text-canvas'
                : 'text-ink-muted hover:text-ink'
            }`}
          >
            <Link2 className="h-3.5 w-3.5" aria-hidden="true" />
            Share Link
          </button>
        </div>

        {mode === 'direct' && (
          <div className="space-y-4">
            <Input
              label="Search registered users"
              type="search"
              placeholder="Search username or email..."
              value={searchQuery}
              leadingIcon={<Search className="h-3.5 w-3.5" />}
              onChange={(e) => {
                setSearchQuery(e.target.value)
                if (selectedUser && e.target.value !== selectedUser.username) {
                  setSelectedUser(null)
                }
              }}
            />

            {debouncedQuery.length >= 2 && (
              <div className="max-h-40 overflow-y-auto rounded-md border border-border bg-canvas/60">
                {isSearching ? (
                  <p className="px-3 py-2 text-xs text-ink-muted">Searching users...</p>
                ) : searchResults.length === 0 ? (
                  <div className="flex flex-wrap items-center justify-between gap-2 px-3 py-2.5 text-xs text-ink-muted">
                    <span>
                      No registered account found. You can invite this person by email.
                    </span>
                    <button
                      type="button"
                      onClick={() =>
                        switchToEmailInvite(
                          EMAIL_PATTERN.test(debouncedQuery) ? debouncedQuery : undefined,
                        )
                      }
                      className="font-medium text-accent hover:underline"
                    >
                      Invite via Email →
                    </button>
                  </div>
                ) : (
                  <ul className="divide-y divide-border">
                    {searchResults.map((candidate) => (
                      <li key={candidate.id}>
                        <button
                          type="button"
                          disabled={candidate.alreadyMember}
                          onClick={() => handleSelectCandidate(candidate)}
                          className="flex w-full items-center justify-between gap-2 px-3 py-2 text-left text-xs transition-colors hover:bg-surface-elevated disabled:cursor-not-allowed disabled:opacity-55"
                        >
                          <div className="flex min-w-0 items-center gap-2">
                            <Avatar label={candidate.avatarInitials} size="sm" />
                            <div className="min-w-0">
                              <p className="truncate font-medium text-ink">
                                @{candidate.username}
                              </p>
                              <p className="truncate text-[11px] text-ink-subtle">
                                {candidate.maskedEmail}
                              </p>
                            </div>
                          </div>
                          {candidate.alreadyMember ? (
                            <Badge variant="neutral">Member</Badge>
                          ) : candidate.pendingInvitation ? (
                            <Badge variant="planned">Invited</Badge>
                          ) : selectedUser?.id === candidate.id ? (
                            <Check className="h-3.5 w-3.5 text-accent" />
                          ) : null}
                        </button>
                      </li>
                    ))}
                  </ul>
                )}
              </div>
            )}

            <Input
              label="Collaborator email address"
              type="text"
              placeholder="collaborator@example.com or username"
              value={directInput}
              error={directFieldError ?? undefined}
              onChange={(e) => {
                setDirectInput(e.target.value)
                setSelectedUser(null)
                setDirectFieldError(null)
                setUnregisteredSuggestionEmail(null)
              }}
            />

            {unregisteredSuggestionEmail && (
              <div
                role="status"
                className="flex flex-wrap items-center justify-between gap-2 rounded-md border border-accent/30 bg-accent/10 px-3 py-2 text-xs text-ink"
              >
                <span>
                  No registered account found. You can invite this person by email.
                </span>
                <Button
                  type="button"
                  size="sm"
                  variant="secondary"
                  onClick={() => switchToEmailInvite(unregisteredSuggestionEmail)}
                >
                  Invite via Email
                </Button>
              </div>
            )}

            <div className="flex flex-col gap-1.5">
              <label
                htmlFor="share-role-select"
                className="text-xs font-medium text-ink-muted"
              >
                Access role
              </label>
              <select
                id="share-role-select"
                value={role}
                onChange={(e) => setRole(e.target.value as AssignableRole)}
                className="min-h-9 rounded-md border border-border bg-canvas px-3 py-2 font-mono text-xs text-ink focus:border-accent"
              >
                {roleOptions}
              </select>
              <p className="text-[11px] text-ink-subtle">
                {role === 'VIEWER'
                  ? 'Viewer: read-only workspace inspection and execution without editing.'
                  : role === 'ADMIN'
                    ? 'Admin: full editing plus collaborator management.'
                    : 'Editor (Member): real-time collaborative editing and file management.'}
              </p>
            </div>

            <div className="flex justify-end gap-2 pt-2">
              <Button variant="secondary" type="button" onClick={resetAndClose}>
                Close
              </Button>
              <Button
                variant="primary"
                type="button"
                disabled={addMemberMutation.isPending}
                onClick={() => void handleDirectShare()}
              >
                {addMemberMutation.isPending ? 'Sharing...' : 'Share Workspace'}
              </Button>
            </div>
          </div>
        )}

        {mode === 'invite' && (
          <div className="space-y-4">
            <Input
              label="Recipient email address"
              type="email"
              placeholder="teammate@company.com"
              value={inviteEmail}
              error={inviteFieldError ?? undefined}
              onChange={(e) => {
                setInviteEmail(e.target.value)
                setInviteFieldError(null)
              }}
            />

            <div className="flex flex-col gap-1.5">
              <label
                htmlFor="invite-role-select"
                className="text-xs font-medium text-ink-muted"
              >
                Access role
              </label>
              <select
                id="invite-role-select"
                value={role}
                onChange={(e) => setRole(e.target.value as AssignableRole)}
                className="min-h-9 rounded-md border border-border bg-canvas px-3 py-2 font-mono text-xs text-ink focus:border-accent"
              >
                {roleOptions}
              </select>
            </div>

            <div className="flex flex-col gap-1.5">
              <label
                htmlFor="invite-personal-message"
                className="text-xs font-medium text-ink-muted"
              >
                Personal message (optional)
              </label>
              <textarea
                id="invite-personal-message"
                rows={2}
                maxLength={500}
                placeholder="Join me in Sync Engine to review our codebase..."
                value={personalMessage}
                onChange={(e) => setPersonalMessage(e.target.value)}
                className="w-full rounded-md border border-border bg-canvas px-3 py-2 text-xs text-ink placeholder:text-ink-subtle focus:border-accent"
              />
            </div>

            <div className="flex justify-end gap-2">
              <Button variant="secondary" type="button" onClick={resetAndClose}>
                Close
              </Button>
              <Button
                variant="primary"
                type="button"
                disabled={createInviteMutation.isPending}
                leadingIcon={<Send className="h-3.5 w-3.5" />}
                onClick={() => void handleSendEmailInvite()}
              >
                {createInviteMutation.isPending ? 'Sending...' : 'Send Email Invite'}
              </Button>
            </div>

            {isOwnerOrAdmin && pendingInvitations.length > 0 && (
              <div className="space-y-2 border-t border-border pt-3">
                <div className="flex items-center justify-between">
                  <h3 className="text-xs font-semibold text-ink">
                    Pending Invitations
                  </h3>
                  <Badge variant="neutral">{pendingInvitations.length} pending</Badge>
                </div>
                <ul className="max-h-44 divide-y divide-border overflow-y-auto rounded-md border border-border bg-canvas/50">
                  {pendingInvitations.map((inv) => {
                    const targetLabel = inv.inviteeUsername
                      ? `@${inv.inviteeUsername}`
                      : inv.inviteeEmail ?? 'Pending invite'
                    const isEmailInvite =
                      inv.invitationType === 'EMAIL' || Boolean(inv.inviteeEmail)
                    return (
                      <li
                        key={inv.id}
                        className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-xs"
                      >
                        <div className="min-w-0 space-y-0.5">
                          <div className="flex flex-wrap items-center gap-1.5">
                            <span className="truncate font-medium text-ink">
                              {targetLabel}
                            </span>
                            <Badge variant="neutral">{inv.role}</Badge>
                            {isEmailInvite && (
                              <Badge
                                variant={inv.emailSent ? 'accent' : 'planned'}
                              >
                                {inv.emailSent ? 'Email sent' : 'Email failed'}
                              </Badge>
                            )}
                          </div>
                          {inv.emailError && !inv.emailSent && (
                            <p className="inline-flex items-center gap-1 text-[11px] text-amber-300">
                              <AlertCircle className="h-3 w-3 shrink-0" />
                              {inv.emailError}
                            </p>
                          )}
                        </div>
                        <div className="flex items-center gap-1">
                          {isEmailInvite && (
                            <Button
                              variant="ghost"
                              size="sm"
                              disabled={resendInviteMutation.isPending}
                              onClick={() => void handleResendInvite(inv.id, targetLabel)}
                              className="text-accent hover:bg-accent/10"
                            >
                              Resend
                            </Button>
                          )}
                          <Button
                            variant="ghost"
                            size="sm"
                            disabled={revokeInviteMutation.isPending}
                            leadingIcon={<X className="h-3 w-3" />}
                            onClick={() => void handleRevoke(inv.id, targetLabel)}
                            className="text-red-400 hover:bg-red-500/10 hover:text-red-300"
                          >
                            Revoke
                          </Button>
                        </div>
                      </li>
                    )
                  })}
                </ul>
              </div>
            )}
          </div>
        )}

        {mode === 'link' && (
          <div className="space-y-4">
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div className="flex flex-col gap-1.5">
                <label
                  htmlFor="link-role-select"
                  className="text-xs font-medium text-ink-muted"
                >
                  Link access role
                </label>
                <select
                  id="link-role-select"
                  value={linkRole}
                  onChange={(e) => setLinkRole(e.target.value as AssignableRole)}
                  className="min-h-9 rounded-md border border-border bg-canvas px-3 py-2 font-mono text-xs text-ink focus:border-accent"
                >
                  {roleOptions}
                </select>
              </div>

              <div className="flex flex-col gap-1.5">
                <label
                  htmlFor="link-expiry-select"
                  className="text-xs font-medium text-ink-muted"
                >
                  Link expires in
                </label>
                <select
                  id="link-expiry-select"
                  value={linkExpiryHours}
                  onChange={(e) => setLinkExpiryHours(Number(e.target.value))}
                  className="min-h-9 rounded-md border border-border bg-canvas px-3 py-2 font-mono text-xs text-ink focus:border-accent"
                >
                  <option value={24}>24 hours</option>
                  <option value={72}>3 days</option>
                  <option value={168}>7 days</option>
                  <option value={720}>30 days</option>
                </select>
              </div>
            </div>

            {generatedLinkUrl && (
              <div className="space-y-2 rounded-md border border-accent/30 bg-accent/10 p-3">
                <p className="text-[11px] font-medium text-ink">
                  Shareable invitation URL (copy now — raw token is not stored):
                </p>
                <div className="flex items-center gap-2">
                  <input
                    type="text"
                    readOnly
                    value={generatedLinkUrl}
                    aria-label="Generated invitation URL"
                    className="w-full rounded border border-border bg-canvas px-2.5 py-1.5 font-mono text-[11px] text-ink"
                  />
                  <Button
                    type="button"
                    size="sm"
                    variant="secondary"
                    leadingIcon={
                      copiedLink ? (
                        <Check className="h-3.5 w-3.5 text-emerald-400" />
                      ) : (
                        <Copy className="h-3.5 w-3.5" />
                      )
                    }
                    onClick={() => void handleCopyLink()}
                  >
                    {copiedLink ? 'Copied' : 'Copy'}
                  </Button>
                </div>
              </div>
            )}

            {currentActiveLink ? (
              <div className="space-y-3 rounded-md border border-border bg-canvas/50 p-3 text-xs">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex items-center gap-2">
                    <Badge variant="accent">Active Link</Badge>
                    <Badge variant="neutral">{currentActiveLink.role}</Badge>
                  </div>
                  <span className="inline-flex items-center gap-1 text-[11px] text-ink-subtle">
                    <Clock className="h-3 w-3" />
                    {currentActiveLink.expiresAt
                      ? `Expires ${formatShortDate(currentActiveLink.expiresAt)}`
                      : 'Active'}
                  </span>
                </div>
                <p className="text-[11px] text-ink-muted">
                  Accepted {currentActiveLink.useCount ?? 0} time
                  {(currentActiveLink.useCount ?? 0) === 1 ? '' : 's'}. Regenerate to rotate the token immediately or revoke to disable access.
                </p>
                <div className="flex flex-wrap items-center justify-end gap-2">
                  <Button
                    type="button"
                    size="sm"
                    variant="ghost"
                    disabled={revokeLinkMutation.isPending}
                    leadingIcon={<Trash2 className="h-3.5 w-3.5" />}
                    onClick={() => void handleRevokeLink(currentActiveLink.id)}
                    className="text-red-400 hover:bg-red-500/10 hover:text-red-300"
                  >
                    Revoke link
                  </Button>
                  <Button
                    type="button"
                    size="sm"
                    variant="secondary"
                    disabled={regenerateLinkMutation.isPending}
                    leadingIcon={<RefreshCw className="h-3.5 w-3.5" />}
                    onClick={() => void handleRegenerateLink(currentActiveLink.id)}
                  >
                    {regenerateLinkMutation.isPending ? 'Regenerating...' : 'Regenerate link'}
                  </Button>
                </div>
              </div>
            ) : (
              <p className="text-xs text-ink-subtle">
                No active shareable link exists for this workspace yet. Generate one to allow teammates to join after signing in.
              </p>
            )}

            <div className="flex justify-end gap-2 pt-2">
              <Button variant="secondary" type="button" onClick={resetAndClose}>
                Close
              </Button>
              <Button
                variant="primary"
                type="button"
                disabled={createLinkMutation.isPending}
                leadingIcon={<Link2 className="h-3.5 w-3.5" />}
                onClick={() => void handleGenerateLink()}
              >
                {createLinkMutation.isPending
                  ? 'Generating...'
                  : currentActiveLink
                    ? 'Generate New Link'
                    : 'Generate Link'}
              </Button>
            </div>
          </div>
        )}
      </div>
  )
}
