import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import {
  WebSocketClient,
  type StompTransportAdapter,
  type StompTransportHooks,
  type WsEnvelope,
} from '../websocket'
import * as Y from 'yjs'
import { base64ToUint8Array, uint8ArrayToBase64 } from '../utils/base64'
import { AppRoutes } from '../routes/AppRoutes'
import { useAuthStore } from '../store/authStore'
import { useEditorStore } from '../store/editorStore'

const mockState = vi.hoisted(() => ({
  transportHooks: null as StompTransportHooks | null,
  subscriber: null as ((msg: { body: string }) => void) | null,
  subscribers: new Map<string, (msg: { body: string }) => void>(),
  sentEnvelopes: [] as WsEnvelope[],
  publishedDestinations: [] as Array<{ destination: string; body: string }>,
  activeClient: null as WebSocketClient | null,
  models: new Map<
    string,
    {
      path: string
      value: string
      listeners: Array<(event: { changes: Array<{ rangeOffset: number; rangeLength: number; text: string }> }) => void>
    }
  >(),
}))

vi.mock('@monaco-editor/react', async () => {
  const React = await import('react')
  function MockMonacoEditor({
    path,
    language,
    onMount,
  }: {
    path?: string
    language?: string
    onMount?: (editor: unknown, monacoApi: unknown) => void
  }) {
    const [val, setVal] = React.useState('')
    const onMountRef = React.useRef(onMount)
    onMountRef.current = onMount

    React.useEffect(() => {
      if (!path) return
      if (!mockState.models.has(path)) {
        mockState.models.set(path, {
          path,
          value: '',
          listeners: [],
        })
      }
      const model = mockState.models.get(path)!
      setVal(model.value)

      const fakeModel = {
        _path: path,
        getValue: () => model.value,
        setValue: (next: string) => {
          model.value = next
          setVal(next)
        },
        getPositionAt: (offset: number) => {
          const lines = model.value.slice(0, offset).split('\n')
          return {
            lineNumber: lines.length,
            column: lines[lines.length - 1].length + 1,
          }
        },
        applyEdits: (edits: Array<{ range: { startColumn: number; endColumn: number }; text: string }>) => {
          for (const edit of edits) {
            const start = edit.range.startColumn - 1
            const end = edit.range.endColumn - 1
            model.value = model.value.slice(0, start) + edit.text + model.value.slice(end)
          }
          setVal(model.value)
        },
        onDidChangeContent: (
          listener: (event: {
            changes: Array<{ rangeOffset: number; rangeLength: number; text: string }>
          }) => void,
        ) => {
          model.listeners.push(listener)
          return {
            dispose: () => {
              model.listeners = model.listeners.filter((fn) => fn !== listener)
            },
          }
        },
      }
      const fakeEditor = {
        getModel: () => fakeModel,
        addCommand: vi.fn(),
      }
      const fakeMonaco = {
        KeyMod: { CtrlCmd: 2048 },
        KeyCode: { KeyS: 49 },
      }
      onMountRef.current?.(fakeEditor, fakeMonaco)
    }, [path])

    return (
      <textarea
        data-testid="monaco-editor-mock"
        data-language={language}
        value={val}
        onChange={(e) => {
          if (!path) return
          const model = mockState.models.get(path)
          if (!model) return
          const oldVal = model.value
          const nextVal = e.target.value
          model.value = nextVal
          setVal(nextVal)
          const change = nextVal.startsWith(oldVal)
            ? {
                rangeOffset: oldVal.length,
                rangeLength: 0,
                text: nextVal.slice(oldVal.length),
              }
            : { rangeOffset: 0, rangeLength: oldVal.length, text: nextVal }
          model.listeners.forEach((cb) => cb({ changes: [change] }))
        }}
      />
    )
  }
  return { default: MockMonacoEditor }
})

