import {
  AlertCircle,
  ArrowLeft,
  Calendar,
  Code2,
  LogOut,
  Share2,
  Shield,
  Trash2,
  UserPlus,
  Users,
  X,
} from 'lucide-react'
import type { FormEvent } from 'react'
import { useEffect, useId, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { Avatar } from '../components/ui/Avatar'
import { Badge } from '../components/ui/Badge'
import { Button } from '../components/ui/Button'
import { Card } from '../components/ui/Card'
import { ConfirmDialog } from '../components/ui/ConfirmDialog'
import { Input } from '../components/ui/Input'
import { ShareWorkspaceDialog } from '../components/workspace/ShareWorkspaceDialog'
import { WebSocketDiagnosticsCard } from '../components/websocket/WebSocketDiagnosticsCard'
import {
  useResendInvitationMutation,
  useRevokeInvitationMutation,
  useWorkspaceInvitationsQuery,
} from '../hooks/useSharing'
import {
  useAddMemberMutation,
  useDeleteWorkspaceMutation,
  useLeaveWorkspaceMutation,
  useRemoveMemberMutation,
  useUpdateMemberRoleMutation,
  useUpdateWorkspaceMutation,
  useWorkspaceQuery,
} from '../hooks/useWorkspaces'
import { ApiClientError } from '../services/apiClient'
import { useAuthStore } from '../store/authStore'
import type { WorkspaceMember } from '../types/workspace'
import { formatShortDate } from '../utils/date'
import { notifyError, notifySuccess, notifyWarning } from '../utils/toast'

export function WorkspaceDetailsPage() {
  const { workspaceId = '' } = useParams<{ workspaceId: string }>()
  const navigate = useNavigate()
  const currentUser = useAuthStore((s) => s.user)

  const { data: workspace, isLoading, isError, error } =
    useWorkspaceQuery(workspaceId)
  const updateWorkspaceMutation = useUpdateWorkspaceMutation(workspaceId)
  const deleteWorkspaceMutation = useDeleteWorkspaceMutation()
  const leaveWorkspaceMutation = useLeaveWorkspaceMutation()
  const addMemberMutation = useAddMemberMutation(workspaceId)
  const updateRoleMutation = useUpdateMemberRoleMutation(workspaceId)
  const removeMemberMutation = useRemoveMemberMutation(workspaceId)

  const descriptionFieldId = useId()

  const [memberEmail, setMemberEmail] = useState('')
  const [memberEmailError, setMemberEmailError] = useState<string | null>(null)

  const [showDeleteConfirm, setShowDeleteConfirm] = useState(false)
  const [showLeaveConfirm, setShowLeaveConfirm] = useState(false)
  const [showShareDialog, setShowShareDialog] = useState(false)
  const [memberToRemove, setMemberToRemove] = useState<WorkspaceMember | null>(
    null,
  )
  const [destructiveError, setDestructiveError] = useState<string | null>(null)

  const canManageInvites =
    workspace?.currentUserRole === 'OWNER' ||
    workspace?.currentUserRole === 'ADMIN'
  const { data: pendingInvitations = [] } = useWorkspaceInvitationsQuery(
    workspaceId,
    Boolean(workspace && canManageInvites),
  )
  const revokeInvitationMutation = useRevokeInvitationMutation(workspaceId)
  const resendInvitationMutation = useResendInvitationMutation(workspaceId)

  useEffect(() => {
    document.title = 'Sync Engine'
  }, [])

  if (isLoading) {
    return (
      <div className="space-y-6" role="status" aria-live="polite">
        <div className="h-24 animate-pulse rounded-lg border border-border bg-surface" />
        <div className="grid grid-cols-1 gap-6 lg:grid-cols-3">
          <div className="h-64 animate-pulse rounded-lg border border-border bg-surface lg:col-span-2" />
          <div className="h-64 animate-pulse rounded-lg border border-border bg-surface" />
        </div>
        <span className="sr-only">Loading workspace details...</span>
      </div>
    )
  }

  if (isError || !workspace) {
    const apiError = error instanceof ApiClientError ? error : null
    const statusLabel =
      apiError?.status === 403
        ? 'Access Denied'
        : apiError?.status === 404
          ? 'Workspace Not Found'
          : apiError?.status === 400
            ? 'Invalid Workspace ID'
            : 'Unable to Load Workspace'

    return (
      <div className="mx-auto max-w-xl py-8">
        <Card className="space-y-4">
          <div className="flex items-center gap-2 text-red-300">
            <AlertCircle className="h-5 w-5 shrink-0" aria-hidden="true" />
            <h1 className="text-base font-semibold">{statusLabel}</h1>
          </div>
          <p className="text-sm text-ink-muted">
            {apiError?.message ??
              'This workspace could not be loaded or you do not have permission to view it.'}
          </p>
          <Link
            to="/dashboard"
            className="inline-flex min-h-9 items-center gap-2 rounded-md border border-border-strong bg-surface-elevated px-3.5 py-2 text-xs font-medium text-ink transition-colors hover:bg-border/60"
          >
            <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
            Back to Dashboard
          </Link>
        </Card>
      </div>
    )
  }

  const isOwner = workspace.currentUserRole === 'OWNER'
  const isOwnerOrAdmin =
    workspace.currentUserRole === 'OWNER' ||
    workspace.currentUserRole === 'ADMIN'

  const handleAddMember = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    setMemberEmailError(null)

    const trimmedEmail = memberEmail.trim()
    if (!trimmedEmail || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(trimmedEmail)) {
      setMemberEmailError('Enter a valid registered user email address')
      return
    }

    try {
      const added = await addMemberMutation.mutateAsync({ email: trimmedEmail })
      setMemberEmail('')
      notifySuccess(`Added @${added.username} as ${added.role}.`)
    } catch (err) {
      notifyError(
        err instanceof Error ? err.message : 'Failed to add member.',
      )
    }
  }

  const handleRoleChange = async (
    targetUserId: string,
    role: 'ADMIN' | 'MEMBER' | 'VIEWER',
  ) => {
    try {
      const updated = await updateRoleMutation.mutateAsync({
        userId: targetUserId,
        payload: { role },
      })
      notifySuccess(`Updated @${updated.username} role to ${updated.role}.`)
    } catch (err) {
      notifyError(
        err instanceof Error ? err.message : 'Failed to update member role.',
      )
    }
  }

  const handleConfirmRemoveMember = async () => {
    if (!memberToRemove) return
    setDestructiveError(null)
    try {
      await removeMemberMutation.mutateAsync(memberToRemove.userId)
      notifySuccess(`Removed @${memberToRemove.username} from workspace.`)
      setMemberToRemove(null)
    } catch (err) {
      setDestructiveError(
        err instanceof Error ? err.message : 'Failed to remove member.',
      )
    }
  }

  const handleConfirmDeleteWorkspace = async () => {
    setDestructiveError(null)
    try {
      await deleteWorkspaceMutation.mutateAsync(workspace.id)
      notifySuccess(`Workspace "${workspace.name}" was deleted.`)
      navigate('/dashboard', { replace: true })
    } catch (err) {
      setDestructiveError(
        err instanceof Error ? err.message : 'Failed to delete workspace.',
      )
    }
  }

  const handleConfirmLeaveWorkspace = async () => {
    setDestructiveError(null)
    try {
      await leaveWorkspaceMutation.mutateAsync(workspace.id)
      notifySuccess(`You left "${workspace.name}".`)
      navigate('/dashboard', { replace: true })
    } catch (err) {
      setDestructiveError(
        err instanceof Error ? err.message : 'Failed to leave workspace.',
      )
    }
  }

  const canRemoveTarget = (member: WorkspaceMember): boolean => {
    if (member.role === 'OWNER') return false
    if (member.userId === currentUser?.id) return false
    if (isOwner) return true
    if (workspace.currentUserRole === 'ADMIN') {
      return member.role === 'MEMBER' || member.role === 'VIEWER'
    }
    return false
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-col gap-4 border-b border-border pb-5 sm:flex-row sm:items-start sm:justify-between">
        <div className="space-y-2">
          <Link
            to="/dashboard"
            className="inline-flex items-center gap-1.5 text-xs text-ink-muted transition-colors hover:text-ink"
          >
            <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
            Back to Dashboard
          </Link>
          <div className="flex flex-wrap items-center gap-2.5">
            <h1 className="text-2xl font-semibold tracking-tight text-ink">
              {workspace.name}
            </h1>
            <Badge variant={isOwner ? 'accent' : 'neutral'}>
              {workspace.currentUserRole}
            </Badge>
          </div>
          <p className="text-sm text-ink-muted">
            {workspace.description || 'No workspace description.'}
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-3 text-xs text-ink-subtle">
          {isOwnerOrAdmin && (
            <Button
              variant="secondary"
              size="sm"
              leadingIcon={<Share2 className="h-3.5 w-3.5" />}
              onClick={() => setShowShareDialog(true)}
            >
              Share workspace
            </Button>
          )}
          <Link
            to={`/workspaces/${encodeURIComponent(workspace.id)}/editor`}
            className="inline-flex min-h-9 items-center gap-2 rounded-md bg-accent-strong px-3.5 py-2 text-xs font-medium text-white shadow-sm transition-colors hover:bg-sky-500"
          >
            <Code2 className="h-4 w-4" aria-hidden="true" />
            Open Code Editor
          </Link>
          <span className="inline-flex items-center gap-1.5 rounded-md border border-border bg-surface px-2.5 py-1.5">
            <Users className="h-3.5 w-3.5" aria-hidden="true" />
            {workspace.memberCount}{' '}
            {workspace.memberCount === 1 ? 'member' : 'members'}
          </span>
          <span className="inline-flex items-center gap-1.5 rounded-md border border-border bg-surface px-2.5 py-1.5">
            <Calendar className="h-3.5 w-3.5" aria-hidden="true" />
            Created {formatShortDate(workspace.createdAt)}
          </span>
        </div>
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-3">
        <Card className="space-y-5 lg:col-span-2">
          <div className="flex items-center justify-between gap-2">
            <div>
              <h2 className="text-sm font-semibold text-ink">Members</h2>
              <p className="text-xs text-ink-subtle">
                Collaborators with access to this workspace
              </p>
            </div>
            <Badge variant="neutral">{workspace.members.length} total</Badge>
          </div>

          {isOwnerOrAdmin && (
            <form
              onSubmit={handleAddMember}
              noValidate
              className="flex flex-col gap-2 rounded-md border border-border bg-canvas/50 p-3 sm:flex-row sm:items-end"
            >
              <div className="flex-1">
                <Input
                  label="Add existing registered user by email"
                  type="email"
                  name="memberEmail"
                  placeholder="collaborator@example.com"
                  value={memberEmail}
                  error={memberEmailError ?? undefined}
                  onChange={(e) => {
                    setMemberEmail(e.target.value)
                    setMemberEmailError(null)
                  }}
                />
              </div>
              <Button
                type="submit"
                variant="primary"
                leadingIcon={<UserPlus className="h-4 w-4" />}
                disabled={addMemberMutation.isPending}
              >
                {addMemberMutation.isPending ? 'Adding...' : 'Add member'}
              </Button>
            </form>
          )}

          <ul className="divide-y divide-border rounded-md border border-border bg-canvas/40">
            {workspace.members.map((member) => {
              const isSelf = member.userId === currentUser?.id
              const canEditRole = isOwner && member.role !== 'OWNER'
              const removable = canRemoveTarget(member)

              return (
                <li
                  key={member.userId}
                  className="flex flex-col gap-3 px-4 py-3 sm:flex-row sm:items-center sm:justify-between"
                >
                  <div className="flex min-w-0 items-center gap-3">
                    <Avatar
                      label={member.username.slice(0, 2).toUpperCase()}
                      size="sm"
                    />
                    <div className="min-w-0">
                      <p className="truncate text-sm font-medium text-ink">
                        @{member.username}{' '}
                        {isSelf && (
                          <span className="font-mono text-[11px] text-ink-subtle">
                            (you)
                          </span>
                        )}
                      </p>
                      <p className="truncate text-xs text-ink-subtle">
                        {member.email} &middot; Joined{' '}
                        {formatShortDate(member.joinedAt)}
                      </p>
                    </div>
                  </div>

                  <div className="flex flex-wrap items-center gap-2">
                    {canEditRole ? (
                      <label className="inline-flex items-center gap-1.5 text-xs text-ink-muted">
                        <span className="sr-only">
                          Role for {member.username}
                        </span>
                        <select
                          aria-label={`Role for ${member.username}`}
                          value={member.role}
                          disabled={updateRoleMutation.isPending}
                          onChange={(e) =>
                            void handleRoleChange(
                              member.userId,
                              e.target.value as 'ADMIN' | 'MEMBER' | 'VIEWER',
                            )
                          }
                          className="min-h-8 rounded-md border border-border bg-surface px-2.5 py-1 font-mono text-xs text-ink focus:border-accent"
                        >
                          <option value="MEMBER">MEMBER</option>
                          <option value="ADMIN">ADMIN</option>
                          <option value="VIEWER">VIEWER</option>
                        </select>
                      </label>
                    ) : (
                      <Badge
                        variant={
                          member.role === 'OWNER' ? 'accent' : 'neutral'
                        }
                      >
                        {member.role}
                      </Badge>
                    )}

                    {removable && (
                      <Button
                        variant="ghost"
                        size="sm"
                        onClick={() => {
                          setDestructiveError(null)
                          setMemberToRemove(member)
                        }}
                        aria-label={`Remove ${member.username}`}
                        className="text-red-400 hover:bg-red-500/10 hover:text-red-300"
                      >
                        Remove
                      </Button>
                    )}
                  </div>
                </li>
              )
            })}
          </ul>

          {isOwnerOrAdmin && pendingInvitations.length > 0 && (
            <div className="space-y-2 border-t border-border pt-4">
              <div className="flex items-center justify-between">
                <h3 className="text-xs font-semibold text-ink">
                  Pending Invitations
                </h3>
                <Badge variant="planned">
                  {pendingInvitations.length} pending
                </Badge>
              </div>
              <ul className="divide-y divide-border rounded-md border border-border bg-canvas/40">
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
                      <div className="min-w-0">
                        <span className="font-medium text-ink">
                          {targetLabel}
                        </span>{' '}
                        <Badge variant="neutral">{inv.role}</Badge>
                        {isEmailInvite && (
                          <Badge
                            variant={inv.emailSent ? 'accent' : 'planned'}
                            className="ml-1.5"
                          >
                            {inv.emailSent ? 'Email sent' : 'Email failed'}
                          </Badge>
                        )}
                        <span className="ml-2 text-[11px] text-ink-subtle">
                          Invited {formatShortDate(inv.createdAt)}
                        </span>
                      </div>
                      <div className="flex items-center gap-1">
                        {isEmailInvite && (
                          <Button
                            variant="ghost"
                            size="sm"
                            disabled={resendInvitationMutation.isPending}
                            onClick={async () => {
                              try {
                                const updated =
                                  await resendInvitationMutation.mutateAsync(
                                    inv.id,
                                  )
                                if (updated.emailSent) {
                                  notifySuccess(
                                    `Invitation email resent to ${targetLabel}.`,
                                  )
                                } else {
                                  notifyWarning(
                                    `Resend attempted for ${targetLabel}: ${
                                      updated.emailError ?? 'Email delivery failed.'
                                    }`,
                                  )
                                }
                              } catch (err) {
                                notifyError(
                                  err instanceof Error
                                    ? err.message
                                    : 'Failed to resend invitation.',
                                )
                              }
                            }}
                            className="text-accent hover:bg-accent/10"
                          >
                            Resend
                          </Button>
                        )}
                        <Button
                          variant="ghost"
                          size="sm"
                          disabled={revokeInvitationMutation.isPending}
                          leadingIcon={<X className="h-3 w-3" />}
                          onClick={async () => {
                            try {
                              await revokeInvitationMutation.mutateAsync(inv.id)
                              notifySuccess(
                                `Revoked pending invitation for ${targetLabel}.`,
                              )
                            } catch (err) {
                              notifyError(
                                err instanceof Error
                                  ? err.message
                                  : 'Failed to revoke invitation.',
                              )
                            }
                          }}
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
        </Card>

        <div className="space-y-6">
          <Card className="space-y-4">
            <div className="flex items-center gap-2">
              <Shield className="h-4 w-4 text-ink-muted" aria-hidden="true" />
              <h2 className="text-sm font-semibold text-ink">
                Workspace Settings
              </h2>
            </div>

            {isOwnerOrAdmin ? (
              <WorkspaceSettingsForm
                key={`${workspace.id}-${workspace.updatedAt}`}
                initialName={workspace.name}
                initialDescription={workspace.description ?? ''}
                descriptionFieldId={descriptionFieldId}
                isPending={updateWorkspaceMutation.isPending}
                onSave={async (payload) => {
                  await updateWorkspaceMutation.mutateAsync(payload)
                  notifySuccess('Workspace settings saved.')
                }}
              />
            ) : (
              <p className="text-xs leading-relaxed text-ink-muted">
                You have{' '}
                <span className="font-mono text-ink">
                  {workspace.currentUserRole}
                </span>{' '}
                access. Only workspace owners and admins can edit workspace
                details.
              </p>
            )}
          </Card>

          <Card className="space-y-3 border-red-500/20">
            <h2 className="text-sm font-semibold text-ink">
              Membership &amp; Danger Zone
            </h2>

            {isOwner ? (
              <>
                <p className="text-xs leading-relaxed text-ink-muted">
                  Deleting this workspace permanently removes it from MongoDB.
                  Owners cannot leave a workspace without deleting it in Phase 5.
                </p>
                <button
                  type="button"
                  onClick={() => {
                    setDestructiveError(null)
                    setShowDeleteConfirm(true)
                  }}
                  className="inline-flex min-h-9 w-full items-center justify-center gap-2 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs font-medium text-red-300 transition-colors hover:bg-red-500/20"
                >
                  <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
                  Delete workspace
                </button>
              </>
            ) : (
              <>
                <p className="text-xs leading-relaxed text-ink-muted">
                  Leaving removes your access to this workspace until an owner
                  or admin adds you back.
                </p>
                <button
                  type="button"
                  onClick={() => {
                    setDestructiveError(null)
                    setShowLeaveConfirm(true)
                  }}
                  className="inline-flex min-h-9 w-full items-center justify-center gap-2 rounded-md border border-red-500/35 bg-red-500/10 px-3 py-2 text-xs font-medium text-red-400 transition-colors hover:border-red-500/50 hover:bg-red-500/15 hover:text-red-300"
                >
                  <LogOut className="h-3.5 w-3.5" aria-hidden="true" />
                  Leave workspace
                </button>
              </>
            )}
          </Card>
        </div>
      </div>

      <WebSocketDiagnosticsCard defaultRoomId={workspace.id} />

      <ShareWorkspaceDialog
        open={showShareDialog}
        workspaceId={workspace.id}
        workspaceName={workspace.name}
        currentUserRole={workspace.currentUserRole}
        onClose={() => setShowShareDialog(false)}
      />

      <ConfirmDialog
        open={showDeleteConfirm}
        title="Delete workspace"
        description={`Are you sure you want to permanently delete "${workspace.name}"? This action cannot be undone.`}
        confirmLabel="Delete workspace"
        isPending={deleteWorkspaceMutation.isPending}
        errorMessage={destructiveError}
        onConfirm={() => void handleConfirmDeleteWorkspace()}
        onClose={() => setShowDeleteConfirm(false)}
      />

      <ConfirmDialog
        open={showLeaveConfirm}
        title="Leave workspace"
        description={`Are you sure you want to leave "${workspace.name}"?`}
        confirmLabel="Leave workspace"
        isPending={leaveWorkspaceMutation.isPending}
        errorMessage={destructiveError}
        onConfirm={() => void handleConfirmLeaveWorkspace()}
        onClose={() => setShowLeaveConfirm(false)}
      />

      <ConfirmDialog
        open={Boolean(memberToRemove)}
        title="Remove member"
        description={
          memberToRemove
            ? `Remove @${memberToRemove.username} (${memberToRemove.email}) from "${workspace.name}"?`
            : ''
        }
        confirmLabel="Remove member"
        isPending={removeMemberMutation.isPending}
        errorMessage={destructiveError}
        onConfirm={() => void handleConfirmRemoveMember()}
        onClose={() => setMemberToRemove(null)}
      />
    </div>
  )
}

interface WorkspaceSettingsFormProps {
  initialName: string
  initialDescription: string
  descriptionFieldId: string
  isPending: boolean
  onSave: (payload: { name: string; description: string }) => Promise<void>
}

function WorkspaceSettingsForm({
  initialName,
  initialDescription,
  descriptionFieldId,
  isPending,
  onSave,
}: WorkspaceSettingsFormProps) {
  const [name, setName] = useState(initialName)
  const [description, setDescription] = useState(initialDescription)
  const [error, setError] = useState<string | null>(null)

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    setError(null)

    const trimmedName = name.trim()
    if (trimmedName.length < 2 || trimmedName.length > 80) {
      setError('Workspace name must be between 2 and 80 characters')
      return
    }
    if (description.trim().length > 500) {
      setError('Description must not exceed 500 characters')
      return
    }

    try {
      await onSave({
        name: trimmedName,
        description: description.trim(),
      })
    } catch (err) {
      setError(
        err instanceof Error ? err.message : 'Failed to update workspace.',
      )
    }
  }

  return (
    <form onSubmit={handleSubmit} noValidate className="space-y-3">
      {error && (
        <div
          role="alert"
          className="rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-300"
        >
          {error}
        </div>
      )}

      <Input
        label="Workspace name"
        type="text"
        name="workspaceName"
        value={name}
        onChange={(e) => setName(e.target.value)}
        required
      />

      <div className="flex flex-col gap-1.5">
        <label
          htmlFor={descriptionFieldId}
          className="text-xs font-medium text-ink-muted"
        >
          Description
        </label>
        <textarea
          id={descriptionFieldId}
          name="workspaceDescription"
          rows={3}
          value={description}
          onChange={(e) => setDescription(e.target.value)}
          className="w-full rounded-md border border-border bg-canvas px-3 py-2 text-sm text-ink placeholder:text-ink-subtle focus:border-accent"
        />
      </div>

      <Button
        type="submit"
        variant="primary"
        className="w-full"
        disabled={isPending}
      >
        {isPending ? 'Saving...' : 'Save changes'}
      </Button>
    </form>
  )
}
