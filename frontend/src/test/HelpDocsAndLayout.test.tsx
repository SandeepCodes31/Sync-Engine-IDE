import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { WebSocketDiagnosticsCard } from '../components/websocket/WebSocketDiagnosticsCard'
import { AppRoutes } from '../routes/AppRoutes'
import { WorkspaceDetailsPage } from '../pages/WorkspaceDetailsPage'
import { settingsService } from '../services/settingsService'
import { sharingService } from '../services/sharingService'
import { workspaceService } from '../services/workspaceService'
import { useAppStore } from '../store/appStore'
import { useAuthStore } from '../store/authStore'
import { webSocketManager } from '../websocket'

function renderRoutes(initialEntry = '/docs') {
  const queryClient = new QueryClient({
    defaultOptions: {
      queries: { retry: false },
      mutations: { retry: false },
    },
  })
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[initialEntry]}>
        <AppRoutes />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

describe('Help & Docs, Fixed Sidebar, Leave Workspace & WebSocket Diagnostics UI', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    useAppStore.setState({ isMobileSidebarOpen: false, activeModal: null })
    useAuthStore.getState().setSession(
      {
        id: 'user-docs-1',
        username: 'test5',
        email: 'test5@example.com',
        createdAt: '2026-12-01T10:00:00Z',
        profilePhotoUrl: '/api/v1/profile-photos/675000000000000000000123',
      },
      'jwt-test-5',
    )
    vi.spyOn(sharingService, 'getUnreadCount').mockResolvedValue({ unreadCount: 0 })
    vi.spyOn(settingsService, 'getSettings').mockResolvedValue({
      profile: {
        id: 'user-docs-1',
        username: 'test5',
        displayName: 'test5',
        email: 'test5@example.com',
        bio: '',
        avatarId: 'initials',
        profilePhotoUrl: '/api/v1/profile-photos/675000000000000000000123',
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
    })
  })

  it('renders full Help & Docs landing page, supports search & topic navigation, and upgrades Sidebar layout/headings', async () => {
    const user = userEvent.setup()
    renderRoutes('/docs')

    // Help & Docs heading and all 6 documentation categories
    expect(await screen.findByRole('heading', { name: 'Help & Docs' })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: /A\. Getting Started/i })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: /B\. Workspace Management/i })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: /C\. Collaborative Development/i })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: /D\. Real-Time Communication/i })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: /E\. Account & Profile/i })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: /F\. Troubleshooting & FAQ/i })).toBeInTheDocument()

    // Sidebar is sticky/fixed on desktop with pinned Sign out, prominent Platform/System headings, and no Soon badge on Help & Docs
    const sidebar = screen.getByRole('complementary', { name: 'Workspace sidebar' })
    expect(sidebar).toHaveClass('lg:sticky', 'lg:top-0', 'lg:h-dvh')
    expect(within(sidebar).getByText('Platform')).toHaveClass('text-xs', 'font-bold')
    expect(within(sidebar).getByText('System')).toHaveClass('text-xs', 'font-bold')
    const docsNavLink = within(sidebar).getByRole('link', { name: 'Help & Docs' })
    expect(docsNavLink).not.toHaveTextContent('Soon')

    // Navbar displays user's circular profile photo alongside username
    const accountMenuBtn = screen.getByRole('button', { name: 'Account menu' })
    expect(within(accountMenuBtn).getByText('test5')).toBeInTheDocument()
    expect(within(accountMenuBtn).getByRole('img', { name: /test5 profile photo/i })).toHaveClass(
      'rounded-full',
      'object-cover',
    )

    // Search documentation dynamically and handle empty state
    const docSearch = screen.getByLabelText('Search documentation')
    await user.type(docSearch, 'nonexistent_xyz_topic')
    expect(
      await screen.findByText(/No documentation topics matched/i),
    ).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: 'Reset filters' }))
    await user.type(docSearch, 'WebSocket')

    await user.click(screen.getByRole('link', { name: /WebSocket, STOMP Messaging/i }))
    expect(
      await screen.findByRole('heading', {
        name: 'WebSocket, STOMP Messaging & Protocol Diagnostics',
      }),
    ).toBeInTheDocument()
    expect(screen.getByText('Authenticated STOMP Transport')).toBeInTheDocument()

    // Back to Help & Docs link returns to overview
    await user.click(screen.getByRole('link', { name: /Back to Help & Docs/i }))
    expect(await screen.findByRole('heading', { name: /A\. Getting Started/i })).toBeInTheDocument()
  })

  it('styles Leave workspace button with subtle light-red danger styling and aligns WebSocket diagnostics in a compact row', async () => {
    const user = userEvent.setup()
    vi.spyOn(workspaceService, 'getWorkspace').mockResolvedValue({
      id: 'ws-danger-1',
      name: 'Alpha Room',
      description: 'Test workspace',
      ownerId: 'owner-99',
      currentUserRole: 'MEMBER',
      memberCount: 2,
      members: [
        {
          userId: 'owner-99',
          username: 'owner_u',
          email: 'owner@example.com',
          role: 'OWNER',
          joinedAt: '2026-12-01T00:00:00Z',
        },
        {
          userId: 'user-docs-1',
          username: 'test5',
          email: 'test5@example.com',
          role: 'MEMBER',
          joinedAt: '2026-12-02T00:00:00Z',
        },
      ],
      createdAt: '2026-12-01T00:00:00Z',
      updatedAt: '2026-12-02T00:00:00Z',
    })

    const queryClient = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    })
    render(
      <QueryClientProvider client={queryClient}>
        <MemoryRouter initialEntries={['/workspaces/ws-danger-1']}>
          <Routes>
            <Route path="/workspaces/:workspaceId" element={<WorkspaceDetailsPage />} />
          </Routes>
        </MemoryRouter>
      </QueryClientProvider>,
    )

    const leaveBtn = await screen.findByRole('button', { name: 'Leave workspace' })
    expect(leaveBtn).toHaveClass('text-red-400', 'bg-red-500/10')

    await user.click(screen.getByRole('button', { name: 'Open Console' }))
    expect(await screen.findByText(/Reconnect attempts:/i)).toBeInTheDocument()

    const diagRow = screen.getByText(/Connection ID:/i).closest('div')?.parentElement
    expect(diagRow).toHaveClass('md:flex-row', 'md:flex-nowrap')

    // Direct WebSocketDiagnosticsCard snapshot verification with populated connectionId
    const client = webSocketManager.getClient()
    vi.spyOn(client, 'getSnapshot').mockReturnValue({
      connectionState: 'CONNECTED',
      connectionId: 'f21b1696-0fe5-417a-b375-3d7e93150253',
      userId: 'user-docs-1',
      username: 'test5',
      joinedRooms: [],
      intendedRooms: [],
      lastError: null,
      reconnectAttempt: 0,
      lastHeartbeatAt: '2026-12-22T00:36:35Z',
    })

    render(
      <MemoryRouter>
        <WebSocketDiagnosticsCard defaultRoomId="ws-danger-1" />
      </MemoryRouter>,
    )
    const openBtns = screen.getAllByRole('button', { name: 'Open Console' })
    await user.click(openBtns[openBtns.length - 1])
    await waitFor(() => {
      expect(screen.getByText('f21b1696-0fe5-417a-b375-3d7e93150253')).toBeInTheDocument()
    })
  })
})
