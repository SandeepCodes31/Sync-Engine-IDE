import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { ToastContainer } from 'react-toastify'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { NotificationCenter } from '../components/notifications/NotificationCenter'
import { dismissToast } from '../utils/toast'
import { ShareWorkspaceDialog } from '../components/workspace/ShareWorkspaceDialog'
import { useRealtimeSharingSync } from '../hooks/useSharing'
import { SharedWithMePage } from '../pages/SharedWithMePage'
import { WorkspaceEditorPage } from '../pages/WorkspaceEditorPage'
import { fileService } from '../services/fileService'
import { executionService } from '../services/executionService'
import { sharingService } from '../services/sharingService'
import { workspaceService } from '../services/workspaceService'
import { useAuthStore } from '../store/authStore'
import type { NotificationPage, SharedWorkspacesOverview, WorkspaceInvitation } from '../types/sharing'
import { webSocketManager, type WsEnvelope } from '../websocket'

function RealtimeHarness() {
  useRealtimeSharingSync()
  return null
}

function renderWithQuery(ui: React.ReactNode, initialEntries = ['/shared']) {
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
        <MemoryRouter initialEntries={initialEntries}>{ui}</MemoryRouter>
        <ToastContainer position="top-right" autoClose={10000} theme="dark" />
      </QueryClientProvider>,
    ),
  }
}

