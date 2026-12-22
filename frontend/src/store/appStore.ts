import { create } from 'zustand'

export type AppModalType = 'create-workspace' | 'join-workspace' | 'search' | null

interface AppState {
  isMobileSidebarOpen: boolean
  activeModal: AppModalType
  openMobileSidebar: () => void
  closeMobileSidebar: () => void
  toggleMobileSidebar: () => void
  openModal: (modal: Exclude<AppModalType, null>) => void
  closeModal: () => void
}

export const useAppStore = create<AppState>((set) => ({
  isMobileSidebarOpen: false,
  activeModal: null,
  openMobileSidebar: () => set({ isMobileSidebarOpen: true }),
  closeMobileSidebar: () => set({ isMobileSidebarOpen: false }),
  toggleMobileSidebar: () =>
    set((state) => ({ isMobileSidebarOpen: !state.isMobileSidebarOpen })),
  openModal: (modal) => set({ activeModal: modal }),
  closeModal: () => set({ activeModal: null }),
}))
