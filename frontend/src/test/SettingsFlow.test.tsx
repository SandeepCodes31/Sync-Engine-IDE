import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { ToastContainer } from 'react-toastify'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { AppRoutes } from '../routes/AppRoutes'
import { dismissToast } from '../utils/toast'
import { ShareWorkspaceDialog } from '../components/workspace/ShareWorkspaceDialog'
import { settingsService } from '../services/settingsService'
import { useAppStore } from '../store/appStore'
import { useAuthStore } from '../store/authStore'
import { useSettingsStore } from '../store/settingsStore'
import type { SettingsBundle } from '../types/settings'
import { webSocketManager, type WsEnvelope } from '../websocket'

function renderSettingsRoute(initialEntry = '/settings') {
  const queryClient = new QueryClient({
    defaultOptions: {
      queries: { retry: false },
      mutations: { retry: false },
    },
  })
  return {
    queryClient,
    ...render(
      <QueryClientProvider client={queryClient}>
        <MemoryRouter initialEntries={[initialEntry]}>
          <AppRoutes />
        </MemoryRouter>
        <ToastContainer position="top-right" autoClose={10000} theme="dark" />
      </QueryClientProvider>,
    ),
  }
}

function makeBundle(overrides?: Partial<SettingsBundle>): SettingsBundle {
  return {
    profile: {
      id: 'user-1',
      username: 'dev_alice',
      displayName: 'dev_alice',
      email: 'alice@example.com',
      bio: '',
      avatarId: 'initials',
      status: 'Active',
      createdAt: '2026-12-01T10:00:00Z',
      updatedAt: '2026-12-01T10:00:00Z',
    },
    editor: {
      fontSize: 13,
      tabSize: 2,
      wordWrap: 'off',
      minimapEnabled: true,
      lineNumbers: 'on',
      autoSaveEnabled: true,
      autoSaveDelayMs: 1400,
      formatOnSave: false,
      bracketPairColorization: true,
      cursorStyle: 'line',
    },
    workspace: {
      defaultRoleForInvites: 'MEMBER',
      defaultLanguage: 'typescript',
      defaultStarterFileEnabled: false,
      confirmBeforeDelete: true,
      autoOpenLastWorkspace: false,
    },
    notifications: {
      inAppNotificationsEnabled: true,
      workspaceInvitations: true,
      roleAndMembershipChanges: true,
      chatMentionsAndMessages: true,
      activityFeedEvents: true,
      browserDesktopNotifications: false,
      soundEffectsEnabled: false,
    },
    appearance: {
      theme: 'dark',
      editorTheme: 'sync-auto',
      uiDensity: 'comfortable',
      reducedMotion: false,
    },
    privacy: {
      showOnlinePresence: true,
      showCurrentDocumentInPresence: true,
      showEmailInMemberDirectory: true,
      allowWorkspaceInvitations: true,
      showActivityInRecentFeed: true,
    },
    updatedAt: '2026-12-01T10:00:00Z',
    ...overrides,
  }
}

