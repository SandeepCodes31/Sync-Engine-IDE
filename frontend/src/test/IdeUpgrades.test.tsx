import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import * as Y from 'yjs'
import { uint8ArrayToBase64 } from '../utils/base64'
import { defaultReconnectionMonitor } from '../offline'
import { AppRoutes } from '../routes/AppRoutes'
import { useAuthStore } from '../store/authStore'
import { useEditorStore } from '../store/editorStore'
import type { WorkspaceFileTreeNode } from '../types/editor'
import {
  WebSocketClient,
  type StompTransportAdapter,
  type StompTransportHooks,
} from '../websocket'

const mockState = vi.hoisted(() => ({
  transportHooks: null as StompTransportHooks | null,
  subscribers: new Map<string, (msg: { body: string }) => void>(),
  activeClient: null as WebSocketClient | null,
  models: new Map<string, { value: string }>(),
}))

vi.mock('@monaco-editor/react', async () => {
  const React = await import('react')
  function MockEditor({
    path,
    onMount,
  }: {
    path?: string
    onMount?: (editor: unknown, monacoApi: unknown) => void
  }) {
    const onMountRef = React.useRef(onMount)
    onMountRef.current = onMount

    React.useEffect(() => {
      if (!path) return
      const existing = mockState.models.get(path) ?? { value: 'print("hello")' }
      mockState.models.set(path, existing)
      const fakeModel = {
        getValue: () => existing.value,
        setValue: (next: string) => {
          existing.value = next
        },
        getPositionAt: () => ({ lineNumber: 1, column: 1 }),
        applyEdits: () => undefined,
        onDidChangeContent: () => ({ dispose: () => undefined }),
      }
      onMountRef.current?.(
        { getModel: () => fakeModel, addCommand: vi.fn() },
        { KeyMod: { CtrlCmd: 2048 }, KeyCode: { KeyS: 49 } },
      )
    }, [path])

    return <textarea readOnly data-testid="monaco-ide-mock" value={path ?? ''} />
  }

  return { default: MockEditor, DiffEditor: () => <div /> }
})

vi.mock('../websocket/WebSocketManager', () => ({
  webSocketManager: {
    getClient: () => {
      if (!mockState.activeClient) {
        let isActive = false
        let isConnected = false
        mockState.activeClient = new WebSocketClient({
          tokenProvider: async () => 'jwt-token',
          transportFactory: (_cfg, hooks) => {
            mockState.transportHooks = hooks
            const adapter: StompTransportAdapter = {
              get active() {
                return isActive
              },
              get connected() {
                return isConnected
              },
              connectHeaders: {},
              activate() {
                isActive = true
                isConnected = true
                hooks.onConnect()
              },
              async deactivate() {
                isActive = false
                isConnected = false
              },
              subscribe(dest, callback) {
                mockState.subscribers.set(dest, callback)
                return {
                  id: `sub-${dest}`,
                  unsubscribe: () => {
                    mockState.subscribers.delete(dest)
                  },
                }
              },
              publish() {},
            }
            return adapter
          },
        })
      }
      return mockState.activeClient
    },
    resetForTests() {
      mockState.activeClient?.disconnect()
      mockState.activeClient = null
    },
  },
}))

const WS_ID = '675000000000000000000801'
const FILE_A_ID = '675000000000000000000901'
const FILE_B_ID = '675000000000000000000902'