vi.mock('../websocket/WebSocketManager', () => ({
  webSocketManager: {
    getClient: () => {
      if (!mockState.activeClient) {
        let isActive = false
        let isConnected = false
        mockState.activeClient = new WebSocketClient({
          tokenProvider: async () => 'valid-jwt-token',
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
                if (dest === '/user/queue/ws') {
                  mockState.subscriber = callback
                }
                return {
                  id: `sub-${dest}`,
                  unsubscribe: () => {
                    mockState.subscribers.delete(dest)
                    if (dest === '/user/queue/ws') {
                      mockState.subscriber = null
                    }
                  },
                }
              },
              publish({ destination, body }) {
                mockState.publishedDestinations.push({ destination, body })
                if (destination === '/app/ws') {
                  mockState.sentEnvelopes.push(JSON.parse(body) as WsEnvelope)
                }
              },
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

const WORKSPACE_ID = '675000000000000000000010'
const FILE_ID = '675000000000000000000020'

function deliverServerEnvelope(env: Partial<WsEnvelope> & Pick<WsEnvelope, 'type'>) {
  mockState.subscriber?.({
    body: JSON.stringify({
      protocolVersion: 1,
      messageId: env.messageId ?? `srv-${Date.now()}-${Math.random()}`,
      type: env.type,
      roomId: env.roomId ?? WORKSPACE_ID,
      correlationId: env.correlationId ?? null,
      timestamp: env.timestamp ?? '2026-12-02T10:00:00Z',
      payload: env.payload ?? {},
    }),
  })
}

function jsonResponse(body: unknown, status = 200) {
  return new Response(
    JSON.stringify({
      success: status >= 200 && status < 300,
      message: 'ok',
      data: null,
      timestamp: '2026-12-02T10:00:00Z',
      ...(typeof body === 'object' && body !== null ? body : {}),
    }),
    {
      status,
      headers: { 'Content-Type': 'application/json' },
    },
  )
}

function renderEditorRoute() {
  const queryClient = new QueryClient({
    defaultOptions: {
      queries: { retry: false },
      mutations: { retry: false },
    },
  })

  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter initialEntries={[`/workspaces/${WORKSPACE_ID}/editor`]}>
        <AppRoutes />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

describe('Phase 10 Collaborative Code Editor Flow (Custom RGA + Phase 9 WS)', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    mockState.transportHooks = null
    mockState.subscriber = null
    mockState.subscribers.clear()
    mockState.sentEnvelopes = []
    mockState.publishedDestinations = []
    mockState.activeClient?.disconnect()
    mockState.activeClient = null
    mockState.models.clear()
    useEditorStore.getState().resetWorkspace()
    useAuthStore.getState().setSession(
      {
        id: 'user-1',
        username: 'alice_dev',
        email: 'alice@example.com',
        createdAt: '2026-12-01T10:00:00Z',
      },
      'valid-jwt-token',
    )
  })

  it('shows Access Denied when workspace authorization fails with 403', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async () =>
      jsonResponse({ message: 'You do not have access to this workspace' }, 403),
    )

    renderEditorRoute()

    await waitFor(
      () => {
        expect(screen.getByText('Access Denied')).toBeInTheDocument()
      },
      { timeout: 4000 },
    )
    expect(mockState.transportHooks).toBeNull()
  })

  it('synchronizes initial Yjs document via MonacoBinding, applies remote and local updates, saves converged text, and cleans up', async () => {
    const serverDoc = new Y.Doc()
    serverDoc.getText('content').insert(0, 'export const v = 1;')
    const seedSnapshotBase64 = uint8ArrayToBase64(Y.encodeStateAsUpdate(serverDoc))

    const treeData = [
      {
        id: '675000000000000000000030',
        workspaceId: WORKSPACE_ID,
        parentId: null,
        name: 'src',
        path: '/src',
        type: 'FOLDER',
        language: null,
        revision: 0,
        createdBy: 'user-1',
        lastModifiedBy: 'user-1',
        createdAt: '2026-12-01T10:00:00Z',
        updatedAt: '2026-12-01T10:00:00Z',
        children: [
          {
            id: FILE_ID,
            workspaceId: WORKSPACE_ID,
            parentId: '675000000000000000000030',
            name: 'App.tsx',
            path: '/src/App.tsx',
            type: 'FILE',
            language: 'typescript',
            revision: 1,
            createdBy: 'user-1',
            lastModifiedBy: 'user-1',
            createdAt: '2026-12-01T10:00:00Z',
            updatedAt: '2026-12-01T10:00:00Z',
            children: [],
          },
        ],
      },
    ]

    const fetchMock = vi
      .spyOn(globalThis, 'fetch')
      .mockImplementation(async (input, init) => {
        const url = String(input)
        const method = init?.method ?? 'GET'
        if (url.endsWith(`/workspaces/${WORKSPACE_ID}`) && method === 'GET') {
          return jsonResponse({
            data: {
              id: WORKSPACE_ID,
              name: 'Collab Studio',
              description: 'Phase 10 room',
              ownerId: 'user-1',
              currentUserRole: 'OWNER',
              memberCount: 1,
              createdAt: '2026-12-01T10:00:00Z',
              updatedAt: '2026-12-01T10:00:00Z',
              members: [],
            },
          })
        }
        if (url.endsWith(`/workspaces/${WORKSPACE_ID}/files`) && method === 'GET') {
          return jsonResponse({ data: treeData })
        }
        if (url.endsWith(`/files/${FILE_ID}`) && method === 'GET') {
          return jsonResponse({
            data: {
              ...treeData[0].children[0],
              content: 'export const v = 1;',
            },
          })
        }
        if (url.endsWith(`/files/${FILE_ID}/content`) && method === 'PUT') {
          const body = JSON.parse(String(init?.body)) as { content: string }
          return jsonResponse({
            data: {
              ...treeData[0].children[0],
              content: body.content,
              revision: 2,
            },
          })
        }
        return jsonResponse({ message: 'Unexpected route: ' + url }, 404)
      })

    const user = userEvent.setup()
    const { unmount } = renderEditorRoute()

    await waitFor(() => {
      expect(screen.getByText('Collab Studio')).toBeInTheDocument()
      expect(screen.getByText('src')).toBeInTheDocument()
    })

    // Deliver CONNECTION_ACK & ROOM_JOINED
    act(() => {
      deliverServerEnvelope({
        type: 'CONNECTION_ACK',
        roomId: null,
        payload: {
          connectionId: 'conn-a',
          userId: 'user-1',
          username: 'alice_dev',
          heartbeatIntervalMs: 15000,
          heartbeatTimeoutMs: 45000,
        },
      })
      deliverServerEnvelope({
        type: 'ROOM_JOINED',
        roomId: WORKSPACE_ID,
        payload: { roomId: WORKSPACE_ID, connectionId: 'conn-a' },
      })
    })

    // Open App.tsx -> client subscribes to /topic/workspaces/.../docs/... and publishes /join
    await user.click(screen.getByRole('button', { name: 'src' }))
    await user.click(screen.getByRole('button', { name: 'App.tsx' }))

    const docTopic = `/topic/workspaces/${WORKSPACE_ID}/docs/${FILE_ID}`
    const joinDest = `/app/workspaces/${WORKSPACE_ID}/crdt/${FILE_ID}/join`
    await waitFor(() => {
      expect(mockState.subscribers.has(docTopic)).toBe(true)
      expect(
        mockState.publishedDestinations.some((p) => p.destination === joinDest),
      ).toBe(true)
    })

    // Deliver DOCUMENT_SYNC_RESPONSE with server Yjs snapshot
    act(() => {
      mockState.subscribers.get(docTopic)?.({
        body: JSON.stringify({
          messageType: 'DOCUMENT_SYNC_RESPONSE',
          documentId: `${WORKSPACE_ID}:${FILE_ID}`,
          workspaceId: WORKSPACE_ID,
          fileId: FILE_ID,
          senderId: null,
          senderUsername: null,
          clientSessionId: null,
          targetClientSessionId: null,
          updateId: null,
          sequence: 19,
          updatePayloadBase64: null,
          stateVectorBase64: null,
          snapshotBase64: seedSnapshotBase64,
          snapshotVersion: 1,
          snapshotBaseSequence: 19,
          updates: [],
          requiresSeedFromContent: null,
          persisted: true,
          snapshotRecommended: null,
          errorCode: null,
          message: null,
          timestamp: '2026-12-02T10:00:00Z',
        }),
      })
    })

    await waitFor(() => {
      expect(screen.getByTestId('monaco-editor-mock')).toHaveValue(
        'export const v = 1;',
      )
      expect(screen.getByText('Synchronized')).toBeInTheDocument()
    })

    // Remote collaborator sends Yjs binary update built from synced state
    const bobPeer = new Y.Doc()
    Y.applyUpdate(bobPeer, base64ToUint8Array(seedSnapshotBase64))
    let remoteUpdateBase64 = ''
    bobPeer.on('update', (update: Uint8Array) => {
      remoteUpdateBase64 = uint8ArrayToBase64(update)
    })
    bobPeer.getText('content').insert(19, '//')
    bobPeer.destroy()
    serverDoc.destroy()

    act(() => {
      mockState.subscribers.get(docTopic)?.({
        body: JSON.stringify({
          messageType: 'DOCUMENT_UPDATE',
          documentId: `${WORKSPACE_ID}:${FILE_ID}`,
          workspaceId: WORKSPACE_ID,
          fileId: FILE_ID,
          senderId: 'user-2',
          senderUsername: 'bob_dev',
          clientSessionId: 'yjs-bob-remote',
          targetClientSessionId: null,
          updateId: 'remote-upd-1',
          sequence: 21,
          updatePayloadBase64: remoteUpdateBase64,
          stateVectorBase64: null,
          snapshotBase64: null,
          snapshotVersion: null,
          snapshotBaseSequence: null,
          updates: null,
          requiresSeedFromContent: null,
          persisted: true,
          snapshotRecommended: null,
          errorCode: null,
          message: null,
          timestamp: '2026-12-02T10:00:01Z',
        }),
      })
    })

    await waitFor(() => {
      expect(screen.getByTestId('monaco-editor-mock')).toHaveValue(
        'export const v = 1;//',
      )
    })

    // Local user types '!' -> Yjs batches -> sends /update -> ACK marks synchronized -> Save persists
    const updateDest = `/app/workspaces/${WORKSPACE_ID}/crdt/${FILE_ID}/update`
    const updatesBefore = mockState.publishedDestinations.filter(
      (p) => p.destination === updateDest,
    ).length
    await user.type(screen.getByTestId('monaco-editor-mock'), '!')

    await waitFor(() => {
      const sentUpdates = mockState.publishedDestinations.filter(
        (p) => p.destination === updateDest,
      )
      expect(sentUpdates.length).toBe(updatesBefore + 1)
    })

    const lastPublished = mockState.publishedDestinations
      .filter((p) => p.destination === updateDest)
      .pop()!
    const parsedUpdate = JSON.parse(lastPublished.body) as {
      updateId: string
      clientSessionId: string
    }

    act(() => {
      mockState.subscribers.get(docTopic)?.({
        body: JSON.stringify({
          messageType: 'DOCUMENT_SYNC_COMPLETE',
          documentId: `${WORKSPACE_ID}:${FILE_ID}`,
          workspaceId: WORKSPACE_ID,
          fileId: FILE_ID,
          senderId: null,
          senderUsername: null,
          clientSessionId: null,
          targetClientSessionId: parsedUpdate.clientSessionId,
          updateId: parsedUpdate.updateId,
          sequence: 22,
          updatePayloadBase64: null,
          stateVectorBase64: null,
          snapshotBase64: null,
          snapshotVersion: 1,
          snapshotBaseSequence: null,
          updates: null,
          requiresSeedFromContent: null,
          persisted: true,
          snapshotRecommended: false,
          errorCode: null,
          message: null,
          timestamp: '2026-12-02T10:00:02Z',
        }),
      })
    })

    await user.click(screen.getByRole('button', { name: 'Save' }))
    await waitFor(() => {
      expect(fetchMock).toHaveBeenCalledWith(
        expect.stringContaining(`/files/${FILE_ID}/content`),
        expect.objectContaining({
          method: 'PUT',
          body: JSON.stringify({ content: 'export const v = 1;//!' }),
        }),
      )
      expect(screen.getByText('Saved')).toBeInTheDocument()
    })

    unmount()
  }, 15000)
})
