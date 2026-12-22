import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { MemoryRouter, Route, Routes } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ProtectedRoute } from '../routes/ProtectedRoute'
import { LoginPage } from '../pages/LoginPage'
import { apiRequest } from '../services/apiClient'
import { useAuthStore } from '../store/authStore'

function renderWithRouter(initialEntry: unknown) {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  })
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[initialEntry as never]}>
        <Routes>
          <Route path="/login" element={<LoginPage />} />
          <Route element={<ProtectedRoute />}>
            <Route
              path="/dashboard"
              element={<div data-testid="dashboard-screen">Dashboard Protected Content</div>}
            />
            <Route
              path="/workspaces/:workspaceId/editor"
              element={<div data-testid="private-editor">Private Editor</div>}
            />
          </Route>
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

describe('Phase 18 Frontend Security Hardening', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    localStorage.clear()
    sessionStorage.clear()
    useAuthStore.getState().clearSession()
  })

  it('blocks unauthenticated access to protected workspace routes without exposing content', async () => {
    renderWithRouter('/workspaces/675000000000000000000010/editor')

    expect(await screen.findByRole('heading', { name: /Sign in/i })).toBeInTheDocument()
    expect(screen.queryByTestId('private-editor')).not.toBeInTheDocument()
    expect(localStorage.length).toBe(0)
    expect(sessionStorage.length).toBe(0)
  })

  it('prevents open-redirect targets in LoginPage navigation state and falls back to /dashboard', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          success: true,
          message: 'ok',
          data: {
            accessToken: 'safe-in-memory-token',
            tokenType: 'Bearer',
            expiresIn: 900,
            user: {
              id: 'u1',
              username: 'alice_dev',
              email: 'alice@example.com',
              createdAt: '2026-12-01T10:00:00Z',
            },
          },
          timestamp: '2026-12-01T10:00:00Z',
        }),
        { status: 200, headers: { 'Content-Type': 'application/json' } },
      ),
    )

    renderWithRouter({
      pathname: '/login',
      state: { from: { pathname: '//evil.example.com/phish' } },
    })

    fireEvent.change(screen.getByLabelText(/Email/i), { target: { value: 'alice@example.com' } })
    fireEvent.change(screen.getByLabelText(/^Password$/i), { target: { value: 'Password123' } })
    fireEvent.click(screen.getByRole('button', { name: /Sign In/i }))

    expect(await screen.findByTestId('dashboard-screen')).toBeInTheDocument()
    expect(localStorage.length).toBe(0)
    expect(sessionStorage.length).toBe(0)
  })

  it('clears in-memory session when access token and refresh both fail with 401', async () => {
    useAuthStore.getState().setSession(
      {
        id: 'u1',
        username: 'alice_dev',
        email: 'alice@example.com',
        createdAt: '2026-12-01T10:00:00Z',
      },
      'expired-token',
    )

    vi.spyOn(globalThis, 'fetch')
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ success: false, message: 'Unauthorized' }), {
          status: 401,
          headers: { 'Content-Type': 'application/json' },
        }),
      )
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ success: false, message: 'Refresh revoked' }), {
          status: 401,
          headers: { 'Content-Type': 'application/json' },
        }),
      )

    await expect(
      apiRequest('/workspaces', { authenticated: true }),
    ).rejects.toThrow()

    await waitFor(() => {
      expect(useAuthStore.getState().status).toBe('unauthenticated')
      expect(useAuthStore.getState().accessToken).toBeNull()
    })
  })
})
