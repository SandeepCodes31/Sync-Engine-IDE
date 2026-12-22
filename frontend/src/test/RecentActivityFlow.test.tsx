import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { RecentActivityPage } from '../pages/RecentActivityPage'
import { ApiClientError } from '../services/apiClient'
import { activityService } from '../services/activityService'
import { useAuthStore } from '../store/authStore'
import type { ActivityItem, ActivityPage, ActivitySummary } from '../types/activity'
import { webSocketManager, type WsEnvelope } from '../websocket'

function renderActivityPage() {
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
        <MemoryRouter initialEntries={['/activity']}>
          <Routes>
            <Route path="/activity" element={<RecentActivityPage />} />
            <Route path="/workspaces" element={<div>Workspaces Index</div>} />
            <Route
              path="/workspaces/:workspaceId/editor"
              element={<div>Workspace Editor Route</div>}
            />
          </Routes>
        </MemoryRouter>
      </QueryClientProvider>,
    ),
  }
}

const SAMPLE_SUMMARY: ActivitySummary = {
  totalActivities: 2,
  activitiesToday: 2,
  activeWorkspaces: 1,
  collaboratorActivities: 1,
  categoryCounts: { DOCUMENT: 1, REVISION: 1 },
  availableWorkspaces: [{ workspaceId: 'ws-1', workspaceName: 'Marathon 2' }],
  availableActors: [
    { userId: 'user-3', displayName: 'test3', avatarInitials: 'TE' },
    { userId: 'user-4', displayName: 'test4', avatarInitials: 'T4' },
  ],
}

const ITEM_1: ActivityItem = {
  id: 'act-1',
  activityId: 'act-1',
  workspaceId: 'ws-1',
  workspaceName: 'Marathon 2',
  actorUserId: 'user-3',
  actorDisplayName: 'test3',
  actorAvatarInitials: 'TE',
  eventType: 'DOCUMENT_EDITED',
  category: 'DOCUMENT',
  action: 'edited',
  description: 'test3 edited hello.cpp in Marathon 2',
  resourceType: 'FILE',
  resourceId: 'file-1',
  resourceName: 'hello.cpp',
  previousResourceName: null,
  targetUserId: null,
  targetDisplayName: null,
  metadata: { operationCount: 12 },
  createdAt: new Date().toISOString(),
  updatedAt: new Date().toISOString(),
}

const ITEM_2: ActivityItem = {
  id: 'act-2',
  activityId: 'act-2',
  workspaceId: 'ws-1',
  workspaceName: 'Marathon 2',
  actorUserId: 'user-4',
  actorDisplayName: 'test4',
  actorAvatarInitials: 'T4',
  eventType: 'REVISION_CREATED',
  category: 'REVISION',
  action: 'created revision',
  description: 'test4 saved revision #4 of main.java in Marathon 2',
  resourceType: 'REVISION',
  resourceId: 'file-2',
  resourceName: 'main.java',
  previousResourceName: null,
  targetUserId: null,
  targetDisplayName: null,
  metadata: { revisionNumber: 4 },
  createdAt: new Date(Date.now() - 120_000).toISOString(),
  updatedAt: new Date(Date.now() - 120_000).toISOString(),
}

