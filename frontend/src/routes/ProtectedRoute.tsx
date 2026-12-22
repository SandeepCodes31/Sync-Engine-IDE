import { Navigate, Outlet, useLocation } from 'react-router-dom'
import { useSettingsBootstrap } from '../hooks/useSettings'
import { useAuthStore } from '../store/authStore'

export function ProtectedRoute() {
  const status = useAuthStore((s) => s.status)
  const location = useLocation()

  useSettingsBootstrap()

  if (status === 'initializing') {
    return (
      <div className="flex min-h-dvh items-center justify-center bg-canvas text-ink">
        <p className="font-mono text-xs text-ink-muted">
          Verifying session...
        </p>
      </div>
    )
  }

  if (status !== 'authenticated') {
    return <Navigate to="/login" state={{ from: location }} replace />
  }

  return <Outlet />
}
