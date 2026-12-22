import { create } from 'zustand'
import type {
  CollaboratorPresence,
  ConnectionStatus,
  CrdtSyncStatus,
  OpenEditorTab,
  SaveStatus,
  WorkspaceFileItem,
} from '../types/editor'
import { detectMonacoLanguage } from '../utils/language'

interface EditorState {
  workspaceId: string | null
  tabs: OpenEditorTab[]
  recentlyClosedTabs: OpenEditorTab[]
  activeFileId: string | null
  connectionStatus: ConnectionStatus
  connectionError: string | null
  collaborators: CollaboratorPresence[]

  initWorkspace: (workspaceId: string) => void
  resetWorkspace: () => void
  openFileTab: (file: WorkspaceFileItem) => void
  setActiveFile: (fileId: string | null) => void
  closeTab: (fileId: string) => void
  closeOtherTabs: (keepFileId: string) => void
  closeAllTabs: () => void
  reorderTabs: (fromFileId: string, toFileId: string) => void
  popRecentlyClosedTab: () => OpenEditorTab | null
  closeTabsByIds: (fileIds: string[]) => void
  setTabSyncStatus: (
    fileId: string,
    syncStatus: CrdtSyncStatus,
    sequence?: number,
    snapshotVersion?: number,
  ) => void
  setTabPendingUpdates: (fileId: string, unacknowledgedCount: number) => void
  markTabDirty: (fileId: string, isDirty: boolean) => void
  setTabSaveState: (
    fileId: string,
    status: SaveStatus,
    errorMessage?: string | null,
  ) => void
  markTabSaved: (
    fileId: string,
    revision: number,
    crdtSequence?: number,
  ) => void
  updateTabMetadata: (
    fileId: string,
    name: string,
    path: string,
    language: string | null,
  ) => void
  setConnectionStatus: (
    status: ConnectionStatus,
    error?: string | null,
  ) => void
  setCollaborators: (collaborators: CollaboratorPresence[]) => void
}

