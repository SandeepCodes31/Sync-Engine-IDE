import { create } from 'zustand'
import type { AuthUser } from '../types/auth'

export type AuthStatus = 'initializing' | 'authenticated' | 'unauthenticated'

interface AuthState {
  user: AuthUser | null
  accessToken: string | null
  isOfflineSession: boolean
  status: AuthStatus
  setSession: (user: AuthUser, accessToken: string) => void
  setOfflineCachedSession: (user: AuthUser) => void
  clearSession: () => void
  setStatus: (status: AuthStatus) => void
}

export const useAuthStore = create<AuthState>((set) => ({
  user: null,
  accessToken: null,
  isOfflineSession: false,
  status: 'initializing',
  setSession: (user, accessToken) =>
    set({
      user,
      accessToken,
      isOfflineSession: false,
      status: 'authenticated',
    }),
  setOfflineCachedSession: (user) =>
    set({
      user,
      accessToken: null,
      isOfflineSession: true,
      status: 'authenticated',
    }),
  clearSession: () =>
    set({
      user: null,
      accessToken: null,
      isOfflineSession: false,
      status: 'unauthenticated',
    }),
  setStatus: (status) => set({ status }),
}))
