import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { ToastContainer } from 'react-toastify'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ShareWorkspaceDialog } from '../components/workspace/ShareWorkspaceDialog'
import { AcceptInvitationPage } from '../pages/AcceptInvitationPage'
import { HelpDocsPage } from '../pages/HelpDocsPage'
import { RecentActivityPage } from '../pages/RecentActivityPage'
import { ApiClientError } from '../services/apiClient'
import { activityService } from '../services/activityService'
import { sharingService } from '../services/sharingService'
import { workspaceService } from '../services/workspaceService'
import { useAuthStore } from '../store/authStore'
import type { ActivityPage, ActivitySummary } from '../types/activity'
import type { WorkspaceInvitation } from '../types/sharing'
import {
  DEFAULT_TOAST_AUTO_CLOSE_MS,
  dismissToast,
  notifyError,
  notifyInfo,
  notifySuccess,
  notifyWarning,
} from '../utils/toast'

function renderWithToastAndRouter(ui: React.ReactNode, initialEntries = ['/']) {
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
        <ToastContainer
          position="top-right"
          autoClose={DEFAULT_TOAST_AUTO_CLOSE_MS}
          hideProgressBar={false}
          newestOnTop
          closeOnClick
          theme="dark"
          limit={5}
        />
      </QueryClientProvider>,
    ),
  }
}

