import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { AppLayout } from '../components/layout/AppLayout'
import { getIndianTimeGreeting, getTimeGreeting } from '../utils/date'
import { searchService } from '../services/searchService'
import { sharingService } from '../services/sharingService'
import { workspaceService } from '../services/workspaceService'
import { useAppStore } from '../store/appStore'
import { useAuthStore } from '../store/authStore'
import type { GlobalSearchResponse } from '../types/search'
import type { NotificationItem, NotificationPage } from '../types/sharing'
import { webSocketManager, type WsEnvelope } from '../websocket'

function renderLayout(initialEntry = '/workspaces') {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false } },
  })
  return {
    queryClient,
    ...render(
      <QueryClientProvider client={queryClient}>
        <MemoryRouter initialEntries={[initialEntry]}>
          <Routes>
            <Route element={<AppLayout />}>
              <Route path="/workspaces" element={<div>Workspaces Index</div>} />
              <Route path="/shared" element={<div>Shared Target</div>} />
              <Route path="/workspaces/:workspaceId" element={<div>Workspace View Target</div>} />
              <Route path="/workspaces/:workspaceId/editor" element={<div>Editor Chat Target</div>} />
            </Route>
          </Routes>
        </MemoryRouter>
      </QueryClientProvider>,
    ),
  }
}

