import { Navigate, Outlet, useLocation } from 'react-router-dom'
import { useAuthStore } from '../store/authStore'

interface RedirectState {
  from?: { pathname?: string; search?: string }
}

export function PublicOnlyRoute() {
  const status = useAuthStore((s) => s.status)
  const location = useLocation()
  const state = (location.state as RedirectState | null) ?? null

  if (status === 'initializing') {
    return (
      <div className="flex min-h-dvh items-center justify-center bg-canvas text-ink">
        <p className="font-mono text-xs text-ink-muted">
          Verifying session...
        </p>
      </div>
    )
  }

  if (status === 'authenticated') {
    const rawTarget =
      state?.from?.pathname
        ? `${state.from.pathname}${state.from.search ?? ''}`
        : null
    const safeTarget =
      typeof rawTarget === 'string' &&
      rawTarget.startsWith('/') &&
      !rawTarget.startsWith('//') &&
      !rawTarget.includes('://')
        ? rawTarget
        : '/dashboard'
    return <Navigate to={safeTarget} replace />
  }

  return <Outlet />
}