export const useEditorStore = create<EditorState>((set, get) => ({
  workspaceId: null,
  tabs: [],
  recentlyClosedTabs: [],
  activeFileId: null,
  connectionStatus: 'disconnected',
  connectionError: null,
  collaborators: [],

  initWorkspace: (workspaceId) =>
    set((state) => {
      if (state.workspaceId === workspaceId) {
        return state
      }
      return {
        workspaceId,
        tabs: [],
        recentlyClosedTabs: [],
        activeFileId: null,
        connectionStatus: 'disconnected',
        connectionError: null,
        collaborators: [],
      }
    }),

  resetWorkspace: () =>
    set({
      workspaceId: null,
      tabs: [],
      recentlyClosedTabs: [],
      activeFileId: null,
      connectionStatus: 'disconnected',
      connectionError: null,
      collaborators: [],
    }),

  openFileTab: (file) =>
    set((state) => {
      const existing = state.tabs.find((tab) => tab.fileId === file.id)
      const language = detectMonacoLanguage(file.name, file.language)
      if (existing) {
        return {
          activeFileId: file.id,
          tabs: state.tabs.map((tab) =>
            tab.fileId === file.id
              ? {
                  ...tab,
                  name: file.name,
                  path: file.path,
                  language,
                  revision: Math.max(tab.revision, file.revision),
                }
              : tab,
          ),
        }
      }

      const nextTab: OpenEditorTab = {
        fileId: file.id,
        workspaceId: file.workspaceId,
        name: file.name,
        path: file.path,
        language,
        revision: file.revision,
        crdtSequence: 0,
        snapshotVersion: 0,
        syncStatus: 'loading',
        unacknowledgedCount: 0,
        isDirty: false,
        saveStatus: 'saved',
        saveError: null,
      }

      return {
        tabs: [...state.tabs, nextTab],
        activeFileId: file.id,
      }
    }),

  setActiveFile: (fileId) => set({ activeFileId: fileId }),

  closeTab: (fileId) =>
    set((state) => {
      const index = state.tabs.findIndex((t) => t.fileId === fileId)
      if (index === -1) return state
      const closed = state.tabs[index]
      const remaining = state.tabs.filter((t) => t.fileId !== fileId)
      let nextActive = state.activeFileId
      if (state.activeFileId === fileId) {
        if (remaining.length === 0) {
          nextActive = null
        } else {
          const fallbackIndex = Math.min(index, remaining.length - 1)
          nextActive = remaining[fallbackIndex].fileId
        }
      }
      const nextRecent = [
        closed,
        ...state.recentlyClosedTabs.filter((t) => t.fileId !== closed.fileId),
      ].slice(0, 15)
      return {
        tabs: remaining,
        recentlyClosedTabs: nextRecent,
        activeFileId: nextActive,
      }
    }),

  closeOtherTabs: (keepFileId) =>
    set((state) => {
      const kept = state.tabs.find((t) => t.fileId === keepFileId)
      if (!kept) return state
      const closed = state.tabs.filter((t) => t.fileId !== keepFileId)
      const nextRecent = [
        ...closed.reverse(),
        ...state.recentlyClosedTabs.filter(
          (t) => !closed.some((c) => c.fileId === t.fileId),
        ),
      ].slice(0, 15)
      return {
        tabs: [kept],
        recentlyClosedTabs: nextRecent,
        activeFileId: keepFileId,
      }
    }),

  closeAllTabs: () =>
    set((state) => {
      if (state.tabs.length === 0) return state
      const nextRecent = [
        ...[...state.tabs].reverse(),
        ...state.recentlyClosedTabs.filter(
          (t) => !state.tabs.some((c) => c.fileId === t.fileId),
        ),
      ].slice(0, 15)
      return {
        tabs: [],
        recentlyClosedTabs: nextRecent,
        activeFileId: null,
      }
    }),

  reorderTabs: (fromFileId, toFileId) =>
    set((state) => {
      if (fromFileId === toFileId) return state
      const fromIdx = state.tabs.findIndex((t) => t.fileId === fromFileId)
      const toIdx = state.tabs.findIndex((t) => t.fileId === toFileId)
      if (fromIdx === -1 || toIdx === -1) return state
      const next = [...state.tabs]
      const [moved] = next.splice(fromIdx, 1)
      next.splice(toIdx, 0, moved)
      return { tabs: next }
    }),

  popRecentlyClosedTab: () => {
    const recent = get().recentlyClosedTabs
    if (recent.length === 0) return null
    const [head, ...rest] = recent
    set({ recentlyClosedTabs: rest })
    return head
  },

  closeTabsByIds: (fileIds) =>
    set((state) => {
      if (fileIds.length === 0) return state
      const removedSet = new Set(fileIds)
      const remaining = state.tabs.filter((t) => !removedSet.has(t.fileId))
      const activeRemoved =
        state.activeFileId !== null && removedSet.has(state.activeFileId)
      return {
        tabs: remaining,
        activeFileId: activeRemoved
          ? (remaining[0]?.fileId ?? null)
          : state.activeFileId,
      }
    }),

  setTabSyncStatus: (fileId, syncStatus, sequence, snapshotVersion) =>
    set((state) => {
      let changed = false
      const nextTabs = state.tabs.map((tab) => {
        if (tab.fileId !== fileId) return tab
        const nextSequence =
          sequence !== undefined
            ? Math.max(tab.crdtSequence, sequence)
            : tab.crdtSequence
        const nextSnapshotVersion =
          snapshotVersion !== undefined
            ? Math.max(tab.snapshotVersion, snapshotVersion)
            : tab.snapshotVersion
        if (
          tab.syncStatus === syncStatus &&
          tab.crdtSequence === nextSequence &&
          tab.snapshotVersion === nextSnapshotVersion
        ) {
          return tab
        }
        changed = true
        return {
          ...tab,
          syncStatus,
          crdtSequence: nextSequence,
          snapshotVersion: nextSnapshotVersion,
        }
      })
      return changed ? { tabs: nextTabs } : state
    }),

  setTabPendingUpdates: (fileId, unacknowledgedCount) =>
    set((state) => {
      let changed = false
      const nextTabs = state.tabs.map((tab) => {
        if (tab.fileId !== fileId) return tab
        const isDirty = unacknowledgedCount > 0 || tab.isDirty
        const nextSyncStatus =
          unacknowledgedCount > 0 ? 'syncing' : tab.syncStatus
        const nextSaveStatus =
          unacknowledgedCount > 0 && tab.saveStatus !== 'error'
            ? 'unsaved'
            : tab.saveStatus
        if (
          tab.unacknowledgedCount === unacknowledgedCount &&
          tab.isDirty === isDirty &&
          tab.syncStatus === nextSyncStatus &&
          tab.saveStatus === nextSaveStatus
        ) {
          return tab
        }
        changed = true
        return {
          ...tab,
          unacknowledgedCount,
          isDirty,
          syncStatus: nextSyncStatus,
          saveStatus: nextSaveStatus,
        }
      })
      return changed ? { tabs: nextTabs } : state
    }),

  markTabDirty: (fileId, isDirty) =>
    set((state) => {
      let changed = false
      const nextTabs = state.tabs.map((tab) => {
        if (tab.fileId !== fileId) return tab
        const nextSaveStatus = isDirty ? 'unsaved' : tab.saveStatus
        if (tab.isDirty === isDirty && tab.saveStatus === nextSaveStatus) {
          return tab
        }
        changed = true
        return {
          ...tab,
          isDirty,
          saveStatus: nextSaveStatus,
        }
      })
      return changed ? { tabs: nextTabs } : state
    }),

  setTabSaveState: (fileId, status, errorMessage = null) =>
    set((state) => {
      let changed = false
      const nextTabs = state.tabs.map((tab) => {
        if (tab.fileId !== fileId) return tab
        if (tab.saveStatus === status && tab.saveError === errorMessage) {
          return tab
        }
        changed = true
        return { ...tab, saveStatus: status, saveError: errorMessage }
      })
      return changed ? { tabs: nextTabs } : state
    }),

  markTabSaved: (fileId, revision, crdtSequence) =>
    set((state) => ({
      tabs: state.tabs.map((tab) => {
        if (tab.fileId !== fileId) return tab
        const stillPending = tab.unacknowledgedCount > 0
        return {
          ...tab,
          revision: Math.max(tab.revision, revision),
          crdtSequence:
            crdtSequence !== undefined
              ? Math.max(tab.crdtSequence, crdtSequence)
              : tab.crdtSequence,
          isDirty: stillPending,
          saveStatus: stillPending ? 'unsaved' : 'saved',
          saveError: null,
        }
      }),
    })),

  updateTabMetadata: (fileId, name, path, language) =>
    set((state) => ({
      tabs: state.tabs.map((tab) =>
        tab.fileId === fileId
          ? {
              ...tab,
              name,
              path,
              language: detectMonacoLanguage(name, language),
            }
          : tab,
      ),
    })),

  setConnectionStatus: (connectionStatus, connectionError = null) =>
    set({ connectionStatus, connectionError }),

  setCollaborators: (collaborators) => set({ collaborators }),
}))