describe('Navbar Global Search, Real-Time Notifications & Dynamic Greeting', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    if (!HTMLDialogElement.prototype.showModal) {
      HTMLDialogElement.prototype.showModal = function () {
        this.open = true
      }
      HTMLDialogElement.prototype.close = function () {
        this.open = false
      }
    }
    useAppStore.getState().closeModal()
    vi.spyOn(workspaceService, 'listWorkspaces').mockResolvedValue([])
    useAuthStore.getState().setSession(
      {
        id: 'user-notif-1',
        username: 'dev_bob',
        email: 'bob@example.com',
        createdAt: '2026-12-01T12:00:00Z',
      },
      'jwt-bob',
    )
  })

  it('computes Morning, Afternoon, and Evening greetings from local time and Indian Standard Time cleanly', () => {
    expect(getTimeGreeting(new Date(2026, 11, 21, 9, 15, 0))).toBe('Good Morning')
    expect(getTimeGreeting(new Date(2026, 11, 21, 14, 30, 0))).toBe('Good Afternoon')
    expect(getTimeGreeting(new Date(2026, 11, 21, 20, 45, 0))).toBe('Good Evening')

    // IST (Asia/Kolkata, UTC+05:30) greetings independent of OS timezone
    expect(getIndianTimeGreeting(new Date('2026-12-22T03:45:00Z'))).toBe('Good Morning') // 09:15 IST
    expect(getIndianTimeGreeting(new Date('2026-12-22T07:00:00Z'))).toBe('Good Afternoon') // 12:30 IST
    expect(getIndianTimeGreeting(new Date('2026-12-22T11:30:00Z'))).toBe('Good Evening') // 17:00 IST
    expect(getIndianTimeGreeting(new Date('2026-12-22T20:00:00Z'))).toBe('Good Evening') // 01:30 IST
  })

  it('opens Global Search from navbar button, queries backend across categories, handles no-results, and navigates cleanly', async () => {
    const emptyPage: NotificationPage = {
      items: [],
      unreadCount: 0,
      total: 0,
      page: 0,
      size: 20,
      hasNext: false,
    }
    vi.spyOn(sharingService, 'getUnreadCount').mockResolvedValue({ unreadCount: 0 })
    vi.spyOn(sharingService, 'listNotifications').mockResolvedValue(emptyPage)

    const searchSpy = vi
      .spyOn(searchService, 'globalSearch')
      .mockImplementation(async (query: string): Promise<GlobalSearchResponse> => {
        if (query === 'missing_xyz') {
          return {
            query,
            workspaces: [],
            files: [],
            folders: [],
            collaborators: [],
            totalResults: 0,
          }
        }
        return {
          query,
          workspaces: [
            {
              id: 'ws-alpha',
              name: 'Alpha Engine',
              description: 'CRDT core',
              role: 'OWNER',
              memberCount: 2,
              updatedAt: '2026-12-21T10:00:00Z',
            },
          ],
          files: [
            {
              id: 'file-alpha',
              workspaceId: 'ws-alpha',
              workspaceName: 'Alpha Engine',
              name: 'alphaRunner.ts',
              path: '/src/alphaRunner.ts',
              language: 'typescript',
              updatedAt: '2026-12-21T10:00:00Z',
            },
          ],
          folders: [
            {
              id: 'folder-alpha',
              workspaceId: 'ws-alpha',
              workspaceName: 'Alpha Engine',
              name: 'alpha-utils',
              path: '/alpha-utils',
              updatedAt: '2026-12-21T10:00:00Z',
            },
          ],
          collaborators: [
            {
              userId: 'user-a',
              username: 'alpha_dev',
              workspaceId: 'ws-alpha',
              workspaceName: 'Alpha Engine',
              role: 'MEMBER',
            },
          ],
          totalResults: 4,
        }
      })

    renderLayout()
    const user = userEvent.setup()

    await user.click(screen.getByRole('button', { name: 'Global search' }))
    const input = await screen.findByPlaceholderText(
      /Search workspaces, files, folders, or collaborators/i,
    )

    await user.type(input, 'missing_xyz')
    expect(await screen.findByText(/No matching workspaces, files, folders, or collaborators/i)).toBeInTheDocument()

    await user.clear(input)
    await user.type(input, 'alpha')

    await waitFor(() => {
      expect(searchSpy).toHaveBeenCalledWith('alpha', 8, expect.any(AbortSignal))
    })

    const alphaMatches = await screen.findAllByText(
      (_t, el) => el?.tagName === 'P' && el?.textContent === 'Alpha Engine',
    )
    expect(alphaMatches.length).toBeGreaterThanOrEqual(1)
    expect(
      screen.getByText((_t, el) => el?.tagName === 'P' && el?.textContent === 'alpha-utils'),
    ).toBeInTheDocument()
    expect(
      screen.getByText((_t, el) => el?.tagName === 'P' && el?.textContent === 'alphaRunner.ts'),
    ).toBeInTheDocument()
    expect(
      screen.getByText((_t, el) => el?.tagName === 'P' && el?.textContent === '@alpha_dev'),
    ).toBeInTheDocument()

    // Click file result -> navigates into editor
    await user.click(
      screen.getByText((_t, el) => el?.tagName === 'P' && el?.textContent === 'alphaRunner.ts'),
    )
    expect(await screen.findByText('Editor Chat Target')).toBeInTheDocument()
  })

  it('updates navbar badge and NotificationCenter immediately on real-time WS events without duplicates and clears on read sync', async () => {
    const initialPage: NotificationPage = {
      items: [],
      unreadCount: 0,
      total: 0,
      page: 0,
      size: 20,
      hasNext: false,
    }
    let serverNotifications: NotificationItem[] = []
    vi.spyOn(sharingService, 'getUnreadCount').mockImplementation(async () => ({
      unreadCount: serverNotifications.filter((n) => !n.read).length,
    }))
    const listSpy = vi.spyOn(sharingService, 'listNotifications').mockImplementation(async () => ({
      ...initialPage,
      items: serverNotifications,
      total: serverNotifications.length,
      unreadCount: serverNotifications.filter((n) => !n.read).length,
    }))

    const listeners = new Set<(env: WsEnvelope) => void>()
    const fakeWs = webSocketManager.getClient()
    vi.spyOn(fakeWs, 'subscribeMessages').mockImplementation((cb) => {
      listeners.add(cb)
      return () => listeners.delete(cb)
    })

    renderLayout()

    await screen.findByRole('button', { name: 'Notifications' })
    await waitFor(() => {
      expect(listeners.size).toBeGreaterThan(0)
    })

    const chatNotif: NotificationItem = {
      id: 'notif-chat-1',
      type: 'CHAT_MESSAGE_RECEIVED',
      title: 'New message in Project Atlas',
      message: '@alice: Check out line 42',
      workspaceId: 'ws-atlas',
      workspaceName: 'Project Atlas',
      invitationId: null,
      actorUserId: 'user-alice',
      actorUsername: 'alice',
      role: 'MEMBER',
      read: false,
      readAt: null,
      createdAt: new Date().toISOString(),
    }

    const pushEnvelope: WsEnvelope = {
      protocolVersion: 1,
      messageId: 'ws-msg-1',
      type: 'NOTIFICATION_CREATED',
      roomId: 'ws-atlas',
      correlationId: null,
      timestamp: new Date().toISOString(),
      payload: { notification: chatNotif, workspaceId: 'ws-atlas' },
    }

    // Simulate backend persisted notification + duplicate WebSocket/Redis push delivery
    serverNotifications = [chatNotif]
    listeners.forEach((cb) => {
      cb(pushEnvelope)
      cb(pushEnvelope)
    })

    const bell = await screen.findByRole('button', { name: /Notifications \(1 unread\)/i })
    expect(bell).toHaveTextContent('1')

    const user = userEvent.setup()
    await user.click(bell)
    await waitFor(() => {
      expect(bell).toHaveAttribute('aria-expanded', 'true')
      expect(listSpy).toHaveBeenCalled()
    })
    expect(await screen.findByText('New message in Project Atlas')).toBeInTheDocument()
    expect(screen.getByText('@alice: Check out line 42')).toBeInTheDocument()

    // Receiving NOTIFICATION_ALL_READ resets badge cleanly across tabs/instances
    listeners.forEach((cb) =>
      cb({
        protocolVersion: 1,
        messageId: 'ws-msg-read-all',
        type: 'NOTIFICATION_ALL_READ',
        roomId: null,
        correlationId: null,
        timestamp: new Date().toISOString(),
        payload: { unreadCount: 0 },
      }),
    )

    await waitFor(() => {
      expect(screen.getByRole('button', { name: 'Notifications' })).toBeInTheDocument()
    })
  })
})