describe('Shared With Me, Invitations, Sharing Dialog & Notification Center', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    dismissToast()
    useAuthStore.getState().setSession(
      {
        id: 'user-b',
        username: 'test4',
        email: 'test4@example.com',
        createdAt: '2026-12-01T00:00:00Z',
      },
      'jwt-user-b',
    )
  })

  afterEach(() => {
    dismissToast()
  })

  it('loads real shared workspaces & pending invitations, accepts invite, and updates in real time on WS events', async () => {
    const initialOverview: SharedWorkspacesOverview = {
      workspaces: [],
      summary: {
        totalShared: 0,
        recentlySharedCount: 0,
        pendingInvitationsCount: 1,
        editableCount: 0,
        viewerCount: 0,
      },
    }
    const postAcceptOverview: SharedWorkspacesOverview = {
      workspaces: [
        {
          id: 'ws-marathon',
          name: 'Marathon 2',
          description: 'Shared CRDT project',
          ownerId: 'user-a',
          ownerUsername: 'test3',
          ownerInitials: 'TE',
          currentUserRole: 'MEMBER',
          memberCount: 2,
          fileCount: 3,
          languages: ['java'],
          sharedAt: '2026-12-12T05:00:00Z',
          createdAt: '2026-12-10T00:00:00Z',
          updatedAt: '2026-12-12T05:00:00Z',
        },
      ],
      summary: {
        totalShared: 1,
        recentlySharedCount: 1,
        pendingInvitationsCount: 0,
        editableCount: 1,
        viewerCount: 0,
      },
    }

    const pendingInvite: WorkspaceInvitation = {
      id: 'inv-1',
      workspaceId: 'ws-marathon',
      workspaceName: 'Marathon 2',
      inviterUserId: 'user-a',
      inviterUsername: 'test3',
      inviteeUserId: 'user-b',
      inviteeUsername: 'test4',
      role: 'MEMBER',
      status: 'PENDING',
      createdAt: '2026-12-12T04:50:00Z',
      expiresAt: '2026-12-26T04:50:00Z',
      respondedAt: null,
    }

    const listSharedSpy = vi
      .spyOn(workspaceService, 'listSharedWorkspaces')
      .mockResolvedValueOnce(initialOverview)
      .mockResolvedValue(postAcceptOverview)
    let invitesState: WorkspaceInvitation[] = [pendingInvite]
    vi.spyOn(sharingService, 'listMyInvitations').mockImplementation(
      async () => invitesState,
    )
    const acceptSpy = vi
      .spyOn(sharingService, 'acceptInvitation')
      .mockImplementation(async () => {
        invitesState = []
        return { ...pendingInvite, status: 'ACCEPTED' }
      })

    renderWithQuery(
      <>
        <RealtimeHarness />
        <Routes>
          <Route path="/shared" element={<SharedWithMePage />} />
          <Route path="/workspaces/:workspaceId/editor" element={<div>Editor Route</div>} />
        </Routes>
      </>,
    )

    expect(await screen.findByText('Pending Invitations')).toBeInTheDocument()
    expect(screen.getByText('Marathon 2')).toBeInTheDocument()
    expect(screen.getByText('No workspaces shared with you yet')).toBeInTheDocument()

    // Accept invitation -> updates Shared with me list immediately without page reload
    const user = userEvent.setup()
    await user.click(screen.getByRole('button', { name: /accept/i }))
    expect(acceptSpy).toHaveBeenCalledWith('inv-1')

    await waitFor(() => {
      expect(screen.getByText('Owner: @test3')).toBeInTheDocument()
      expect(screen.getByText('EDITOR (MEMBER)')).toBeInTheDocument()
    })

    // Simulate incoming real-time WORKSPACE_SHARED event over STOMP WebSocket client
    const countBefore = listSharedSpy.mock.calls.length
    const client = webSocketManager.getClient() as unknown as {
      hub: { emitEnvelope: (env: WsEnvelope) => void }
    }
    act(() => {
      client.hub.emitEnvelope({
        protocolVersion: 1,
        messageId: 'srv-share-rt-1',
        type: 'WORKSPACE_SHARED',
        roomId: 'ws-marathon',
        correlationId: null,
        timestamp: new Date().toISOString(),
        payload: { workspaceId: 'ws-marathon', workspaceName: 'Marathon 2' },
      })
    })

    await waitFor(() => {
      expect(listSharedSpy.mock.calls.length).toBeGreaterThan(countBefore)
    })
  })

  it('renders ShareWorkspaceDialog with user search, role selector, and shares directly with chosen role', async () => {
    vi.spyOn(sharingService, 'searchUsers').mockResolvedValue([
      {
        id: 'user-b',
        username: 'test4',
        maskedEmail: 'te***@example.com',
        avatarInitials: 'TE',
        alreadyMember: false,
        pendingInvitation: false,
      },
    ])
    const addMemberSpy = vi
      .spyOn(workspaceService, 'addMember')
      .mockResolvedValue({
        userId: 'user-b',
        username: 'test4',
        email: 'test4@example.com',
        role: 'VIEWER',
        joinedAt: '2026-12-12T05:00:00Z',
      })

    renderWithQuery(
      <ShareWorkspaceDialog
        open
        workspaceId="ws-1"
        workspaceName="Marathon 2"
        currentUserRole="OWNER"
        onClose={() => {}}
      />,
    )

    const user = userEvent.setup()
    await user.type(
      screen.getByPlaceholderText(/search username or email/i),
      'test4',
    )
    expect(await screen.findByText('@test4')).toBeInTheDocument()

    await user.type(
      screen.getByLabelText(/collaborator email address/i),
      'test4@example.com',
    )
    await user.selectOptions(screen.getByLabelText(/access role/i), 'VIEWER')
    await user.click(screen.getByRole('button', { name: /share workspace/i }))

    await waitFor(() => {
      expect(addMemberSpy).toHaveBeenCalledWith('ws-1', {
        email: 'test4@example.com',
        role: 'VIEWER',
      })
      expect(
        screen.getByText(/shared "Marathon 2" with @test4 as VIEWER/i),
      ).toBeInTheDocument()
    })
  })

  it('displays persistent notifications with unread badge and marks notification read on click', async () => {
    const pageData: NotificationPage = {
      items: [
        {
          id: 'n-1',
          type: 'WORKSPACE_SHARED',
          title: 'Workspace shared with you',
          message: '@test3 shared "Marathon 2" with you as VIEWER',
          workspaceId: 'ws-marathon',
          workspaceName: 'Marathon 2',
          invitationId: null,
          actorUserId: 'user-a',
          actorUsername: 'test3',
          role: 'VIEWER',
          read: false,
          readAt: null,
          createdAt: new Date().toISOString(),
        },
      ],
      unreadCount: 1,
      total: 1,
      page: 0,
      size: 20,
      hasNext: false,
    }

    vi.spyOn(sharingService, 'getUnreadCount').mockResolvedValue({ unreadCount: 1 })
    vi.spyOn(sharingService, 'listNotifications').mockResolvedValue(pageData)
    const markReadSpy = vi
      .spyOn(sharingService, 'markNotificationRead')
      .mockResolvedValue({ ...pageData.items[0], read: true })

    renderWithQuery(
      <Routes>
        <Route path="/shared" element={<NotificationCenter />} />
        <Route path="/workspaces/:workspaceId" element={<div>Workspace Detail Target</div>} />
      </Routes>,
    )

    const bell = await screen.findByRole('button', { name: /notifications \(1 unread\)/i })
    const user = userEvent.setup()
    await user.click(bell)

    const notifItem = await screen.findByText('@test3 shared "Marathon 2" with you as VIEWER')
    await user.click(notifItem)

    await waitFor(() => {
      expect(markReadSpy).toHaveBeenCalledWith('n-1')
      expect(screen.getByText('Workspace Detail Target')).toBeInTheDocument()
    })
  })

  it('opens shared workspace in VIEWER read-only mode and revokes editor immediately on WORKSPACE_MEMBER_REMOVED', async () => {
    vi.spyOn(workspaceService, 'getWorkspace').mockResolvedValue({
      id: 'ws-viewer-1',
      name: 'Read Only Repo',
      description: 'Viewer mode test',
      ownerId: 'user-a',
      currentUserRole: 'VIEWER',
      memberCount: 2,
      members: [
        {
          userId: 'user-a',
          username: 'test3',
          email: 'test3@example.com',
          role: 'OWNER',
          joinedAt: '2026-12-10T00:00:00Z',
        },
        {
          userId: 'user-b',
          username: 'test4',
          email: 'test4@example.com',
          role: 'VIEWER',
          joinedAt: '2026-12-12T05:00:00Z',
        },
      ],
      createdAt: '2026-12-10T00:00:00Z',
      updatedAt: '2026-12-12T05:00:00Z',
    })
    vi.spyOn(fileService, 'getFileTree').mockResolvedValue([])
    vi.spyOn(executionService, 'getCapabilities').mockResolvedValue({
      sandboxAvailable: false,
      sandboxMessage: 'Stopped in test',
      limits: {
        maxExecutionTimeMs: 5000,
        maxCompileTimeMs: 10000,
        maxSourceBytes: 102400,
        maxStdinBytes: 32768,
        maxOutputBytes: 1048576,
        cpus: 1,
        pidsLimit: 32,
      },
      languages: [],
    })

    renderWithQuery(
      <Routes>
        <Route path="/workspaces/:workspaceId/editor" element={<WorkspaceEditorPage />} />
        <Route path="/shared" element={<div>Shared Page Redirect</div>} />
      </Routes>,
      ['/workspaces/ws-viewer-1/editor'],
    )

    expect(await screen.findByText('Read-only (Viewer)')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'New file' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /share/i })).not.toBeInTheDocument()

    // Owner removes User B -> immediate access lost message
    const client = webSocketManager.getClient() as unknown as {
      hub: { emitEnvelope: (env: WsEnvelope) => void }
    }
    act(() => {
      client.hub.emitEnvelope({
        protocolVersion: 1,
        messageId: 'srv-rem-1',
        type: 'WORKSPACE_MEMBER_REMOVED',
        roomId: 'ws-viewer-1',
        correlationId: null,
        timestamp: new Date().toISOString(),
        payload: {
          workspaceId: 'ws-viewer-1',
          workspaceName: 'Read Only Repo',
          targetUserId: 'user-b',
        },
      })
    })

    expect(
      await screen.findByText('You no longer have access to this workspace.'),
    ).toBeInTheDocument()
  })
})
