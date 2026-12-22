import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { AppRoutes } from '../routes/AppRoutes'
import { useAppStore } from '../store/appStore'
import { useAuthStore } from '../store/authStore'

function renderAt(initialEntry: string) {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[initialEntry]}>
        <AppRoutes />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

const SAMPLE_WORKSPACE = {
  id: '675000000000000000000003',
  name: 'Platform Repo',
  description: 'Backend + Frontend',
  ownerId: 'user-owner',
  currentUserRole: 'OWNER' as const,
  memberCount: 2,
  members: [
    {
      userId: 'user-owner',
      username: 'owner_dev',
      email: 'owner@example.com',
      role: 'OWNER' as const,
      joinedAt: '2026-12-01T12:00:00Z',
    },
    {
      userId: 'user-member',
      username: 'collab_dev',
      email: 'collab@example.com',
      role: 'MEMBER' as const,
      joinedAt: '2026-12-01T12:05:00Z',
    },
  ],
  createdAt: '2026-12-01T12:00:00Z',
  updatedAt: '2026-12-01T12:05:00Z',
}

describe('Phase 5 Workspace Frontend', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    useAppStore.setState({ isMobileSidebarOpen: false, activeModal: null })
    useAuthStore.getState().setSession(
      {
        id: 'user-owner',
        username: 'owner_dev',
        email: 'owner@example.com',
        createdAt: '2026-12-01T12:00:00Z',
      },
      'valid-jwt-token',
    )
  })

  it('renders workspace list on Dashboard with role, member count, and description', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation((input) => {
      const url = typeof input === 'string' ? input : input.toString()
      if (url.includes('/notifications')) {
        return Promise.resolve(jsonResponse({ success: true, data: { unreadCount: 0 } }))
      }
      if (url.includes('/activity/summary')) {
        return Promise.resolve(
          jsonResponse({
            success: true,
            data: {
              totalActivities: 2,
              activitiesToday: 1,
              activeWorkspaces: 1,
              collaboratorActivities: 1,
              categoryCounts: { WORKSPACE: 1, FILE: 1 },
              availableWorkspaces: [],
              availableActors: [],
            },
          }),
        )
      }
      if (url.includes('/activity')) {
        return Promise.resolve(
          jsonResponse({
            success: true,
            data: {
              activities: [
                {
                  id: 'act-1',
                  activityId: 'act-1',
                  workspaceId: '675000000000000000000001',
                  workspaceName: 'CRDT Sync Lab',
                  actorUserId: 'user-owner',
                  actorDisplayName: 'owner_dev',
                  actorAvatarInitials: 'OD',
                  eventType: 'FILE_CREATED',
                  category: 'FILE',
                  action: 'created',
                  description: 'owner_dev created file main.ts',
                  resourceType: 'FILE',
                  resourceId: 'file-1',
                  resourceName: 'main.ts',
                  previousResourceName: null,
                  targetUserId: null,
                  targetDisplayName: null,
                  metadata: {},
                  createdAt: '2026-12-01T12:00:00Z',
                  updatedAt: '2026-12-01T12:00:00Z',
                },
              ],
              page: 0,
              size: 5,
              totalElements: 1,
              totalPages: 1,
              hasNext: false,
            },
          }),
        )
      }
      return Promise.resolve(
        jsonResponse({
          success: true,
          message: 'Workspaces retrieved successfully',
          data: [
            {
              id: '675000000000000000000001',
              name: 'CRDT Sync Lab',
              description: 'Core synchronization engine',
              ownerId: 'user-owner',
              currentUserRole: 'OWNER',
              memberCount: 3,
              createdAt: '2026-12-01T10:00:00Z',
              updatedAt: '2026-12-01T12:00:00Z',
            },
          ],
          timestamp: '2026-12-01T12:00:00Z',
        }),
      )
    })

    renderAt('/dashboard')

    await screen.findAllByText('CRDT Sync Lab')
    const recentSection = screen.getByRole('heading', { name: 'Recent workspaces' }).closest('section')!
    expect(recentSection).toHaveTextContent('CRDT Sync Lab')
    expect(recentSection).toHaveTextContent('Core synchronization engine')
    expect(recentSection).toHaveTextContent('OWNER')
    expect(recentSection).toHaveTextContent('3 members')
    expect(recentSection).toHaveTextContent('1 workspace')
    expect(screen.getByRole('link', { name: /View all workspaces/i })).toHaveAttribute('href', '/workspaces')

    expect(screen.getByRole('heading', { name: 'Your Workspace Overview' })).toHaveClass('text-accent')
    expect(screen.getByText('Total Workspaces')).toBeInTheDocument()
    expect(screen.getByText('Owned Workspaces')).toBeInTheDocument()
    expect(screen.getByText('Shared Workspaces')).toBeInTheDocument()
    expect(screen.queryByText('Recent Activity')).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Join workspace/i })).not.toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'Recent workspaces' })).toHaveClass('text-lg', 'font-bold')
    expect(screen.getByRole('heading', { name: 'Recent activity' })).toHaveClass('text-lg', 'font-bold')

    expect(screen.getByRole('link', { name: /Open Workspace/i })).toHaveAttribute(
      'href',
      '/workspaces/675000000000000000000001/editor',
    )
    expect(screen.getByText('owner_dev created file main.ts')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /View all activity/i })).toHaveAttribute('href', '/activity')
    expect(screen.queryByText('Platform capabilities')).not.toBeInTheDocument()
  })

  it('caps recent workspaces at 4, prioritizes newest in Continue working, and distinguishes owned vs shared stats', async () => {
    const mockWorkspaces = [
      {
        id: 'ws-old-1',
        name: 'Older Owned Repo',
        description: 'Older 1',
        ownerId: 'user-owner',
        currentUserRole: 'OWNER',
        memberCount: 1,
        createdAt: '2026-11-01T10:00:00Z',
        updatedAt: '2026-11-10T10:00:00Z',
      },
      {
        id: 'ws-latest',
        name: 'Newest Shared Collab',
        description: 'Active shared project',
        ownerId: 'user-other',
        currentUserRole: 'MEMBER',
        memberCount: 4,
        createdAt: '2026-12-01T10:00:00Z',
        updatedAt: '2026-12-10T18:00:00Z',
      },
      {
        id: 'ws-mid-1',
        name: 'Mid Project Alpha',
        description: 'Alpha',
        ownerId: 'user-owner',
        currentUserRole: 'OWNER',
        memberCount: 2,
        createdAt: '2026-12-01T10:00:00Z',
        updatedAt: '2026-12-08T10:00:00Z',
      },
      {
        id: 'ws-mid-2',
        name: 'Mid Shared Beta',
        description: 'Beta',
        ownerId: 'user-other-2',
        currentUserRole: 'VIEWER',
        memberCount: 3,
        createdAt: '2026-12-01T10:00:00Z',
        updatedAt: '2026-12-07T10:00:00Z',
      },
      {
        id: 'ws-mid-3',
        name: 'Mid Owned Gamma',
        description: 'Gamma',
        ownerId: 'user-owner',
        currentUserRole: 'OWNER',
        memberCount: 1,
        createdAt: '2026-12-01T10:00:00Z',
        updatedAt: '2026-12-06T10:00:00Z',
      },
      {
        id: 'ws-oldest',
        name: 'Archived Archive Repo',
        description: 'Should not appear in top 4',
        ownerId: 'user-owner',
        currentUserRole: 'OWNER',
        memberCount: 1,
        createdAt: '2026-10-01T10:00:00Z',
        updatedAt: '2026-10-02T10:00:00Z',
      },
    ]

    vi.spyOn(globalThis, 'fetch').mockImplementation((input) => {
      const url = typeof input === 'string' ? input : input.toString()
      if (url.includes('/notifications')) {
        return Promise.resolve(jsonResponse({ success: true, data: { unreadCount: 0 } }))
      }
      if (url.includes('/activity/summary')) {
        return Promise.resolve(
          jsonResponse(
            {
              success: false,
              status: 503,
              error: 'Unavailable',
              message: 'Stats unavailable',
            },
            503,
          ),
        )
      }
      if (url.includes('/activity')) {
        return Promise.resolve(
          jsonResponse({
            success: true,
            data: { activities: [], page: 0, size: 5, totalElements: 0, totalPages: 0, hasNext: false },
          }),
        )
      }
      return Promise.resolve(
        jsonResponse({
          success: true,
          message: 'Workspaces retrieved successfully',
          data: mockWorkspaces,
        }),
      )
    })

    renderAt('/dashboard')

    const continueSection = (await screen.findByText('Continue working')).closest('section')!
    expect(continueSection).toHaveTextContent('Newest Shared Collab')
    expect(continueSection).toHaveTextContent('4 members')

    const overviewSection = screen.getByRole('heading', { name: 'Your Workspace Overview' }).closest('section')!
    expect(overviewSection).toHaveTextContent('Total Workspaces6')
    expect(overviewSection).toHaveTextContent('Owned Workspaces4')
    expect(overviewSection).toHaveTextContent('Shared Workspaces2')
    expect(overviewSection).not.toHaveTextContent('Recent Activity')

    const recentSection = screen.getByRole('heading', { name: 'Recent workspaces' }).closest('section')!
    expect(recentSection).toHaveTextContent('6 workspaces')
    expect(recentSection).toHaveTextContent('Newest Shared Collab')
    expect(recentSection).toHaveTextContent('Mid Project Alpha')
    expect(recentSection).toHaveTextContent('Mid Shared Beta')
    expect(recentSection).toHaveTextContent('Mid Owned Gamma')
    expect(recentSection).not.toHaveTextContent('Older Owned Repo')
    expect(recentSection).not.toHaveTextContent('Archived Archive Repo')
  })

  it('renders clean empty state when user has no workspaces', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation((input) => {
      const url = typeof input === 'string' ? input : input.toString()
      if (url.includes('/notifications')) {
        return Promise.resolve(jsonResponse({ success: true, data: { unreadCount: 0 } }))
      }
      if (url.includes('/activity/summary')) {
        return Promise.resolve(
          jsonResponse({
            success: true,
            data: {
              totalActivities: 0,
              activitiesToday: 0,
              activeWorkspaces: 0,
              collaboratorActivities: 0,
              categoryCounts: {},
              availableWorkspaces: [],
              availableActors: [],
            },
          }),
        )
      }
      if (url.includes('/activity')) {
        return Promise.resolve(
          jsonResponse({
            success: true,
            data: { activities: [], page: 0, size: 5, totalElements: 0, totalPages: 0, hasNext: false },
          }),
        )
      }
      return Promise.resolve(
        jsonResponse({
          success: true,
          message: 'Workspaces retrieved successfully',
          data: [],
          timestamp: '2026-12-01T12:00:00Z',
        }),
      )
    })

    renderAt('/dashboard')
    expect(await screen.findByText('No workspaces yet')).toBeInTheDocument()
    expect(screen.getByText('No recent workspace yet')).toBeInTheDocument()
    expect(screen.getByText('No recent activity yet')).toBeInTheDocument()
  })

  it('renders error state with Retry action on API failure', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation((input) => {
      const url = typeof input === 'string' ? input : input.toString()
      if (url.includes('/notifications')) {
        return Promise.resolve(jsonResponse({ success: true, data: { unreadCount: 0 } }))
      }
      if (url.includes('/activity/summary')) {
        return Promise.resolve(
          jsonResponse({
            success: true,
            data: {
              totalActivities: 0,
              activitiesToday: 0,
              activeWorkspaces: 0,
              collaboratorActivities: 0,
              categoryCounts: {},
              availableWorkspaces: [],
              availableActors: [],
            },
          }),
        )
      }
      if (url.includes('/activity')) {
        return Promise.resolve(
          jsonResponse({
            success: true,
            data: { activities: [], page: 0, size: 5, totalElements: 0, totalPages: 0, hasNext: false },
          }),
        )
      }
      return Promise.resolve(
        jsonResponse(
          {
            success: false,
            status: 500,
            error: 'Internal Server Error',
            message: 'Database unreachable',
          },
          500,
        ),
      )
    })

    renderAt('/dashboard')
    expect(await screen.findByText('Database unreachable')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument()
  })

  it('validates Create Workspace modal and navigates to created workspace details', async () => {
    const user = userEvent.setup()
    const createdWorkspace = {
      id: '675000000000000000000002',
      name: 'Realtime Collab',
      description: 'New workspace',
      ownerId: 'user-owner',
      currentUserRole: 'OWNER',
      memberCount: 1,
      members: [
        {
          userId: 'user-owner',
          username: 'owner_dev',
          email: 'owner@example.com',
          role: 'OWNER',
          joinedAt: '2026-12-01T12:00:00Z',
        },
      ],
      createdAt: '2026-12-01T12:00:00Z',
      updatedAt: '2026-12-01T12:00:00Z',
    }

    vi.spyOn(globalThis, 'fetch').mockImplementation((input, init) => {
      const url = typeof input === 'string' ? input : input.toString()
      const method = init?.method ?? 'GET'
      if (url.includes('/notifications')) {
        return Promise.resolve(jsonResponse({ success: true, data: { unreadCount: 0 } }))
      }
      if (url.includes('/invitations')) {
        return Promise.resolve(jsonResponse({ success: true, data: [] }))
      }
      if (url.endsWith('/workspaces') && method === 'GET') {
        return Promise.resolve(
          jsonResponse({ success: true, message: 'OK', data: [] }),
        )
      }
      if (url.endsWith('/workspaces') && method === 'POST') {
        return Promise.resolve(
          jsonResponse(
            { success: true, message: 'Created', data: createdWorkspace },
            201,
          ),
        )
      }
      if (url.includes(createdWorkspace.id)) {
        return Promise.resolve(
          jsonResponse({ success: true, message: 'OK', data: createdWorkspace }),
        )
      }
      return Promise.resolve(jsonResponse({ success: true, data: null }))
    })

    renderAt('/dashboard')

    const createButtons = await screen.findAllByRole('button', {
      name: 'Create workspace',
    })
    await user.click(createButtons[0])

    const submitButtons = screen.getAllByRole('button', {
      name: 'Create workspace',
    })
    await user.click(submitButtons[submitButtons.length - 1])

    expect(
      await screen.findByText('Workspace name is required'),
    ).toBeInTheDocument()

    await user.type(screen.getByLabelText('Workspace name'), 'Realtime Collab')
    await user.type(screen.getByLabelText(/Description/), 'New workspace')
    await user.click(submitButtons[submitButtons.length - 1])

    expect(
      await screen.findByRole('heading', { name: 'Realtime Collab' }),
    ).toBeInTheDocument()
    expect(screen.getByText('@owner_dev')).toBeInTheDocument()
  })

  it('renders owner controls on Workspace Details', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation((input) => {
      const url = typeof input === 'string' ? input : input.toString()
      if (url.includes('/notifications')) {
        return Promise.resolve(jsonResponse({ success: true, data: { unreadCount: 0 } }))
      }
      if (url.includes('/invitations')) {
        return Promise.resolve(jsonResponse({ success: true, data: [] }))
      }
      return Promise.resolve(
        jsonResponse({ success: true, message: 'OK', data: SAMPLE_WORKSPACE }),
      )
    })

    renderAt(`/workspaces/${SAMPLE_WORKSPACE.id}`)

    expect(
      await screen.findByRole('heading', { name: 'Platform Repo' }),
    ).toBeInTheDocument()
    expect(
      screen.getByLabelText('Add existing registered user by email'),
    ).toBeInTheDocument()
    expect(screen.getByLabelText('Role for collab_dev')).toBeInTheDocument()
    expect(
      screen.getByRole('button', { name: 'Remove collab_dev' }),
    ).toBeInTheDocument()
    expect(
      screen.getByRole('button', { name: 'Delete workspace' }),
    ).toBeInTheDocument()
  })

  it('renders read-only member controls and Leave action for standard MEMBER', async () => {
    useAuthStore.getState().setSession(
      {
        id: 'user-member',
        username: 'collab_dev',
        email: 'collab@example.com',
        createdAt: '2026-12-01T12:00:00Z',
      },
      'member-jwt',
    )

    vi.spyOn(globalThis, 'fetch').mockImplementation((input) => {
      const url = typeof input === 'string' ? input : input.toString()
      if (url.includes('/notifications')) {
        return Promise.resolve(jsonResponse({ success: true, data: { unreadCount: 0 } }))
      }
      return Promise.resolve(
        jsonResponse({
          success: true,
          message: 'OK',
          data: { ...SAMPLE_WORKSPACE, currentUserRole: 'MEMBER' },
        }),
      )
    })

    renderAt(`/workspaces/${SAMPLE_WORKSPACE.id}`)

    expect(
      await screen.findByRole('button', { name: 'Leave workspace' }),
    ).toBeInTheDocument()
    expect(
      screen.queryByLabelText('Add existing registered user by email'),
    ).not.toBeInTheDocument()
    expect(
      screen.queryByRole('button', { name: 'Delete workspace' }),
    ).not.toBeInTheDocument()
    expect(screen.getByText('@owner_dev')).toBeInTheDocument()
    expect(screen.getByText('@collab_dev')).toBeInTheDocument()
  })
})
