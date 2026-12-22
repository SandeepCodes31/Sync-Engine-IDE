import {
  AlertCircle,
  CheckCircle2,
  Loader2,
  Mail,
  Search,
  Send,
  UserPlus,
} from 'lucide-react'
import { useEffect, useState, type FormEvent } from 'react'
import { useAddMemberMutation } from '../../hooks/useWorkspaces'
import {
  useCreateInvitationMutation,
  useUserSearchQuery,
} from '../../hooks/useSharing'
import { useSettingsStore } from '../../store/settingsStore'
import type { UserSearchResult } from '../../types/sharing'
import type { WorkspaceRole } from '../../types/workspace'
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

type ShareMode = 'direct' | 'invite'
type AssignableRole = 'ADMIN' | 'MEMBER' | 'VIEWER'

export function ShareWorkspaceDialog({
  open,
  workspaceId,
  workspaceName,
  currentUserRole,
  onClose,
}: ShareWorkspaceDialogProps) {
  const canAssignAdmin = currentUserRole === 'OWNER'
  const defaultInviteRole = useSettingsStore(
    (s) => s.workspace.defaultRoleForInvites,
  )
  const resolvedDefaultRole: AssignableRole =
    defaultInviteRole === 'ADMIN' && !canAssignAdmin
      ? 'MEMBER'
      : (defaultInviteRole as AssignableRole)
  const [searchTerm, setSearchTerm] = useState('')
  const [debouncedQuery, setDebouncedQuery] = useState('')
  const [selectedUser, setSelectedUser] = useState<UserSearchResult | null>(null)
  const [manualEmail, setManualEmail] = useState('')
  const [role, setRole] = useState<AssignableRole>(resolvedDefaultRole)
  const [shareMode, setShareMode] = useState<ShareMode>('direct')
  const [errorMsg, setErrorMsg] = useState<string | null>(null)
  const [successMsg, setSuccessMsg] = useState<string | null>(null)

  const addMemberMutation = useAddMemberMutation(workspaceId)
  const createInviteMutation = useCreateInvitationMutation(workspaceId)
  const {
    data: searchResults = [],
    isFetching: isSearching,
    isError: isSearchError,
  } = useUserSearchQuery(debouncedQuery, workspaceId, open)

  useEffect(() => {
    const timer = setTimeout(() => {
      setDebouncedQuery(searchTerm.trim())
    }, 250)
    return () => clearTimeout(timer)
  }, [searchTerm])

  const resetDialogState = () => {
    setSearchTerm('')
    setDebouncedQuery('')
    setSelectedUser(null)
    setManualEmail('')
    setRole(resolvedDefaultRole)
    setShareMode('direct')
    setErrorMsg(null)
    setSuccessMsg(null)
  }

  const handleClose = () => {
    resetDialogState()
    onClose()
  }

  const isPending = addMemberMutation.isPending || createInviteMutation.isPending

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    setErrorMsg(null)
    setSuccessMsg(null)

    const trimmedEmail = manualEmail.trim()
    const trimmedSearch = searchTerm.trim()

    if (shareMode === 'direct') {
      if (!trimmedEmail || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(trimmedEmail)) {
        setErrorMsg('Enter a valid registered user email for direct sharing, or switch to Invitation mode to share by username.')
        return
      }
      try {
        const added = await addMemberMutation.mutateAsync({
          email: trimmedEmail,
          role,
        })
        setSuccessMsg(
          `Shared "${workspaceName}" with @${added.username} as ${added.role}.`,
        )
        setManualEmail('')
        setSelectedUser(null)
        setSearchTerm('')
      } catch (err) {
        setErrorMsg(err instanceof Error ? err.message : 'Failed to share workspace.')
      }
      return
    }

    // Invitation mode supports selecting a user or providing email/username identifier
    const payload = selectedUser
      ? { userId: selectedUser.id, role }
      : trimmedEmail
        ? { email: trimmedEmail, role }
        : trimmedSearch.length >= 2
          ? { identifier: trimmedSearch, role }
          : null

    if (!payload) {
      setErrorMsg('Search and select a user, or enter their registered email or username.')
      return
    }

    try {
      const invite = await createInviteMutation.mutateAsync(payload)
      setSuccessMsg(
        `Sent workspace invitation to @${invite.inviteeUsername} as ${invite.role}.`,
      )
      setSelectedUser(null)
      setManualEmail('')
      setSearchTerm('')
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Failed to send invitation.')
    }
  }

  return (
    <Dialog
      open={open}
      title={`Share "${workspaceName}"`}
      onClose={handleClose}
    >
      <form onSubmit={handleSubmit} noValidate className="space-y-4">
        <p className="text-xs leading-relaxed text-ink-muted">
          Collaborate with registered Sync Engine developers. You can grant
          immediate access or send an in-app workspace invitation.
        </p>

        {errorMsg && (
          <div
            role="alert"
            className="flex items-start gap-2 rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-300"
          >
            <AlertCircle className="mt-0.5 h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{errorMsg}</span>
          </div>
        )}

        {successMsg && (
          <div
            role="status"
            className="flex items-start gap-2 rounded-md border border-emerald-500/30 bg-emerald-500/10 px-3 py-2 text-xs text-emerald-300"
          >
            <CheckCircle2 className="mt-0.5 h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>{successMsg}</span>
          </div>
        )}

        <div className="grid grid-cols-2 gap-2 rounded-md border border-border bg-canvas/60 p-1">
          <button
            type="button"
            onClick={() => {
              setShareMode('direct')
              setErrorMsg(null)
            }}
            className={`min-h-8 rounded px-2.5 py-1.5 text-xs font-medium transition-colors ${
              shareMode === 'direct'
                ? 'bg-surface-elevated text-ink shadow-xs'
                : 'text-ink-muted hover:text-ink'
            }`}
          >
            Share directly
          </button>
          <button
            type="button"
            onClick={() => {
              setShareMode('invite')
              setErrorMsg(null)
            }}
            className={`min-h-8 rounded px-2.5 py-1.5 text-xs font-medium transition-colors ${
              shareMode === 'invite'
                ? 'bg-surface-elevated text-ink shadow-xs'
                : 'text-ink-muted hover:text-ink'
            }`}
          >
            Send invitation
          </button>
        </div>

        <div className="space-y-2">
          <Input
            label="Find registered developer (username or email)"
            placeholder="Search username or email (min 2 chars)..."
            value={searchTerm}
            onChange={(e) => {
              setSearchTerm(e.target.value)
              if (selectedUser) {
                setSelectedUser(null)
              }
            }}
            leadingIcon={<Search className="h-4 w-4" />}
          />

          {debouncedQuery.length >= 2 && (
            <div className="max-h-40 overflow-y-auto rounded-md border border-border bg-canvas/80">
              {isSearching ? (
                <div className="flex items-center gap-2 px-3 py-2.5 text-xs text-ink-muted">
                  <Loader2 className="h-3.5 w-3.5 animate-spin" aria-hidden="true" />
                  Searching registered users...
                </div>
              ) : isSearchError ? (
                <p className="px-3 py-2.5 text-xs text-red-300">
                  Failed to search users. You can enter a registered email below.
                </p>
              ) : searchResults.length === 0 ? (
                <p className="px-3 py-2.5 text-xs text-ink-subtle">
                  No registered users found matching "{debouncedQuery}".
                </p>
              ) : (
                <ul className="divide-y divide-border">
                  {searchResults.map((candidate) => {
                    const isDisabled =
                      candidate.alreadyMember ||
                      (shareMode === 'invite' && candidate.pendingInvitation)
                    const isSelected = selectedUser?.id === candidate.id

                    return (
                      <li key={candidate.id}>
                        <button
                          type="button"
                          disabled={isDisabled}
                          onClick={() => {
                            setSelectedUser(candidate)
                            setErrorMsg(null)
                            if (shareMode === 'direct') {
                              // Direct sharing validates exact email on backend; switch to invitation if user selected by masked search
                              setShareMode('invite')
                            }
                          }}
                          className={`flex w-full items-center justify-between gap-2 px-3 py-2 text-left text-xs transition-colors ${
                            isSelected
                              ? 'bg-accent/15 text-ink'
                              : isDisabled
                                ? 'cursor-not-allowed opacity-60'
                                : 'hover:bg-surface-elevated'
                          }`}
                        >
                          <div className="flex min-w-0 items-center gap-2.5">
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
                            <Badge variant="neutral">Already member</Badge>
                          ) : candidate.pendingInvitation ? (
                            <Badge variant="planned">Pending invite</Badge>
                          ) : isSelected ? (
                            <Badge variant="accent">Selected</Badge>
                          ) : (
                            <span className="text-[11px] text-accent">Select</span>
                          )}
                        </button>
                      </li>
                    )
                  })}
                </ul>
              )}
            </div>
          )}
        </div>

        {(shareMode === 'direct' || !selectedUser) && (
          <Input
            label={
              shareMode === 'direct'
                ? 'Collaborator email address'
                : 'Or enter exact email address'
            }
            type="email"
            placeholder="developer@example.com"
            value={manualEmail}
            onChange={(e) => setManualEmail(e.target.value)}
            leadingIcon={<Mail className="h-4 w-4" />}
          />
        )}

        {selectedUser && shareMode === 'invite' && (
          <div className="flex items-center justify-between rounded-md border border-accent/40 bg-accent/10 px-3 py-2 text-xs">
            <div className="flex items-center gap-2">
              <Avatar label={selectedUser.avatarInitials} size="sm" />
              <span className="font-medium text-ink">
                Inviting @{selectedUser.username}
              </span>
            </div>
            <button
              type="button"
              onClick={() => setSelectedUser(null)}
              className="text-[11px] text-ink-muted hover:text-ink"
            >
              Clear
            </button>
          </div>
        )}

        <div className="space-y-1.5">
          <label
            htmlFor="share-role-select"
            className="block text-xs font-medium text-ink-muted"
          >
            Access Role
          </label>
          <select
            id="share-role-select"
            value={role}
            onChange={(e) => setRole(e.target.value as AssignableRole)}
            className="min-h-9 w-full rounded-md border border-border bg-surface px-3 py-2 text-xs text-ink focus:border-accent"
          >
            <option value="MEMBER">
              Editor (MEMBER) — Can view, create, rename, and edit documents
            </option>
            <option value="VIEWER">
              Viewer (VIEWER) — Read-only access; cannot modify documents or files
            </option>
            {canAssignAdmin && (
              <option value="ADMIN">
                Admin (ADMIN) — Editor access plus member and settings management
              </option>
            )}
          </select>
        </div>

        <div className="flex items-center justify-end gap-2 border-t border-border pt-4">
          <Button type="button" variant="secondary" onClick={handleClose}>
            Cancel
          </Button>
          <Button
            type="submit"
            variant="primary"
            disabled={isPending}
            leadingIcon={
              shareMode === 'invite' ? (
                <Send className="h-3.5 w-3.5" />
              ) : (
                <UserPlus className="h-3.5 w-3.5" />
              )
            }
          >
            {isPending
              ? shareMode === 'invite'
                ? 'Sending...'
                : 'Sharing...'
              : shareMode === 'invite'
                ? 'Send invitation'
                : 'Share workspace'}
          </Button>
        </div>
      </form>
    </Dialog>
  )
}
