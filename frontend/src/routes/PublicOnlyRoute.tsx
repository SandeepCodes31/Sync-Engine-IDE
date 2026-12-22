import { Navigate, Outlet } from 'react-router-dom'
import { useAuthStore } from '../store/authStore'

export function PublicOnlyRoute() {
  const status = useAuthStore((s) => s.status)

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
    return <Navigate to="/dashboard" replace />
  }

  return <Outlet />
}
