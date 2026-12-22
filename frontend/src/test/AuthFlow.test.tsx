import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { AppRoutes } from '../routes/AppRoutes'
import { authService } from '../services/authService'
import { useAuthStore } from '../store/authStore'

function renderWithRouter(initialEntry: string) {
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

describe('Phase 4 Authentication Frontend', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    useAuthStore.setState({
      user: null,
      accessToken: null,
      status: 'unauthenticated',
    })
  })

  it('redirects unauthenticated users from /dashboard to /login', async () => {
    renderWithRouter('/dashboard')

    expect(
      await screen.findByRole('heading', { name: 'Sign in to Sync Engine' }),
    ).toBeInTheDocument()
  })

  it('redirects authenticated users away from /login to /dashboard', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      jsonResponse({
        success: true,
        message: 'Workspaces retrieved successfully',
        data: [],
        timestamp: '2026-12-01T12:00:00Z',
      }),
    )

    useAuthStore.getState().setSession(
      {
        id: 'user-1',
        username: 'dev_alice',
        email: 'alice@example.com',
        createdAt: '2026-12-01T12:00:00Z',
      },
      'access-token-123',
    )

    renderWithRouter('/login')

    expect(
      await screen.findByRole('heading', {
        name: /Good (Morning|Afternoon|Evening), dev_alice/,
      }),
    ).toBeInTheDocument()
    expect(screen.getByText('Pick up where you left off.')).toBeInTheDocument()
    expect(screen.queryByText(/Signed in as/i)).not.toBeInTheDocument()
  })

  it('validates login fields, shows loading state, and displays API errors', async () => {
    const user = userEvent.setup()
    let resolveFetch!: (value: Response) => void
    const pendingFetch = new Promise<Response>((resolve) => {
      resolveFetch = resolve
    })
    const fetchSpy = vi
      .spyOn(globalThis, 'fetch')
      .mockReturnValue(pendingFetch)

    renderWithRouter('/login')

    await user.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(await screen.findByText('Email is required')).toBeInTheDocument()
    expect(screen.getByText('Password is required')).toBeInTheDocument()
    expect(fetchSpy).not.toHaveBeenCalled()

    await user.type(screen.getByLabelText('Email'), 'alice@example.com')
    await user.type(screen.getByLabelText('Password'), 'wrongpass123')
    await user.click(screen.getByRole('button', { name: 'Sign in' }))

    expect(
      screen.getByRole('button', { name: 'Signing in...' }),
    ).toBeDisabled()

    resolveFetch(
      jsonResponse(
        {
          success: false,
          status: 401,
          error: 'Unauthorized',
          message: 'Invalid email or password',
        },
        401,
      ),
    )

    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Invalid email or password',
    )
    expect(useAuthStore.getState().status).toBe('unauthenticated')
  })

  it('validates registration form and navigates to /login on success', async () => {
    const user = userEvent.setup()
    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      jsonResponse(
        {
          success: true,
          message: 'User registered successfully',
          data: {
            id: 'user-2',
            username: 'new_dev',
            email: 'new@example.com',
            createdAt: '2026-12-01T12:00:00Z',
          },
          timestamp: '2026-12-01T12:00:00Z',
        },
        201,
      ),
    )

    renderWithRouter('/register')

    await user.type(screen.getByLabelText('Username'), 'new_dev')
    await user.type(screen.getByLabelText('Email'), 'new@example.com')
    await user.type(screen.getByLabelText('Password'), 'Password123')
    await user.type(screen.getByLabelText('Confirm password'), 'Mismatch123')
    await user.click(screen.getByRole('button', { name: 'Create account' }))

    expect(
      await screen.findByText('Passwords do not match'),
    ).toBeInTheDocument()
    expect(fetchSpy).not.toHaveBeenCalled()

    const confirmInput = screen.getByLabelText('Confirm password')
    await user.clear(confirmInput)
    await user.type(confirmInput, 'Password123')
    await user.click(screen.getByRole('button', { name: 'Create account' }))

    expect(
      await screen.findByRole('heading', { name: 'Sign in to Sync Engine' }),
    ).toBeInTheDocument()
    expect(screen.getByRole('status')).toHaveTextContent(
      'Account created successfully. Sign in to continue.',
    )
  })

  it('refreshes access token once on 401 and retries /auth/me', async () => {
    useAuthStore.getState().setSession(
      {
        id: 'user-3',
        username: 'refresh_dev',
        email: 'refresh@example.com',
        createdAt: '2026-12-01T12:00:00Z',
      },
      'expired-access-token',
    )

    const fetchSpy = vi
      .spyOn(globalThis, 'fetch')
      .mockResolvedValueOnce(
        jsonResponse(
          { success: false, status: 401, error: 'Unauthorized', message: 'Expired' },
          401,
        ),
      )
      .mockResolvedValueOnce(
        jsonResponse({
          success: true,
          message: 'Refreshed',
          data: {
            accessToken: 'fresh-access-token',
            tokenType: 'Bearer',
            expiresIn: 900,
            user: {
              id: 'user-3',
              username: 'refresh_dev',
              email: 'refresh@example.com',
              createdAt: '2026-12-01T12:00:00Z',
            },
          },
          timestamp: '2026-12-01T12:00:00Z',
        }),
      )
      .mockResolvedValueOnce(
        jsonResponse({
          success: true,
          message: 'OK',
          data: {
            id: 'user-3',
            username: 'refresh_dev',
            email: 'refresh@example.com',
            createdAt: '2026-12-01T12:00:00Z',
          },
          timestamp: '2026-12-01T12:00:00Z',
        }),
      )

    const currentUser = await authService.getCurrentUser()
    expect(currentUser.username).toBe('refresh_dev')
    expect(useAuthStore.getState().accessToken).toBe('fresh-access-token')
    expect(fetchSpy).toHaveBeenCalledTimes(3)
    expect(localStorage.length).toBe(0)
    expect(sessionStorage.length).toBe(0)
  })

  it('logs out, revokes session via backend, and returns to /login', async () => {
    const user = userEvent.setup()
    useAuthStore.getState().setSession(
      {
        id: 'user-4',
        username: 'logout_dev',
        email: 'logout@example.com',
        createdAt: '2026-12-01T12:00:00Z',
      },
      'valid-access-token',
    )

    const fetchSpy = vi.spyOn(globalThis, 'fetch').mockImplementation((input) => {
      const url = typeof input === 'string' ? input : input.toString()
      if (url.includes('/auth/logout')) {
        return Promise.resolve(
          jsonResponse({
            success: true,
            message: 'Logged out successfully',
            data: null,
            timestamp: '2026-12-01T12:00:00Z',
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

    renderWithRouter('/dashboard')

    const signOutButtons = await screen.findAllByRole('button', {
      name: 'Sign out',
    })
    await user.click(signOutButtons[0])

    await waitFor(() => {
      expect(
        screen.getByRole('heading', { name: 'Sign in to Sync Engine' }),
      ).toBeInTheDocument()
    })

    expect(useAuthStore.getState().status).toBe('unauthenticated')
    expect(useAuthStore.getState().accessToken).toBeNull()
    expect(useAuthStore.getState().user).toBeNull()
    expect(fetchSpy).toHaveBeenCalledWith(
      expect.stringContaining('/auth/logout'),
      expect.objectContaining({
        method: 'POST',
        credentials: 'include',
      }),
    )
  })
})