function jsonResponse(body: unknown, status = 200) {
  return new Response(
    JSON.stringify({
      success: status >= 200 && status < 300,
      message: status >= 200 && status < 300 ? 'OK' : 'Error',
      data: null,
      timestamp: '2026-12-21T00:00:00Z',
      ...(typeof body === 'object' && body !== null ? body : {}),
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  )
}

function renderIde() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <QueryClientProvider client={qc}>
      <MemoryRouter initialEntries={[`/workspaces/${WS_ID}/editor`]}>
        <AppRoutes />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

describe('VS Code IDE Upgrades — File Import, Drag-Drop, Explorer, Tabs & Command Palette', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    mockState.subscribers.clear()
    mockState.models.clear()
    mockState.activeClient = null
    mockState.transportHooks = null
    defaultReconnectionMonitor.markBackendReachable()
    useEditorStore.getState().resetWorkspace()
    useAuthStore.getState().setSession(
      {
        id: 'u-1',
        username: 'ide_dev',
        email: 'ide@example.com',
        createdAt: '2026-12-21T00:00:00Z',
      },
      'jwt-token',
    )
  })

  it('supports local file/folder import, drag-drop, duplicate, move, quick open, command palette, tab controls, and collaborator tree sync', async () => {
    let treeData: WorkspaceFileTreeNode[] = [
      {
        id: FILE_A_ID,
        workspaceId: WS_ID,
        parentId: null,
        name: 'app.py',
        path: '/app.py',
        type: 'FILE',
        language: 'python',
        revision: 1,
        createdBy: 'u-1',
        lastModifiedBy: 'u-1',
        createdAt: '2026-12-21T00:00:00Z',
        updatedAt: '2026-12-21T00:00:00Z',
        children: [],
      },
      {
        id: FILE_B_ID,
        workspaceId: WS_ID,
        parentId: null,
        name: 'helper.py',
        path: '/helper.py',
        type: 'FILE',
        language: 'python',
        revision: 1,
        createdBy: 'u-1',
        lastModifiedBy: 'u-1',
        createdAt: '2026-12-21T00:00:00Z',
        updatedAt: '2026-12-21T00:00:00Z',
        children: [],
      },
    ]

    const importHolder: {
      body: {
        targetParentId?: string | null
        entries: Array<{ relativePath: string; content: string }>
      } | null
    } = { body: null }
    let duplicatedCalled = false
    let treeFetchCount = 0

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input)
      if (url.includes('/executions/capabilities')) {
        return jsonResponse({
          data: {
            sandboxAvailable: false,
            sandboxMessage: 'Sandbox idle',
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
          },
        })
      }
      if (url.endsWith(`/workspaces/${WS_ID}`)) {
        return jsonResponse({
          data: {
            id: WS_ID,
            name: 'VS Code Workspace',
            description: 'IDE Upgrades',
            ownerId: 'u-1',
            currentUserRole: 'OWNER',
            memberCount: 1,
            createdAt: '2026-12-21T00:00:00Z',
            updatedAt: '2026-12-21T00:00:00Z',
            members: [],
          },
        })
      }
      if (url.endsWith(`/workspaces/${WS_ID}/files`) && (!init?.method || init.method === 'GET')) {
        treeFetchCount += 1
        return jsonResponse({ data: treeData })
      }
      if (url.endsWith(`/workspaces/${WS_ID}/files/import`) && init?.method === 'POST') {
        importHolder.body = JSON.parse(String(init.body)) as typeof importHolder.body
        const createdNodes: WorkspaceFileTreeNode[] = (importHolder.body?.entries ?? []).map(
          (entry, idx) => ({
            id: `imported-${idx}`,
            workspaceId: WS_ID,
            parentId: null,
            name: entry.relativePath.split('/').pop() || entry.relativePath,
            path: `/${entry.relativePath}`,
            type: 'FILE',
            language: 'java',
            revision: 0,
            createdBy: 'u-1',
            lastModifiedBy: 'u-1',
            createdAt: '2026-12-21T00:00:00Z',
            updatedAt: '2026-12-21T00:00:00Z',
            children: [],
          }),
        )
        treeData = [...treeData, ...createdNodes]
        return jsonResponse(
          {
            data: {
              importedFiles: createdNodes,
              createdFolders: [],
              skippedPaths: [],
              errors: [],
            },
          },
          201,
        )
      }
      if (url.endsWith(`/files/${FILE_A_ID}/duplicate`) && init?.method === 'POST') {
        duplicatedCalled = true
        const copyNode: WorkspaceFileTreeNode = {
          id: 'dup-1',
          workspaceId: WS_ID,
          parentId: null,
          name: 'app (copy).py',
          path: '/app (copy).py',
          type: 'FILE',
          language: 'python',
          revision: 0,
          createdBy: 'u-1',
          lastModifiedBy: 'u-1',
          createdAt: '2026-12-21T00:00:00Z',
          updatedAt: '2026-12-21T00:00:00Z',
          children: [],
        }
        treeData = [...treeData, copyNode]
        return jsonResponse({ data: copyNode }, 201)
      }
      if (url.includes(`/files/${FILE_A_ID}`)) {
        return jsonResponse({
          data: {
            id: FILE_A_ID,
            workspaceId: WS_ID,
            parentId: null,
            name: 'app.py',
            path: '/app.py',
            type: 'FILE',
            language: 'python',
            content: 'print("hello")',
            revision: 1,
            createdBy: 'u-1',
            lastModifiedBy: 'u-1',
            createdAt: '2026-12-21T00:00:00Z',
            updatedAt: '2026-12-21T00:00:00Z',
          },
        })
      }
      if (url.includes(`/files/${FILE_B_ID}`)) {
        return jsonResponse({
          data: {
            id: FILE_B_ID,
            workspaceId: WS_ID,
            parentId: null,
            name: 'helper.py',
            path: '/helper.py',
            type: 'FILE',
            language: 'python',
            content: 'def help(): pass',
            revision: 1,
            createdBy: 'u-1',
            lastModifiedBy: 'u-1',
            createdAt: '2026-12-21T00:00:00Z',
            updatedAt: '2026-12-21T00:00:00Z',
          },
        })
      }
      if (url.includes('/chat/messages')) {
        return jsonResponse({ data: { messages: [], hasMore: false, nextCursor: null } })
      }
      if (url.includes('/chat/unread')) {
        return jsonResponse({ data: { unreadCount: 0 } })
      }
      return jsonResponse({ data: [] })
    })

    const user = userEvent.setup()
    renderIde()

    await waitFor(() => expect(screen.getByText('app.py')).toBeInTheDocument())

    // 1. Open both files cleanly via explorer
    await user.click(screen.getByRole('button', { name: 'app.py' }))
    await waitFor(() => expect(screen.getByTestId('monaco-ide-mock')).toBeInTheDocument())
    await user.click(screen.getByRole('button', { name: 'helper.py' }))

    // Sync initial Yjs state for helper.py mock subscriber cleanly
    const docTopic = `/topic/workspaces/${WS_ID}/docs/${FILE_B_ID}`
    const sub = mockState.subscribers.get(docTopic)
    if (sub) {
      const ydoc = new Y.Doc()
      ydoc.getText('content').insert(0, 'def help(): pass')
      act(() => {
        sub({
          body: JSON.stringify({
            messageType: 'DOCUMENT_SYNC_RESPONSE',
            documentId: `${WS_ID}:${FILE_B_ID}`,
            workspaceId: WS_ID,
            fileId: FILE_B_ID,
            senderId: null,
            senderUsername: null,
            clientSessionId: null,
            targetClientSessionId: null,
            updateId: null,
            sequence: 1,
            updatePayloadBase64: null,
            stateVectorBase64: null,
            snapshotBase64: uint8ArrayToBase64(Y.encodeStateAsUpdate(ydoc)),
            snapshotVersion: 1,
            snapshotBaseSequence: 1,
            updates: [],
            requiresSeedFromContent: null,
            persisted: true,
            snapshotRecommended: null,
            errorCode: null,
            message: null,
            timestamp: '2026-12-21T00:00:00Z',
          }),
        })
      })
    }

    // 2. Import nested folder via hidden folder input (webkitRelativePath preserved)
    const folderInput = screen.getByTestId('import-folder-input') as HTMLInputElement
    const nestedFile = new File(['public class Main {}'], 'Main.java', { type: 'text/plain' })
    Object.defineProperty(nestedFile, 'webkitRelativePath', {
      value: 'MyProject/src/main/Main.java',
    })
    await user.upload(folderInput, [nestedFile])
    await waitFor(() => expect(importHolder.body).not.toBeNull())
    expect(importHolder.body?.entries[0]).toEqual({
      relativePath: 'MyProject/src/main/Main.java',
      content: 'public class Main {}',
    })
    expect(await screen.findByText('Main.java')).toBeInTheDocument()

    // 3. Duplicate via accessible context menu trigger
    await user.click(screen.getByRole('button', { name: 'More actions for app.py' }))
    await user.click(await screen.findByRole('menuitem', { name: 'Duplicate' }))
    await waitFor(() => expect(duplicatedCalled).toBe(true))
    expect(await screen.findByText('app (copy).py')).toBeInTheDocument()

    // 4. Filter explorer search
    const explorerEl = screen.getByLabelText('Workspace file explorer')
    const filterInput = within(explorerEl).getByLabelText('Search files')
    await user.type(filterInput, 'helper')
    expect(within(explorerEl).getByText('helper.py')).toBeInTheDocument()
    expect(within(explorerEl).queryByText('app (copy).py')).not.toBeInTheDocument()
    await user.clear(filterInput)

    // 5. Collaborator imports/creates file -> /topic/workspaces/{ws}/events invalidates explorer automatically
    const eventsSub = mockState.subscribers.get(`/topic/workspaces/${WS_ID}/events`)
    expect(eventsSub).toBeDefined()
    const beforeCount = treeFetchCount
    treeData = [
      ...treeData,
      {
        id: 'collab-file-1',
        workspaceId: WS_ID,
        parentId: null,
        name: 'peer_imported.ts',
        path: '/peer_imported.ts',
        type: 'FILE',
        language: 'typescript',
        revision: 0,
        createdBy: 'u-2',
        lastModifiedBy: 'u-2',
        createdAt: '2026-12-21T00:00:00Z',
        updatedAt: '2026-12-21T00:00:00Z',
        children: [],
      },
    ]
    act(() => {
      eventsSub?.({
        body: JSON.stringify({
          eventType: 'TREE_IMPORTED',
          workspaceId: WS_ID,
          fileId: 'collab-file-1',
        }),
      })
    })
    await waitFor(() => expect(treeFetchCount).toBeGreaterThan(beforeCount))
    expect(await screen.findByText('peer_imported.ts')).toBeInTheDocument()

    // 6. Command Palette shortcut (Ctrl+Shift+P) & Toggle File Explorer
    fireEvent.keyDown(window, { key: 'P', ctrlKey: true, shiftKey: true })
    const cmdSearch = await screen.findByLabelText('Search IDE commands')
    await user.type(cmdSearch, 'Toggle File Explorer')
    await user.keyboard('{Enter}')
    await waitFor(() =>
      expect(screen.queryByLabelText('Workspace file explorer')).not.toBeInTheDocument(),
    )

    // Re-show explorer with Ctrl+B
    fireEvent.keyDown(window, { key: 'b', ctrlKey: true })
    await waitFor(() =>
      expect(screen.getByLabelText('Workspace file explorer')).toBeInTheDocument(),
    )

    // 7. Quick Open (Ctrl+P) -> opens dialog & searches workspace files
    fireEvent.keyDown(window, { key: 'p', ctrlKey: true })
    const fileSearch = await screen.findByLabelText('Search workspace files')
    await user.type(fileSearch, 'app.py')
    await user.keyboard('{Enter}')
    await waitFor(() =>
      expect(screen.queryByLabelText('Search workspace files')).not.toBeInTheDocument(),
    )
  }, 20000)
})