describe('Toastify System, Unregistered Email & Link Sharing, Help Docs Cleanup, and Activity Refresh', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    dismissToast()
    useAuthStore.getState().setSession(
      {
        id: 'user-owner-1',
        username: 'owner_dev',
        email: 'owner@syncengine.dev',
        createdAt: '2026-12-01T00:00:00Z',
      },
      'jwt-owner-1',
    )
  })

  afterEach(() => {
    dismissToast()
    vi.useRealTimers()
  })

  it('displays dark top-right React Toastify alerts with 10s auto-close and prevents duplicates', async () => {
    renderWithToastAndRouter(<div>Host App</div>)

    expect(DEFAULT_TOAST_AUTO_CLOSE_MS).toBe(10_000)

    act(() => {
      notifySuccess('Workspace "Alpha" created.')
      notifySuccess('Workspace "Alpha" created.')
      notifyError('Failed to update role.')
      notifyWarning('Email delivery needs attention.')
      notifyInfo('You are already a member.')
    })

    // Duplicate message collapses to a single toast instance
    const workspaceToasts = await screen.findAllByText('Workspace "Alpha" created.')
    expect(workspaceToasts).toHaveLength(1)
    expect(screen.getByText('Failed to update role.')).toBeInTheDocument()
    expect(screen.getByText('Email delivery needs attention.')).toBeInTheDocument()
    expect(screen.getByText('You are already a member.')).toBeInTheDocument()
  })

  it('handles unregistered email invitations, Brevo warning fallback, resend, revoke, and shareable links in ShareWorkspaceDialog', async () => {
    const user = userEvent.setup()
    vi.spyOn(sharingService, 'searchUsers').mockResolvedValue([])
    vi.spyOn(workspaceService, 'addMember').mockRejectedValue(
      new ApiClientError(
        'No registered account found. You can invite this person by email.',
        404,
      ),
    )

    let pendingList: WorkspaceInvitation[] = [
      {
        id: 'inv-email-1',
        workspaceId: 'ws-share-1',
        workspaceName: 'Test Workspace',
        inviterUserId: 'user-owner-1',
        inviterUsername: 'owner_dev',
        inviteeUserId: null,
        inviteeUsername: null,
        inviteeEmail: 'newperson@company.com',
        invitationType: 'EMAIL',
        role: 'MEMBER',
        status: 'PENDING',
        emailSent: true,
        emailDeliveryStatus: 'SENT',
        resendCount: 0,
        createdAt: '2026-12-20T10:00:00Z',
        expiresAt: '2026-12-27T10:00:00Z',
        respondedAt: null,
      },
    ]

    vi.spyOn(sharingService, 'listWorkspaceInvitations').mockImplementation(
      async () => pendingList,
    )
    const createInviteSpy = vi
      .spyOn(sharingService, 'createInvitation')
      .mockResolvedValue({
        ...pendingList[0],
        id: 'inv-email-2',
        inviteeEmail: 'unreg@outside.org',
        emailSent: false,
        emailDeliveryStatus: 'FAILED',
        emailError: 'Brevo sender verification required',
      })
    const resendSpy = vi
      .spyOn(sharingService, 'resendInvitation')
      .mockResolvedValue({
        ...pendingList[0],
        resendCount: 1,
        emailSent: true,
        emailDeliveryStatus: 'SENT',
      })
    const revokeSpy = vi
      .spyOn(sharingService, 'revokeInvitation')
      .mockImplementation(async (_wsId, invId) => {
        pendingList = pendingList.filter((i) => i.id !== invId)
        return { ...pendingList[0], id: invId, status: 'REVOKED' }
      })

    let linksState: WorkspaceInvitation[] = []
    vi.spyOn(sharingService, 'listInvitationLinks').mockImplementation(
      async () => linksState,
    )
    const createLinkSpy = vi
      .spyOn(sharingService, 'createInvitationLink')
      .mockImplementation(async () => {
        const created: WorkspaceInvitation = {
          ...pendingList[0],
          id: 'link-1',
          invitationType: 'LINK',
          reusable: true,
          useCount: 0,
        }
        linksState = [created]
        return {
          invitation: created,
          inviteUrl: 'https://sync-engine-ide.vercel.app/invitations/accept?token=raw-tok-1',
        }
      })
    const regenerateLinkSpy = vi
      .spyOn(sharingService, 'regenerateInvitationLink')
      .mockResolvedValue({
        invitation: {
          ...pendingList[0],
          id: 'link-2',
          invitationType: 'LINK',
          reusable: true,
        },
        inviteUrl: 'https://sync-engine-ide.vercel.app/invitations/accept?token=raw-tok-2',
      })
    const revokeLinkSpy = vi
      .spyOn(sharingService, 'revokeInvitationLink')
      .mockImplementation(async () => {
        linksState = []
        return { ...pendingList[0], id: 'link-2', status: 'REVOKED' }
      })

    const writeTextMock = vi.fn().mockResolvedValue(undefined)
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText: writeTextMock },
      configurable: true,
    })

    renderWithToastAndRouter(
      <ShareWorkspaceDialog
        open
        workspaceId="ws-share-1"
        workspaceName="Test Workspace"
        currentUserRole="OWNER"
        onClose={() => undefined}
      />,
    )

    // Direct share with unregistered email prompts clean transition to Invite by Email
    await user.type(
      screen.getByLabelText(/collaborator email address/i),
      'unreg@outside.org',
    )
    await user.click(screen.getByRole('button', { name: /share workspace/i }))
    expect(
      await screen.findByText(/No registered account found\. You can invite this person by email\./i),
    ).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: 'Invite via Email' }))

    // Invite email is prefilled; send invite and inspect failed-delivery honest warning
    expect(screen.getByLabelText(/recipient email address/i)).toHaveValue('unreg@outside.org')
    await user.type(screen.getByLabelText(/personal message/i), 'Welcome!')
    await user.click(screen.getByRole('button', { name: /send email invite/i }))

    await waitFor(() => {
      expect(createInviteSpy).toHaveBeenCalledWith('ws-share-1', {
        email: 'unreg@outside.org',
        role: 'MEMBER',
        personalMessage: 'Welcome!',
      })
    })
    expect(
      await screen.findByText(/email delivery failed: Brevo sender verification required/i),
    ).toBeInTheDocument()

    // Resend & Revoke pending email invite
    await user.click(screen.getByRole('button', { name: 'Resend' }))
    await waitFor(() => expect(resendSpy).toHaveBeenCalledWith('ws-share-1', 'inv-email-1'))

    await user.click(screen.getByRole('button', { name: 'Revoke' }))
    await waitFor(() => expect(revokeSpy).toHaveBeenCalledWith('ws-share-1', 'inv-email-1'))

    // Share Link tab: generate, copy, regenerate, revoke
    await user.click(screen.getByRole('tab', { name: /Share Link/i }))
    await user.click(screen.getByRole('button', { name: /Generate Link/i }))
    await waitFor(() => expect(createLinkSpy).toHaveBeenCalled())
    expect(screen.getByLabelText('Generated invitation URL')).toHaveValue(
      'https://sync-engine-ide.vercel.app/invitations/accept?token=raw-tok-1',
    )

    await user.click(screen.getByRole('button', { name: 'Copy' }))
    await waitFor(() =>
      expect(writeTextMock).toHaveBeenCalledWith(
        'https://sync-engine-ide.vercel.app/invitations/accept?token=raw-tok-1',
      ),
    )

    await user.click(screen.getByRole('button', { name: /Regenerate link/i }))
    await waitFor(() => expect(regenerateLinkSpy).toHaveBeenCalled())
    expect(screen.getByLabelText('Generated invitation URL')).toHaveValue(
      'https://sync-engine-ide.vercel.app/invitations/accept?token=raw-tok-2',
    )

    await user.click(screen.getByRole('button', { name: /Revoke link/i }))
    await waitFor(() => expect(revokeLinkSpy).toHaveBeenCalled())
  })

  it('validates shareable link on /invitations/accept and handles unauthenticated redirect vs authenticated acceptance', async () => {
    const user = userEvent.setup()
    vi.spyOn(sharingService, 'resolveInvitationToken').mockResolvedValue({
      invitationId: 'inv-tok-9',
      invitationType: 'LINK',
      workspaceId: 'ws-9',
      workspaceName: 'Distributed Sync Lab',
      inviterUsername: 'owner_dev',
      role: 'MEMBER',
      status: 'PENDING',
      expiresAt: '2026-12-30T10:00:00Z',
      valid: true,
      requiresEmailMatch: false,
      maskedInviteeEmail: null,
      reason: null,
    })

    // Unauthenticated preview shows Sign in / Create account actions
    useAuthStore.setState({ status: 'unauthenticated', user: null, accessToken: null })
    renderWithToastAndRouter(
      <Routes>
        <Route path="/invitations/accept" element={<AcceptInvitationPage />} />
        <Route path="/login" element={<div>Login Page Redirected</div>} />
        <Route path="/workspaces/:workspaceId/editor" element={<div>Joined Editor</div>} />
      </Routes>,
      ['/invitations/accept?token=tok-valid-1'],
    )

    expect(await screen.findByText('Distributed Sync Lab')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: /Sign in to accept/i })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: /Create account/i })).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: /Sign in to accept/i }))
    expect(await screen.findByText('Login Page Redirected')).toBeInTheDocument()

    // Authenticated acceptance redirects into workspace editor
    useAuthStore.getState().setSession(
      {
        id: 'user-2',
        username: 'joiner',
        email: 'joiner@syncengine.dev',
        createdAt: '2026-12-01T00:00:00Z',
      },
      'jwt-joiner',
    )
    const acceptSpy = vi
      .spyOn(sharingService, 'acceptInvitationToken')
      .mockResolvedValue({
        workspaceId: 'ws-9',
        workspaceName: 'Distributed Sync Lab',
        role: 'MEMBER',
        alreadyMember: false,
        invitation: {
          id: 'inv-tok-9',
          workspaceId: 'ws-9',
          workspaceName: 'Distributed Sync Lab',
          inviterUserId: 'user-owner-1',
          inviterUsername: 'owner_dev',
          inviteeUserId: 'user-2',
          inviteeUsername: 'joiner',
          role: 'MEMBER',
          status: 'ACCEPTED',
          createdAt: '2026-12-20T00:00:00Z',
          expiresAt: '2026-12-30T10:00:00Z',
          respondedAt: '2026-12-21T00:00:00Z',
        },
      })

    renderWithToastAndRouter(
      <Routes>
        <Route path="/invitations/accept" element={<AcceptInvitationPage />} />
        <Route path="/workspaces/:workspaceId/editor" element={<div>Joined Editor</div>} />
      </Routes>,
      ['/invitations/accept?token=tok-valid-1'],
    )

    const acceptBtn = await screen.findByRole('button', {
      name: /Accept Invitation & Open Workspace/i,
    })
    await user.click(acceptBtn)
    await waitFor(() => expect(acceptSpy).toHaveBeenCalledWith('tok-valid-1'))
    expect(await screen.findByText('Joined Editor')).toBeInTheDocument()
  })

  it('removes All documentation from HelpDocsPage while preserving categories A-F and Quick Support Links', async () => {
    renderWithToastAndRouter(
      <Routes>
        <Route path="/docs" element={<HelpDocsPage />} />
      </Routes>,
      ['/docs'],
    )

    expect(await screen.findByRole('heading', { name: 'Help & Docs' })).toBeInTheDocument()
    const aside = screen.getByRole('complementary', { name: 'Documentation categories' })
    expect(within(aside).queryByText('All documentation')).not.toBeInTheDocument()
    expect(within(aside).getByText('Quick Support Links')).toBeInTheDocument()

    expect(screen.getByRole('heading', { name: /A\. Getting Started/i })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: /B\. Workspace Management/i })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: /C\. Collaborative Development/i })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: /D\. Real-Time Communication/i })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: /E\. Account & Profile/i })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: /F\. Troubleshooting & FAQ/i })).toBeInTheDocument()
  })

  it('removes MongoDB audit trail badge from RecentActivityPage and refreshes real data cleanly while guarding duplicates', async () => {
    const user = userEvent.setup()
    let summaryCalls = 0
    let listCalls = 0

    let resolveSecondList!: (value: ActivityPage) => void
    const delayedSecondList = new Promise<ActivityPage>((resolve) => {
      resolveSecondList = resolve
    })

    const summary1: ActivitySummary = {
      totalActivities: 1,
      activitiesToday: 1,
      activeWorkspaces: 1,
      collaboratorActivities: 1,
      categoryCounts: { DOCUMENT: 1 },
      availableWorkspaces: [{ workspaceId: 'ws-1', workspaceName: 'Lab 1' }],
      availableActors: [{ userId: 'u-1', displayName: 'dev1', avatarInitials: 'DE' }],
    }

    vi.spyOn(activityService, 'getSummary').mockImplementation(async () => {
      summaryCalls += 1
      return { ...summary1, totalActivities: summaryCalls }
    })

    vi.spyOn(activityService, 'listActivities').mockImplementation(async () => {
      listCalls += 1
      if (listCalls === 1) {
        return {
          activities: [
            {
              id: 'a-1',
              activityId: 'a-1',
              workspaceId: 'ws-1',
              workspaceName: 'Lab 1',
              actorUserId: 'u-1',
              actorDisplayName: 'dev1',
              actorAvatarInitials: 'DE',
              eventType: 'DOCUMENT_EDITED',
              category: 'DOCUMENT',
              action: 'edited',
              description: 'Initial edit event',
              resourceType: 'FILE',
              resourceId: 'f-1',
              resourceName: 'index.ts',
              previousResourceName: null,
              targetUserId: null,
              targetDisplayName: null,
              metadata: {},
              createdAt: new Date().toISOString(),
              updatedAt: new Date().toISOString(),
            },
          ],
          page: 0,
          size: 20,
          totalElements: 1,
          totalPages: 1,
          hasNext: false,
        }
      }
      return delayedSecondList
    })

    renderWithToastAndRouter(
      <Routes>
        <Route path="/activity" element={<RecentActivityPage />} />
      </Routes>,
      ['/activity'],
    )

    expect(await screen.findByText('Initial edit event')).toBeInTheDocument()
    expect(screen.queryByText(/MongoDB audit trail/i)).not.toBeInTheDocument()

    const refreshBtn = screen.getByRole('button', { name: /Refresh/i })
    await user.click(refreshBtn)

    // Button disables & displays Refreshing... while request is in-flight
    expect(screen.getByRole('button', { name: /Refreshing/i })).toBeDisabled()
    await user.click(screen.getByRole('button', { name: /Refreshing/i }))
    expect(listCalls).toBe(2)

    resolveSecondList({
      activities: [
        {
          id: 'a-2',
          activityId: 'a-2',
          workspaceId: 'ws-1',
          workspaceName: 'Lab 1',
          actorUserId: 'u-1',
          actorDisplayName: 'dev1',
          actorAvatarInitials: 'DE',
          eventType: 'DOCUMENT_SAVED',
          category: 'DOCUMENT',
          action: 'saved',
          description: 'Refreshed latest event',
          resourceType: 'FILE',
          resourceId: 'f-1',
          resourceName: 'index.ts',
          previousResourceName: null,
          targetUserId: null,
          targetDisplayName: null,
          metadata: {},
          createdAt: new Date().toISOString(),
          updatedAt: new Date().toISOString(),
        },
      ],
      page: 0,
      size: 20,
      totalElements: 1,
      totalPages: 1,
      hasNext: false,
    })

    expect(await screen.findByText('Refreshed latest event')).toBeInTheDocument()
    expect(await screen.findByText('Recent activity updated.')).toBeInTheDocument()
  })
})