describe('Settings Feature Frontend', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    dismissToast()
    localStorage.clear()
    document.documentElement.dataset.theme = 'dark'
    useAppStore.setState({ isMobileSidebarOpen: false, activeModal: null })
    useSettingsStore.getState().resetToDefaults()
    useAuthStore.getState().setSession(
      {
        id: 'user-1',
        username: 'dev_alice',
        email: 'alice@example.com',
        createdAt: '2026-12-01T10:00:00Z',
      },
      'jwt-token-initial',
    )
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      new Response(
        JSON.stringify({ success: true, data: { unreadCount: 0 } }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      ),
    )
  })

  afterEach(() => {
    dismissToast()
  })

  it('renders live Settings page with 6 categories and removes Planned badge from Sidebar', async () => {
    vi.spyOn(settingsService, 'getSettings').mockResolvedValue(makeBundle())

    renderSettingsRoute('/settings')

    expect(
      await screen.findByRole('heading', { name: 'Settings' }),
    ).toBeInTheDocument()
    const nav = await screen.findByRole('navigation', {
      name: 'Settings categories',
    })
    expect(nav).toHaveTextContent('Account')
    expect(nav).toHaveTextContent('Editor')
    expect(nav).toHaveTextContent('Workspace')
    expect(nav).toHaveTextContent('Notifications')
    expect(nav).toHaveTextContent('Appearance')
    expect(nav).toHaveTextContent('Privacy & Security')

    // Sidebar Settings link has no Planned badge
    const settingsLink = screen.getByRole('link', { name: 'Settings' })
    expect(settingsLink).not.toHaveTextContent('Planned')
  })

  it('shows retry state on load error and recovers cleanly', async () => {
    const user = userEvent.setup()
    const spy = vi
      .spyOn(settingsService, 'getSettings')
      .mockRejectedValueOnce(new Error('Mongo timeout'))
      .mockResolvedValueOnce(makeBundle())

    renderSettingsRoute('/settings')

    expect(
      await screen.findByText('Failed to load your settings.'),
    ).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: 'Retry' }))

    expect(
      await screen.findByRole('heading', { name: 'Profile Information' }),
    ).toBeInTheDocument()
    expect(spy).toHaveBeenCalledTimes(2)
  })

  it('updates Account profile, removes color presets, uploads/removes profile photo, syncs navbar avatar, and guards unsaved edits', async () => {
    const user = userEvent.setup()
    const initial = makeBundle()
    const updatedProfile = makeBundle({
      profile: {
        ...initial.profile,
        displayName: 'Alice Lead',
        bio: 'Distributed systems dev',
        avatarId: 'initials',
      },
    })
    const uploadedBundle = makeBundle({
      profile: {
        ...updatedProfile.profile,
        profilePhotoUrl: '/api/v1/profile-photos/675000000000000000000999',
      },
    })

    const createObjSpy = vi
      .spyOn(URL, 'createObjectURL')
      .mockReturnValue('blob:mock-avatar-preview')
    const revokeObjSpy = vi
      .spyOn(URL, 'revokeObjectURL')
      .mockImplementation(() => undefined)

    vi.spyOn(settingsService, 'getSettings').mockResolvedValue(initial)
    const updateProfileSpy = vi
      .spyOn(settingsService, 'updateProfile')
      .mockResolvedValue(updatedProfile)
    const uploadPhotoSpy = vi
      .spyOn(settingsService, 'uploadProfilePhoto')
      .mockResolvedValue(uploadedBundle)
    const removePhotoSpy = vi
      .spyOn(settingsService, 'removeProfilePhoto')
      .mockResolvedValue(updatedProfile)

    renderSettingsRoute('/settings')

    const displayNameInput = await screen.findByLabelText('Display name')
    expect(screen.queryByRole('radiogroup', { name: 'Avatar color preset' })).not.toBeInTheDocument()

    await user.clear(displayNameInput)
    await user.type(displayNameInput, 'Alice Lead')

    // Attempt category switch while dirty opens confirmation dialog
    await user.click(screen.getByRole('button', { name: 'Editor' }))
    expect(
      await screen.findByRole('heading', { name: 'Discard unsaved changes?' }),
    ).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Cancel' }))

    const bioInput = screen.getByLabelText(/Developer bio/i)
    await user.type(bioInput, 'Distributed systems dev')

    await user.click(screen.getByRole('button', { name: 'Save profile' }))

    expect(
      await screen.findByText('Profile information updated and synced.'),
    ).toBeInTheDocument()
    expect(updateProfileSpy).toHaveBeenCalledWith({
      displayName: 'Alice Lead',
      bio: 'Distributed systems dev',
      avatarId: 'initials',
    })
    expect(useAuthStore.getState().user?.displayName).toBe('Alice Lead')

    // Reject unsupported file type cleanly (e.g. user picks "All Files" -> .svg)
    const fileInput = screen.getByLabelText('Select profile photo') as HTMLInputElement
    const invalidSvg = new File(['<svg></svg>'], 'bad.svg', { type: 'image/svg+xml' })
    const allFilesUser = userEvent.setup({ applyAccept: false })
    await allFilesUser.upload(fileInput, invalidSvg)
    expect(
      await screen.findByText(/valid JPG, JPEG, PNG, or WebP image/i),
    ).toBeInTheDocument()

    // Select valid PNG -> preview renders -> click Upload photo -> navbar circular avatar updates immediately
    const validPng = new File([new Uint8Array([0x89, 0x50, 0x4e, 0x47])], 'portrait.png', {
      type: 'image/png',
    })
    await user.upload(fileInput, validPng)
    expect(createObjSpy).toHaveBeenCalledWith(validPng)
    expect(await screen.findByText(/Previewing: portrait.png/i)).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: /Upload photo/i }))
    await waitFor(() => {
      expect(uploadPhotoSpy).toHaveBeenCalledWith(validPng)
      expect(useAuthStore.getState().user?.profilePhotoUrl).toBe(
        '/api/v1/profile-photos/675000000000000000000999',
      )
    })
    expect(revokeObjSpy).toHaveBeenCalledWith('blob:mock-avatar-preview')

    // Navbar account menu renders circular object-cover profile photo img immediately
    const accountBtn = screen.getByRole('button', { name: 'Account menu' })
    const navAvatarImg = within(accountBtn).getByRole('img', { name: /Alice Lead profile photo/i })
    expect(navAvatarImg).toHaveClass('rounded-full', 'object-cover')

    // Remove photo cleanly restores default initials avatar
    await user.click(screen.getByRole('button', { name: /Remove photo/i }))
    await waitFor(() => {
      expect(removePhotoSpy).toHaveBeenCalled()
      expect(useAuthStore.getState().user?.profilePhotoUrl).toBeNull()
    })
  })

  it('updates Editor preferences live preview, saves to backend, and updates Share dialog defaults', async () => {
    const user = userEvent.setup()
    const initial = makeBundle()

    vi.spyOn(settingsService, 'getSettings').mockResolvedValue(initial)
    const updateEditorSpy = vi
      .spyOn(settingsService, 'updateEditorPreferences')
      .mockImplementation(async (payload) => payload)
    const updateWsSpy = vi
      .spyOn(settingsService, 'updateWorkspaceDefaults')
      .mockImplementation(async (payload) => payload)

    renderSettingsRoute('/settings?tab=editor')

    const fontSelect = await screen.findByLabelText('Font size')
    await user.selectOptions(fontSelect, '16')
    await user.selectOptions(screen.getByLabelText('Tab size'), '4')
    await user.click(screen.getByRole('switch', { name: 'Show minimap' }))

    expect(
      screen.getByText(/16px • 4 spaces • wrap off • minimap off/i),
    ).toBeInTheDocument()

    await user.click(
      screen.getByRole('button', { name: 'Save editor preferences' }),
    )
    expect(
      await screen.findByText('Editor preferences saved and applied.'),
    ).toBeInTheDocument()
    expect(updateEditorSpy).toHaveBeenCalledWith(
      expect.objectContaining({
        fontSize: 16,
        tabSize: 4,
        minimapEnabled: false,
      }),
    )
    expect(useSettingsStore.getState().editor.fontSize).toBe(16)

    // Switch to Workspace defaults and change default invite role to VIEWER
    await user.click(screen.getByRole('button', { name: 'Workspace' }))
    await user.selectOptions(
      await screen.findByLabelText('Default invitation role'),
      'VIEWER',
    )
    await user.click(
      screen.getByRole('switch', {
        name: 'Auto-create starter file in new workspaces',
      }),
    )
    await user.click(screen.getByRole('button', { name: 'Save defaults' }))

    expect(
      await screen.findByText(
        'Workspace defaults saved for future workspaces.',
      ),
    ).toBeInTheDocument()
    expect(updateWsSpy).toHaveBeenCalledWith(
      expect.objectContaining({
        defaultRoleForInvites: 'VIEWER',
        defaultStarterFileEnabled: true,
      }),
    )
    expect(useSettingsStore.getState().workspace.defaultRoleForInvites).toBe(
      'VIEWER',
    )
  })

  it('pre-selects workspace default invite role inside ShareWorkspaceDialog', async () => {
    useSettingsStore.getState().setWorkspace({
      ...useSettingsStore.getState().workspace,
      defaultRoleForInvites: 'VIEWER',
    })

    const qc = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    })
    render(
      <QueryClientProvider client={qc}>
        <MemoryRouter>
          <ShareWorkspaceDialog
            open={true}
            workspaceId="ws-1"
            workspaceName="Platform Core"
            currentUserRole="OWNER"
            onClose={() => undefined}
          />
        </MemoryRouter>
      </QueryClientProvider>,
    )

    const roleSelect = screen.getByRole('combobox') as HTMLSelectElement
    expect(roleSelect.value).toBe('VIEWER')
  })

  it('switches Appearance Light/Dark themes immediately, saves, and triggers real-time WS invalidation', async () => {
    const user = userEvent.setup()
    const initial = makeBundle()
    const getSpy = vi
      .spyOn(settingsService, 'getSettings')
      .mockResolvedValue(initial)
    const appSpy = vi
      .spyOn(settingsService, 'updateAppearancePreferences')
      .mockImplementation(async (payload) => payload)
    const notifSpy = vi
      .spyOn(settingsService, 'updateNotificationPreferences')
      .mockImplementation(async (payload) => payload)

    const client = webSocketManager.getClient()
    const capturedListeners: Array<(env: WsEnvelope) => void> = []
    const origSubscribe = client.subscribeMessages.bind(client)
    vi.spyOn(client, 'subscribeMessages').mockImplementation((listener) => {
      capturedListeners.push(listener)
      return origSubscribe(listener)
    })

    renderSettingsRoute('/settings?tab=appearance')

    const lightRadio = await screen.findByRole('radio', { name: /Light/i })
    await user.click(lightRadio)
    expect(document.documentElement.dataset.theme).toBe('light')

    await user.click(screen.getByRole('button', { name: 'Save appearance' }))
    expect(
      await screen.findByText('Appearance settings saved and applied globally.'),
    ).toBeInTheDocument()
    expect(appSpy).toHaveBeenCalledWith(
      expect.objectContaining({ theme: 'light' }),
    )

    // Switch to Notifications and toggle invitation alert
    const categoriesNav = screen.getByRole('navigation', {
      name: 'Settings categories',
    })
    await user.click(
      within(categoriesNav).getByRole('button', { name: 'Notifications' }),
    )
    const masterSwitch = await screen.findByRole('switch', {
      name: 'In-app notification center',
    })
    await user.click(masterSwitch)
    expect(
      screen.getByRole('switch', { name: 'Workspace invitations & responses' }),
    ).toBeDisabled()
    await user.click(
      screen.getByRole('button', { name: 'Save notification preferences' }),
    )
    expect(notifSpy).toHaveBeenCalledWith(
      expect.objectContaining({ inAppNotificationsEnabled: false }),
    )

    // Simulate incoming WS USER_SETTINGS_UPDATED event
    const callCountBeforeWs = getSpy.mock.calls.length
    await act(async () => {
      for (const listener of capturedListeners) {
        listener({
          protocolVersion: 1,
          messageId: 'srv-settings-1',
          type: 'USER_SETTINGS_UPDATED',
          roomId: 'user-1',
          correlationId: null,
          timestamp: new Date().toISOString(),
          payload: { userId: 'user-1', category: 'editor' },
        })
      }
    })
    await waitFor(() => {
      expect(getSpy.mock.calls.length).toBeGreaterThan(callCountBeforeWs)
    })
  })

  it('handles Privacy toggles, password validation & change, and session revocation', async () => {
    const user = userEvent.setup()
    const initial = makeBundle()
    vi.spyOn(settingsService, 'getSettings').mockResolvedValue(initial)
    vi.spyOn(settingsService, 'updatePrivacyPreferences').mockImplementation(
      async (p) => p,
    )
    vi.spyOn(settingsService, 'listActiveSessions').mockResolvedValue({
      totalActive: 2,
      sessions: [
        {
          sessionId: 'sess-current',
          deviceSummary: 'Chrome on Windows',
          ipAddressMasked: '127.0.0.***',
          createdAt: '2026-12-10T10:00:00Z',
          lastUsedAt: '2026-12-12T10:00:00Z',
          expiresAt: '2026-12-20T10:00:00Z',
          current: true,
        },
        {
          sessionId: 'sess-other',
          deviceSummary: 'Firefox on Linux',
          ipAddressMasked: '10.0.1.***',
          createdAt: '2026-12-11T10:00:00Z',
          lastUsedAt: '2026-12-11T12:00:00Z',
          expiresAt: '2026-12-19T10:00:00Z',
          current: false,
        },
      ],
    })
    const changePwSpy = vi
      .spyOn(settingsService, 'changePassword')
      .mockResolvedValue({
        message: 'Password updated cleanly.',
        revokedOtherSessions: 1,
        session: {
          accessToken: 'jwt-token-rotated',
          tokenType: 'Bearer',
          expiresIn: 900,
          user: {
            id: 'user-1',
            username: 'dev_alice',
            email: 'alice@example.com',
            createdAt: '2026-12-01T10:00:00Z',
          },
        },
      })
    const revokeSpy = vi
      .spyOn(settingsService, 'revokeSession')
      .mockResolvedValue({
        revokedSessionId: 'sess-other',
        revokedTokenCount: 1,
      })

    renderSettingsRoute('/settings?tab=privacy')

    expect(await screen.findByText('Chrome on Windows')).toBeInTheDocument()
    expect(screen.getByText('Current session')).toBeInTheDocument()
    expect(screen.getByText('Firefox on Linux')).toBeInTheDocument()

    // Submit mismatched passwords first
    await user.type(screen.getByLabelText('Current password'), 'OldPass123!')
    await user.type(screen.getByLabelText('New password'), 'NewPass123!')
    await user.type(
      screen.getByLabelText('Confirm new password'),
      'Mismatch999!',
    )
    await user.click(screen.getByRole('button', { name: 'Update password' }))
    expect(await screen.findByText('Passwords do not match')).toBeInTheDocument()

    // Fix confirm password and submit
    const confirmInput = screen.getByLabelText('Confirm new password')
    await user.clear(confirmInput)
    await user.type(confirmInput, 'NewPass123!')
    await user.click(screen.getByRole('button', { name: 'Update password' }))

    expect(
      await screen.findByText('Password updated cleanly.'),
    ).toBeInTheDocument()
    expect(changePwSpy).toHaveBeenCalledTimes(1)
    expect(useAuthStore.getState().accessToken).toBe('jwt-token-rotated')

    // Revoke other session
    await user.click(screen.getByRole('button', { name: 'Revoke' }))
    await user.click(screen.getByRole('button', { name: 'Revoke session' }))
    expect(revokeSpy).toHaveBeenCalledWith('sess-other')
  })
})