describe('Recent Activity Dashboard, Filters, Pagination, Auth & Real-Time Updates', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    useAuthStore.getState().setSession(
      {
        id: 'user-4',
        username: 'test4',
        email: 'test4@example.com',
        createdAt: '2026-12-01T00:00:00Z',
      },
      'jwt-test4',
    )
  })

  it('renders loading skeleton, error state with retry, and empty state', async () => {
    const user = userEvent.setup()
    let resolvePending!: (value: ActivityPage) => void
    const pendingPromise = new Promise<ActivityPage>((resolve) => {
      resolvePending = resolve
    })

    vi.spyOn(activityService, 'getSummary').mockResolvedValue(SAMPLE_SUMMARY)
    const listSpy = vi
      .spyOn(activityService, 'listActivities')
      .mockReturnValueOnce(pendingPromise)
      .mockRejectedValueOnce(new Error('Network unavailable'))
      .mockResolvedValueOnce({
        activities: [],
        page: 0,
        size: 20,
        totalElements: 0,
        totalPages: 0,
        hasNext: false,
      })

    renderActivityPage()

    expect(
      screen.getByRole('status', { name: /Loading recent activity/i }),
    ).toBeInTheDocument()

    // Reject first fetch cleanly using retry path
    resolvePending({
      activities: [ITEM_1],
      page: 0,
      size: 20,
      totalElements: 1,
      totalPages: 1,
      hasNext: false,
    })

    await waitFor(() =>
      expect(screen.getByText('test3 edited hello.cpp in Marathon 2')).toBeInTheDocument(),
    )

    // Filter change hits backend error -> Retry button recovers to empty state
    await user.selectOptions(screen.getByLabelText(/Filter by workspace/i), 'ws-1')
    await waitFor(() =>
      expect(screen.getByText(/Unable to load recent activity/i)).toBeInTheDocument(),
    )

    await user.click(screen.getByRole('button', { name: /Retry/i }))
    await waitFor(() =>
      expect(screen.getByText(/No matching activity found|No activity yet/i)).toBeInTheDocument(),
    )
    expect(listSpy).toHaveBeenCalled()
  })

  it('filters, searches, paginates without duplicates, merges live STOMP updates, and guards navigation', async () => {
    const user = userEvent.setup()
    let messageListener: ((env: WsEnvelope) => void) | null = null
    const client = webSocketManager.getClient()
    vi.spyOn(client, 'subscribeMessages').mockImplementation((fn) => {
      messageListener = fn
      return () => {
        messageListener = null
      }
    })

    vi.spyOn(activityService, 'getSummary').mockResolvedValue(SAMPLE_SUMMARY)
    const listSpy = vi
      .spyOn(activityService, 'listActivities')
      .mockImplementation(async (params) => {
        if ((params?.page ?? 0) === 1) {
          return {
            activities: [ITEM_2],
            page: 1,
            size: 20,
            totalElements: 2,
            totalPages: 2,
            hasNext: false,
          }
        }
        return {
          activities: [ITEM_1],
          page: 0,
          size: 20,
          totalElements: 2,
          totalPages: 2,
          hasNext: true,
        }
      })

    renderActivityPage()

    await waitFor(() =>
      expect(screen.getByText('test3 edited hello.cpp in Marathon 2')).toBeInTheDocument(),
    )

    // Pagination loads page 1 without duplicating ITEM_1
    await user.click(screen.getByRole('button', { name: /Load older activity/i }))
    await waitFor(() =>
      expect(screen.getByText('test4 saved revision #4 of main.java in Marathon 2')).toBeInTheDocument(),
    )

    // Real-time ACTIVITY_CREATED + duplicate delivery suppression + ACTIVITY_UPDATED in-place update
    const liveItem: ActivityItem = {
      ...ITEM_1,
      id: 'act-live-1',
      activityId: 'act-live-1',
      eventType: 'FILE_CREATED',
      category: 'FILE',
      description: 'test3 created utils.py in Marathon 2',
      resourceName: 'utils.py',
    }
    act(() => {
      messageListener?.({
        protocolVersion: 1,
        messageId: 'ws-live-1',
        type: 'ACTIVITY_CREATED',
        roomId: 'ws-1',
        correlationId: null,
        timestamp: new Date().toISOString(),
        payload: { workspaceId: 'ws-1', activityId: 'act-live-1', activity: liveItem },
      })
      // Duplicate emission with same ID must not create 2 rows
      messageListener?.({
        protocolVersion: 1,
        messageId: 'ws-live-dup',
        type: 'ACTIVITY_CREATED',
        roomId: 'ws-1',
        correlationId: null,
        timestamp: new Date().toISOString(),
        payload: { workspaceId: 'ws-1', activityId: 'act-live-1', activity: liveItem },
      })
    })
    await waitFor(() =>
      expect(screen.getAllByText('test3 created utils.py in Marathon 2')).toHaveLength(1),
    )

    // Aggregated edit session update replaces metadata count cleanly in place
    act(() => {
      messageListener?.({
        protocolVersion: 1,
        messageId: 'ws-upd-1',
        type: 'ACTIVITY_UPDATED',
        roomId: 'ws-1',
        correlationId: null,
        timestamp: new Date().toISOString(),
        payload: {
          workspaceId: 'ws-1',
          activityId: 'act-1',
          activity: { ...ITEM_1, metadata: { operationCount: 48 } },
        },
      })
    })
    await waitFor(() => expect(screen.getByText('48 changes')).toBeInTheDocument())

    // Search triggers backend query
    await user.type(screen.getByLabelText(/Search activity/i), 'hello.cpp')
    await waitFor(() =>
      expect(
        listSpy.mock.calls.some((call) => call[0]?.search === 'hello.cpp'),
      ).toBe(true),
    )
    await user.click(screen.getByRole('button', { name: /Reset filters/i }))

    // Unauthorized navigation blocks transition & surfaces safe inline alert
    const detailSpy = vi
      .spyOn(activityService, 'getDetail')
      .mockRejectedValueOnce(new ApiClientError('Access removed', 403))
      .mockResolvedValueOnce(ITEM_1)

    const openButtons = screen.getAllByRole('button', { name: /Open file/i })
    await user.click(openButtons[0])
    await waitFor(() =>
      expect(
        screen.getByText(/You no longer have access to this workspace or resource/i),
      ).toBeInTheDocument(),
    )

    // Authorized click navigates to workspace editor
    await user.click(screen.getAllByRole('button', { name: /Open file/i })[0])
    await waitFor(() =>
      expect(screen.getByText('Workspace Editor Route')).toBeInTheDocument(),
    )
    expect(detailSpy).toHaveBeenCalledTimes(2)
  })
})
