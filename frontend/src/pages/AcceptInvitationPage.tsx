import {
  AlertTriangle,
  ArrowRight,
  Calendar,
  CheckCircle2,
  Loader2,
  LogIn,
  Shield,
  UserPlus,
  Users,
} from 'lucide-react'
import { useEffect, useState } from 'react'
import { Link, useLocation, useNavigate, useParams, useSearchParams } from 'react-router-dom'
import { Badge } from '../components/ui/Badge'
import { BrandLockup } from '../components/ui/BrandLockup'
import { Button } from '../components/ui/Button'
import { Card } from '../components/ui/Card'
import { useQueryClient } from '@tanstack/react-query'
import { activityKeys } from '../hooks/useActivity'
import { sharingKeys } from '../hooks/useSharing'
import { workspaceKeys } from '../hooks/useWorkspaces'
import { ApiClientError } from '../services/apiClient'
import { authService } from '../services/authService'
import { sharingService } from '../services/sharingService'
import { useAuthStore } from '../store/authStore'
import type { ResolvedInvitation } from '../types/sharing'
import { formatShortDate } from '../utils/date'
import { notifyError, notifyInfo, notifySuccess } from '../utils/toast'

function formatRoleLabel(role: string): string {
  switch (role) {
    case 'MEMBER':
      return 'Editor (Member)'
    case 'VIEWER':
      return 'Viewer (Read-Only)'
    default:
      return role
  }
}

