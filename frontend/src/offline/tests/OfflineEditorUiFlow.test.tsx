import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { EditorToolbar } from '../../components/editor/EditorToolbar'
import { Sidebar } from '../../components/layout/Sidebar'
import { defaultOfflineCoordinator } from '../OfflinePersistenceCoordinator'
import { defaultReconnectionMonitor } from '../OfflineReconnectionMonitor'
import { authService } from '../../services/authService'
import { useAuthStore } from '../../store/authStore'

describe('Phase 14 Offline UI Status & Logout Protection', () => {
  afterEach(() => {
    defaultReconnectionMonitor.markBackendReachable()
    defaultReconnectionMonitor.stop()
    vi.restoreAllMocks()
    useAuthStore.getState().clearSession()
  })

  it('renders offline status, Saved locally badge, Recovery required badge, and triggers Retry sync', async () => {
    const user = userEvent.setup()
    const onRetrySync = vi.fn()

    const { rerender } = render(
      <MemoryRouter>
        <EditorToolbar
          workspaceId="ws-1"
          workspaceName="Alpha Workspace"
          activeFileName="App.tsx"
          saveStatus="unsaved"
          saveError={null}
          syncStatus="offline"
          unacknowledgedCount={4}
          isDirty={true}
          connectionStatus="disconnected"
          connectionError="Network unreachable"
          browserOnline={false}
          backendReachable={false}
          collaborators={[]}
          currentUserId="u-1"
          onManualSave={vi.fn()}
          onReconnect={vi.fn()}
          onRetrySync={onRetrySync}
        />
      </MemoryRouter>,
    )

    expect(screen.getByText('Offline (4 pending)')).toBeInTheDocument()
    expect(screen.getByText('Saved locally')).toBeInTheDocument()
    expect(screen.queryByText(/^Saved$/)).not.toBeInTheDocument()

    const retryBtn = screen.getByRole('button', { name: /retry sync/i })
    await user.click(retryBtn)
    expect(onRetrySync).toHaveBeenCalledTimes(1)

    rerender(
      <MemoryRouter>
        <EditorToolbar
          workspaceId="ws-1"
          workspaceName="Alpha Workspace"
          activeFileName="App.tsx"
          saveStatus="error"
          saveError="Corrupted cache"
          syncStatus="recovery_required"
          unacknowledgedCount={0}
          isDirty={false}
          connectionStatus="disconnected"
          connectionError={null}
          browserOnline={true}
          backendReachable={false}
          collaborators={[]}
          currentUserId="u-1"
          onManualSave={vi.fn()}
          onReconnect={vi.fn()}
          onRetrySync={onRetrySync}
        />
      </MemoryRouter>,
    )

    expect(screen.getByText('Recovery required')).toBeInTheDocument()
  })

  it('prompts warning dialog on Sign out when pending offline edits exist and preserves them on confirm', async () => {
    const user = userEvent.setup()
    useAuthStore.getState().setSession(
      {
        id: 'user-offline-logout',
        username: 'dev1',
        email: 'dev1@example.com',
        createdAt: new Date().toISOString(),
      },
      'token-1',
    )

    vi.spyOn(defaultOfflineCoordinator, 'summarizePendingWork').mockResolvedValue({
      totalPendingOperations: 7,
      documentCount: 2,
      workspaceIds: ['ws-1'],
    })
    const logoutSpy = vi.spyOn(authService, 'logout').mockResolvedValue(undefined)

    render(
      <MemoryRouter>
        <Sidebar />
      </MemoryRouter>,
    )

    await user.click(screen.getByRole('button', { name: /sign out/i }))

    await waitFor(() => {
      expect(screen.getByText('Unsynced Local Changes')).toBeInTheDocument()
      expect(screen.getByText(/7 unsynced offline edit\(s\) across 2 document\(s\)/i)).toBeInTheDocument()
    })

    // Logout has NOT been called before confirmation
    expect(logoutSpy).not.toHaveBeenCalled()

    await user.click(screen.getByRole('button', { name: /sign out & keep local changes/i }))
    await waitFor(() => {
      expect(logoutSpy).toHaveBeenCalledWith({ clearPendingLocalData: false })
    })
  })
})
