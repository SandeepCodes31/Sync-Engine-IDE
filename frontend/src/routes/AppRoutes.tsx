import { lazy, Suspense } from 'react'
import { Route, Routes } from 'react-router-dom'
import { AppLayout } from '../components/layout/AppLayout'
import { AcceptInvitationPage } from '../pages/AcceptInvitationPage'
import { DashboardPage } from '../pages/DashboardPage'
import { HelpDocsPage } from '../pages/HelpDocsPage'
import { LoginPage } from '../pages/LoginPage'
import { NotFoundPage } from '../pages/NotFoundPage'
import { RecentActivityPage } from '../pages/RecentActivityPage'
import { RegistrationPage } from '../pages/RegistrationPage'
import { SettingsPage } from '../pages/SettingsPage'
import { SharedWithMePage } from '../pages/SharedWithMePage'
import { WorkspaceDetailsPage } from '../pages/WorkspaceDetailsPage'
import { WorkspacesPage } from '../pages/WorkspacesPage'
import { ProtectedRoute } from './ProtectedRoute'
import { PublicOnlyRoute } from './PublicOnlyRoute'

const WorkspaceEditorPage = lazy(() =>
  import('../pages/WorkspaceEditorPage').then((mod) => ({
    default: mod.WorkspaceEditorPage,
  })),
)

export function AppRoutes() {
  return (
    <Routes>
      <Route element={<PublicOnlyRoute />}>
        <Route path="/login" element={<LoginPage />} />
        <Route path="/register" element={<RegistrationPage />} />
      </Route>

      <Route path="/invitations/accept" element={<AcceptInvitationPage />} />
      <Route path="/invite/:token" element={<AcceptInvitationPage />} />

      <Route element={<ProtectedRoute />}>
        <Route
          path="/workspaces/:workspaceId/editor"
          element={
            <Suspense
              fallback={
                <div
                  role="status"
                  className="flex h-dvh items-center justify-center bg-canvas text-xs text-ink-muted"
                >
                  Loading collaborative editor...
                </div>
              }
            >
              <WorkspaceEditorPage />
            </Suspense>
          }
        />
        <Route element={<AppLayout />}>
          <Route path="/" element={<DashboardPage />} />
          <Route path="/dashboard" element={<DashboardPage />} />
          <Route path="/workspaces" element={<WorkspacesPage />} />
          <Route
            path="/workspaces/:workspaceId"
            element={<WorkspaceDetailsPage />}
          />
          <Route path="/shared" element={<SharedWithMePage />} />
          <Route path="/activity" element={<RecentActivityPage />} />
          <Route path="/settings" element={<SettingsPage />} />
          <Route path="/docs" element={<HelpDocsPage />} />
          <Route path="/docs/:topicSlug" element={<HelpDocsPage />} />
          <Route path="*" element={<NotFoundPage />} />
        </Route>
      </Route>
    </Routes>
  )
}