export function AcceptInvitationPage() {
  const [searchParams] = useSearchParams()
  const { token: paramToken } = useParams<{ token?: string }>()
  const location = useLocation()
  const navigate = useNavigate()
  const queryClient = useQueryClient()

  const authStatus = useAuthStore((s) => s.status)
  const currentUser = useAuthStore((s) => s.user)

  const token = (searchParams.get('token') ?? paramToken ?? '').trim()

  const [resolved, setResolved] = useState<ResolvedInvitation | null>(null)
  const [resolvedForToken, setResolvedForToken] = useState<string>('')
  const [loadError, setLoadError] = useState<string | null>(null)
  const [isAccepting, setIsAccepting] = useState(false)
  const [acceptError, setAcceptError] = useState<string | null>(null)

  const missingTokenError = token ? null : 'Invitation token is missing from the link.'
  const isLoading = Boolean(token) && resolvedForToken !== token

  useEffect(() => {
    document.title = 'Accept Workspace Invitation — Sync Engine'
  }, [])

  useEffect(() => {
    if (!token) {
      return
    }

    let cancelled = false

    sharingService
      .resolveInvitationToken(token)
      .then((data) => {
        if (!cancelled) {
          setResolved(data)
          setLoadError(null)
          setResolvedForToken(token)
        }
      })
      .catch((err) => {
        if (!cancelled) {
          const message =
            err instanceof ApiClientError
              ? err.message
              : 'This invitation link is invalid or could not be verified.'
          setResolved(null)
          setLoadError(message)
          setResolvedForToken(token)
        }
      })

    return () => {
      cancelled = true
    }
  }, [token])

  const handleAccept = async () => {
    if (!token || isAccepting) return
    setAcceptError(null)
    setIsAccepting(true)
    try {
      const result = await sharingService.acceptInvitationToken(token)
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: workspaceKeys.all }),
        queryClient.invalidateQueries({ queryKey: sharingKeys.all }),
        queryClient.invalidateQueries({ queryKey: activityKeys.all }),
      ])
      if (result.alreadyMember) {
        notifyInfo(`You are already a member of "${result.workspaceName}".`)
      } else {
        notifySuccess(`Joined "${result.workspaceName}" as ${result.role}.`)
      }
      navigate(`/workspaces/${result.workspaceId}/editor`, { replace: true })
    } catch (err) {
      const msg =
        err instanceof Error
          ? err.message
          : 'Unable to accept this invitation right now.'
      setAcceptError(msg)
      notifyError(msg)
    } finally {
      setIsAccepting(false)
    }
  }

  const handleSwitchAccount = async () => {
    await authService.logout()
    navigate('/login', {
      state: { from: location },
    })
  }

  return (
    <div className="flex min-h-dvh flex-col items-center justify-center bg-canvas px-4 py-10 text-ink">
      <div className="w-full max-w-lg space-y-6">
        <div className="flex flex-col items-center gap-2 text-center">
          <BrandLockup size="md" />
          <h1 className="mt-2 text-xl font-semibold tracking-tight text-ink">
            Workspace Collaboration Invitation
          </h1>
          <p className="text-xs text-ink-muted">
            Verify invitation details and join the collaborative workspace
          </p>
        </div>

        <Card className="space-y-5 p-6">
          {isLoading ? (
            <div role="status" className="flex items-center justify-center gap-2 py-8 text-xs text-ink-muted">
              <Loader2 className="h-4 w-4 animate-spin text-accent" aria-hidden="true" />
              <span>Verifying invitation link...</span>
            </div>
          ) : missingTokenError || loadError || !resolved ? (
            <div className="space-y-4">
              <div
                role="alert"
                className="flex items-start gap-2.5 rounded-md border border-red-500/40 bg-red-500/10 p-3.5 text-xs text-red-300"
              >
                <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
                <div>
                  <p className="font-semibold">Invitation unavailable</p>
                  <p className="mt-1 text-red-200/90">
                    {missingTokenError ?? loadError ?? 'This invitation link is invalid or has been removed.'}
                  </p>
                </div>
              </div>
              <div className="flex justify-end">
                <Link
                  to={authStatus === 'authenticated' ? '/dashboard' : '/login'}
                  className="inline-flex min-h-9 items-center gap-1.5 rounded-md border border-border-strong bg-surface-elevated px-3.5 py-1.5 text-xs font-medium text-ink transition-colors hover:bg-border/60"
                >
                  {authStatus === 'authenticated' ? 'Go to Dashboard' : 'Sign in'}
                </Link>
              </div>
            </div>
          ) : (
            <div className="space-y-5">
              <div className="space-y-2 rounded-md border border-border bg-canvas/60 p-4">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex items-center gap-2">
                    <Users className="h-4 w-4 text-accent" aria-hidden="true" />
                    <span className="text-sm font-semibold text-ink">
                      {resolved.workspaceName}
                    </span>
                  </div>
                  <Badge variant="accent">{formatRoleLabel(resolved.role)}</Badge>
                </div>

                <div className="space-y-1 text-xs text-ink-muted">
                  <p>
                    Invited by{' '}
                    <span className="font-medium text-ink">
                      @{resolved.inviterUsername}
                    </span>
                  </p>
                  {resolved.expiresAt && (
                    <p className="inline-flex items-center gap-1.5 text-[11px] text-ink-subtle">
                      <Calendar className="h-3.5 w-3.5" aria-hidden="true" />
                      Expires {formatShortDate(resolved.expiresAt)}
                    </p>
                  )}
                  {resolved.requiresEmailMatch && resolved.maskedInviteeEmail && (
                    <p className="inline-flex items-center gap-1.5 text-[11px] text-amber-300">
                      <Shield className="h-3.5 w-3.5" aria-hidden="true" />
                      Reserved for recipient matching {resolved.maskedInviteeEmail}
                    </p>
                  )}
                </div>
              </div>

              {!resolved.valid ? (
                <div
                  role="alert"
                  className="flex items-start gap-2.5 rounded-md border border-amber-500/40 bg-amber-500/10 p-3.5 text-xs text-amber-200"
                >
                  <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
                  <div>
                    <p className="font-semibold">
                      Invitation {resolved.status.toLowerCase()}
                    </p>
                    <p className="mt-1">
                      {resolved.reason ?? 'This invitation is no longer active.'}
                    </p>
                  </div>
                </div>
              ) : authStatus === 'initializing' ? (
                <div role="status" className="flex items-center justify-center gap-2 py-3 text-xs text-ink-muted">
                  <Loader2 className="h-4 w-4 animate-spin text-accent" aria-hidden="true" />
                  <span>Checking your session...</span>
                </div>
              ) : authStatus !== 'authenticated' ? (
                <div className="space-y-3">
                  <p className="text-xs leading-relaxed text-ink-muted">
                    Sign in to an existing Sync Engine account or create a new account to accept this invitation.
                  </p>
                  <div className="flex flex-col gap-2.5 sm:flex-row">
                    <Button
                      variant="primary"
                      className="flex-1"
                      leadingIcon={<LogIn className="h-4 w-4" />}
                      onClick={() =>
                        navigate('/login', {
                          state: { from: location },
                        })
                      }
                    >
                      Sign in to accept
                    </Button>
                    <Button
                      variant="secondary"
                      className="flex-1"
                      leadingIcon={<UserPlus className="h-4 w-4" />}
                      onClick={() =>
                        navigate('/register', {
                          state: { from: location },
                        })
                      }
                    >
                      Create account
                    </Button>
                  </div>
                </div>
              ) : (
                <div className="space-y-4">
                  <div className="flex items-center justify-between gap-2 rounded-md border border-border bg-surface-elevated/60 px-3 py-2 text-xs">
                    <span className="text-ink-muted">
                      Signed in as{' '}
                      <strong className="text-ink">@{currentUser?.username}</strong>{' '}
                      <span className="text-ink-subtle">({currentUser?.email})</span>
                    </span>
                    <button
                      type="button"
                      onClick={() => void handleSwitchAccount()}
                      className="font-medium text-accent hover:underline"
                    >
                      Switch account
                    </button>
                  </div>

                  {acceptError && (
                    <div
                      role="alert"
                      className="rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-300"
                    >
                      {acceptError}
                    </div>
                  )}

                  <Button
                    type="button"
                    variant="primary"
                    className="w-full"
                    disabled={isAccepting}
                    leadingIcon={
                      isAccepting ? (
                        <Loader2 className="h-4 w-4 animate-spin" />
                      ) : (
                        <CheckCircle2 className="h-4 w-4" />
                      )
                    }
                    onClick={() => void handleAccept()}
                  >
                    {isAccepting
                      ? 'Joining workspace...'
                      : 'Accept Invitation & Open Workspace'}
                  </Button>
                </div>
              )}

              {authStatus === 'authenticated' && (
                <div className="flex justify-end border-t border-border pt-3">
                  <Link
                    to="/shared"
                    className="inline-flex items-center gap-1 text-xs text-ink-muted hover:text-ink"
                  >
                    View Shared with me
                    <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
                  </Link>
                </div>
              )}
            </div>
          )}
        </Card>
      </div>
    </div>
  )
}
