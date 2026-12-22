import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { useState } from 'react'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import * as Y from 'yjs'
import { uint8ArrayToBase64 } from '../../utils/base64'
import { AppRoutes } from '../../routes/AppRoutes'
import { useAuthStore } from '../../store/authStore'
import { useEditorStore } from '../../store/editorStore'
import {
  WebSocketClient,
  type StompTransportAdapter,
  type StompTransportHooks,
  type WsEnvelope,
} from '../../websocket'
import { useWorkspaceChat } from '../useWorkspaceChat'
import { WorkspaceChatPanel } from '../../components/chat/WorkspaceChatPanel'

const mockState = vi.hoisted(() => ({
  transportHooks: null as StompTransportHooks | null,
  subscriber: null as ((frame: { body: string }) => void) | null,
  subscribers: new Map<string, (frame: { body: string }) => void>(),
  sentEnvelopes: [] as WsEnvelope[],
  publishedDestinations: [] as Array<{ destination: string; body: string }>,
  activeClient: null as WebSocketClient | null,
  models: new Map<string, { value: string; listeners: Set<(ev: unknown) => void> }>(),
}))

vi.mock('@monaco-editor/react', async () => {
  const React = await import('react')
  function MockMonacoEditor({
    path,
    defaultValue = '',
    language,
    onMount,
  }: {
    path?: string
    defaultValue?: string
    language?: string
    onMount?: (editor: unknown, monaco: unknown) => void
  }) {
    const [val, setVal] = React.useState(defaultValue)
    const onMountRef = React.useRef(onMount)

    React.useEffect(() => {
      onMountRef.current = onMount
    }, [onMount])

    React.useEffect(() => {
      if (!path) return
      let model = mockState.models.get(path)
      if (!model) {
        model = { value: defaultValue, listeners: new Set() }
        mockState.models.set(path, model)
      }
      setVal(model.value)
      const currentModel = model
      const fakeEditor = {
        getModel: () => ({
          getValue: () => currentModel.value,
          setValue: (v: string) => {
            currentModel.value = v
            setVal(v)
          },
          getPositionAt: (offset: number) => {
            const lines = currentModel.value.slice(0, offset).split('\n')
            return {
              lineNumber: lines.length,
              column: lines[lines.length - 1].length + 1,
            }
          },
          getOffsetAt: () => currentModel.value.length,
          getValueInRange: () => '',
          applyEdits: (edits: Array<{ range: { startColumn: number; endColumn: number }; text: string }>) => {
            for (const edit of edits) {
              const start = edit.range.startColumn - 1
              const end = edit.range.endColumn - 1
              currentModel.value = currentModel.value.slice(0, start) + edit.text + currentModel.value.slice(end)
            }
            setVal(currentModel.value)
          },
          onDidChangeContent: (cb: (ev: unknown) => void) => {
            currentModel.listeners.add(cb)
            return {
              dispose: () => currentModel.listeners.delete(cb),
            }
          },
          getFullModelRange: () => ({ startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 1 }),
        }),
        addCommand: vi.fn(),
        getPosition: () => ({ lineNumber: 1, column: 1 }),
        getSelection: () => null,
        onDidChangeCursorPosition: () => ({ dispose: () => {} }),
        onDidChangeCursorSelection: () => ({ dispose: () => {} }),
        deltaDecorations: () => [],
      }
      const fakeMonaco = {
        KeyMod: { CtrlCmd: 2048 },
        KeyCode: { KeyS: 49 },
        Range: class {
          startLineNumber: number
          startColumn: number
          endLineNumber: number
          endColumn: number
          constructor(
            startLineNumber: number,
            startColumn: number,
            endLineNumber: number,
            endColumn: number,
          ) {
            this.startLineNumber = startLineNumber
            this.startColumn = startColumn
            this.endLineNumber = endLineNumber
            this.endColumn = endColumn
          }
        },
        editor: { TrackedRangeStickiness: { NeverGrowsWhenTypingAtEdges: 1 } },
      }
      onMountRef.current?.(fakeEditor, fakeMonaco)
    }, [path, defaultValue])

    return (
      <textarea
        data-testid="monaco-editor-mock"
        data-language={language}
        value={val}
        onChange={() => {}}
      />
    )
  }
  return { default: MockMonacoEditor }
})

vi.mock('../../websocket/WebSocketManager', () => ({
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
  act(() => {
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

function createStandaloneWsClient(): WebSocketClient {
  let active = false
  let connected = false
  return new WebSocketClient({
    tokenProvider: async () => 'valid-jwt-token',
    transportFactory: (_cfg, hooks) => {
      mockState.transportHooks = hooks
      return {
        get active() {
          return active
        },
        get connected() {
          return connected
        },
        connectHeaders: {},
        activate() {
          active = true
          connected = true
          hooks.onConnect()
        },
        async deactivate() {
          active = false
          connected = false
        },
        subscribe(_dest, callback) {
          mockState.subscriber = callback
          return {
            id: 'standalone-sub',
            unsubscribe: () => {
              mockState.subscriber = null
            },
          }
        },
        publish({ body }) {
          mockState.sentEnvelopes.push(JSON.parse(body) as WsEnvelope)
        },
      }
    },
  })
}

function StandaloneChatHarness({
  wsClient,
  chatOpenInitially = true,
  canModerate = false,
}: {
  wsClient: WebSocketClient
  chatOpenInitially?: boolean
  canModerate?: boolean
}) {
  const [chatOpen, setChatOpen] = useState(chatOpenInitially)
  const [isNearBottom, setIsNearBottom] = useState(true)
  const chat = useWorkspaceChat({
    workspaceId: WORKSPACE_ID,
    currentUserId: 'user-1',
    currentUsername: 'alice_dev',
    chatOpen,
    isNearBottom,
    wsClient,
  })

  return (
    <div>
      <button type="button" onClick={() => setChatOpen((o) => !o)}>
        Toggle
      </button>
      <span data-testid="harness-unread">{chat.unreadCount}</span>
      {chat.notification && (
        <div data-testid="harness-notif">{chat.notification.preview}</div>
      )}
      {chatOpen && (
        <WorkspaceChatPanel
          workspaceName="Alpha Workspace"
          participantCount={2}
          currentUserId="user-1"
          canModerate={canModerate}
          connectionStatus="connected"
          messages={chat.messages}
          hasMore={chat.hasMore}
          isLoadingInitial={chat.isLoadingInitial}
          isLoadingOlder={chat.isLoadingOlder}
          historyError={chat.historyError}
          actionError={chat.actionError}
          typingUsers={chat.typingUsers}
          onClose={() => setChatOpen(false)}
          onRetryHistory={() => void chat.reloadHistory()}
          onLoadOlder={() => void chat.loadOlderMessages()}
          onSendMessage={chat.sendMessage}
          onRetryMessage={chat.retryMessage}
          onEditMessage={chat.editMessage}
          onDeleteMessage={chat.deleteMessage}
          onTypingChange={chat.emitTypingStatus}
          onNearBottomChange={setIsNearBottom}
        />
      )}
    </div>
  )
}

describe('Phase 17 Collaborative Chat UI & Integration', () => {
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

  it('integrates into WorkspaceEditorPage, shows unread badge & notifications when closed, and never touches editor content', async () => {
    const serverDoc = new Y.Doc()
    serverDoc.getText('content').insert(0, 'const untouched = true;')
    const seedSnapshotBase64 = uint8ArrayToBase64(Y.encodeStateAsUpdate(serverDoc))
    serverDoc.destroy()

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = typeof input === 'string' ? input : input.toString()
      if (url.endsWith(`/api/v1/workspaces/${WORKSPACE_ID}`)) {
        return jsonResponse({
          data: {
            id: WORKSPACE_ID,
            name: 'Alpha Chat Room',
            description: 'Workspace',
            ownerId: 'user-1',
            currentUserRole: 'OWNER',
            memberCount: 2,
            members: [
              { userId: 'user-1', username: 'alice_dev', email: 'alice@example.com', role: 'OWNER', joinedAt: '2026-12-01T10:00:00Z' },
              { userId: 'user-2', username: 'bob_dev', email: 'bob@example.com', role: 'MEMBER', joinedAt: '2026-12-01T10:00:00Z' },
            ],
            createdAt: '2026-12-01T10:00:00Z',
            updatedAt: '2026-12-01T10:00:00Z',
          },
        })
      }
      if (url.endsWith(`/api/v1/workspaces/${WORKSPACE_ID}/files`)) {
        return jsonResponse({
          data: [
            {
              id: FILE_ID,
              workspaceId: WORKSPACE_ID,
              parentId: null,
              name: 'App.tsx',
              path: '/App.tsx',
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
        })
      }
      if (url.endsWith(`/files/${FILE_ID}`)) {
        return jsonResponse({
          data: {
            id: FILE_ID,
            workspaceId: WORKSPACE_ID,
            parentId: null,
            name: 'App.tsx',
            path: '/App.tsx',
            type: 'FILE',
            language: 'typescript',
            content: 'const untouched = true;',
            revision: 1,
            createdBy: 'user-1',
            lastModifiedBy: 'user-1',
            createdAt: '2026-12-01T10:00:00Z',
            updatedAt: '2026-12-01T10:00:00Z',
            children: [],
          },
        })
      }
      if (url.includes(`/files/${FILE_ID}/content`)) {
        return jsonResponse({ data: { fileId: FILE_ID, content: 'const untouched = true;', revision: 1 } })
      }
      if (url.includes(`/documents/${FILE_ID}/crdt-state`)) {
        return jsonResponse({ data: { documentId: FILE_ID, snapshotJson: '{}', elementCount: 23, activeCount: 23 } })
      }
      if (url.includes('/executions/capabilities') || url.includes('/execution/capabilities')) {
        return jsonResponse({ data: { sandboxAvailable: false, message: 'Mocked', languages: [] } })
      }
      if (url.includes(`/workspaces/${WORKSPACE_ID}/chat/messages`)) {
        return jsonResponse({
          data: {
            workspaceId: WORKSPACE_ID,
            messages: [],
            hasMore: false,
            nextCursorCreatedAt: null,
            nextCursorMessageId: null,
            unreadCount: 0,
            lastReadMessageId: null,
            lastReadCreatedAt: null,
          },
        })
      }
      if (url.includes(`/workspaces/${WORKSPACE_ID}/chat/read`)) {
        return jsonResponse({
          data: { workspaceId: WORKSPACE_ID, unreadCount: 0, lastReadMessageId: '675000000000000000000901', lastReadCreatedAt: '2026-12-02T10:01:00Z' },
        })
      }
      return jsonResponse({ message: 'Unexpected route: ' + url }, 404)
    })

    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    render(
      <QueryClientProvider client={queryClient}>
        <MemoryRouter initialEntries={[`/workspaces/${WORKSPACE_ID}/editor`]}>
          <AppRoutes />
        </MemoryRouter>
      </QueryClientProvider>,
    )

    await waitFor(() => expect(screen.getByText('Alpha Chat Room')).toBeInTheDocument(), { timeout: 4000 })
    await waitFor(() => expect(mockState.sentEnvelopes.some((e) => e.type === 'CONNECTED')).toBe(true))

    deliverServerEnvelope({ type: 'CONNECTION_ACK', payload: { connectionId: 'conn-a', userId: 'user-1', heartbeatIntervalMs: 15000 } })
    deliverServerEnvelope({ type: 'ROOM_JOINED', payload: { roomId: WORKSPACE_ID, participants: ['user-1', 'user-2'], activeUsers: [] } })

    const docTopic = `/topic/workspaces/${WORKSPACE_ID}/docs/${FILE_ID}`
    const joinDest = `/app/workspaces/${WORKSPACE_ID}/crdt/${FILE_ID}/join`
    const updateDest = `/app/workspaces/${WORKSPACE_ID}/crdt/${FILE_ID}/update`
    fireEvent.click(await screen.findByRole('button', { name: 'App.tsx' }))
    await waitFor(() => expect(screen.getByTestId('monaco-editor-mock')).toBeInTheDocument())
    await waitFor(() =>
      expect(mockState.publishedDestinations.some((p) => p.destination === joinDest)).toBe(true),
    )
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
          sequence: 23,
          updatePayloadBase64: null,
          stateVectorBase64: null,
          snapshotBase64: seedSnapshotBase64,
          snapshotVersion: 1,
          snapshotBaseSequence: 23,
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

    // Remote collaborator sends message while chat is closed -> badge + notification banner appear
    deliverServerEnvelope({
      type: 'CHAT_MESSAGE_CREATED',
      payload: {
        workspaceId: WORKSPACE_ID,
        message: {
          id: '675000000000000000000901',
          workspaceId: WORKSPACE_ID,
          senderId: 'user-2',
          senderName: 'bob_dev',
          content: 'Check the edge case in App.tsx!',
          messageType: 'TEXT',
          language: null,
          parentMessageId: null,
          parentPreviewSender: null,
          parentPreviewSnippet: null,
          clientMessageId: 'bob-msg-1',
          createdAt: '2026-12-02T10:01:00Z',
          updatedAt: '2026-12-02T10:01:00Z',
          edited: false,
          deleted: false,
        },
      },
    })

    expect(await screen.findByTestId('chat-unread-badge')).toHaveTextContent('1')
    expect(screen.getByTestId('chat-notification-banner')).toHaveTextContent('bob_dev')

    // Click Chat button to open panel -> badge & banner clear
    fireEvent.click(screen.getByTitle('Toggle workspace chat'))
    expect(await screen.findByText('Check the edge case in App.tsx!')).toBeInTheDocument()
    await waitFor(() => {
      expect(screen.queryByTestId('chat-unread-badge')).not.toBeInTheDocument()
      expect(screen.queryByTestId('chat-notification-banner')).not.toBeInTheDocument()
    })

    // Share a Java snippet in chat -> must not mutate Monaco editor or emit Yjs updates
    const docOpsBefore = mockState.publishedDestinations.filter((p) => p.destination === updateDest).length
    fireEvent.click(screen.getByRole('button', { name: /Snippet/i }))
    fireEvent.change(screen.getByLabelText('Snippet language'), { target: { value: 'java' } })
    fireEvent.change(screen.getByLabelText('Code snippet input'), {
      target: { value: 'public class Main {\n    // keep indent\n}' },
    })
    fireEvent.click(screen.getByRole('button', { name: /^Send$/i }))

    const chatSent = mockState.sentEnvelopes.find((e) => e.type === 'CHAT_MESSAGE')
    expect(chatSent?.payload).toMatchObject({
      messageType: 'CODE_SNIPPET',
      language: 'java',
      content: 'public class Main {\n    // keep indent\n}',
    })
    expect((screen.getByTestId('monaco-editor-mock') as HTMLTextAreaElement).value).toBe('const untouched = true;')
    expect(mockState.publishedDestinations.filter((p) => p.destination === updateDest).length).toBe(docOpsBefore)
  })

  it('handles loading error retry, delivery ACK, failed retry with same clientMessageId, edit, soft delete, XSS safety, typing, and reconnect catch-up', async () => {
    const wsClient = createStandaloneWsClient()
    wsClient.connect()
    wsClient.joinRoom(WORKSPACE_ID)
    deliverServerEnvelope({ type: 'CONNECTION_ACK', payload: { connectionId: 'conn-1', userId: 'user-1' } })
    deliverServerEnvelope({ type: 'ROOM_JOINED', payload: { roomId: WORKSPACE_ID, participants: ['user-1', 'user-2'], activeUsers: [] } })

    let historyCalls = 0
    const patchMock = vi.fn()
    const deleteMock = vi.fn()

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = typeof input === 'string' ? input : input.toString()
      const method = init?.method ?? 'GET'
      if (url.includes('/chat/messages') && method === 'GET') {
        historyCalls += 1
        if (historyCalls === 1) {
          return jsonResponse({ message: 'MongoDB temporarily unreachable' }, 503)
        }
        return jsonResponse({
          data: {
            workspaceId: WORKSPACE_ID,
            messages: [
              {
                id: '675000000000000000000801',
                workspaceId: WORKSPACE_ID,
                senderId: 'user-2',
                senderName: 'bob_dev',
                content: '<img src=x onerror="alert(1)"><script>window.__xss=1</script>',
                messageType: 'TEXT',
                language: null,
                parentMessageId: null,
                parentPreviewSender: null,
                parentPreviewSnippet: null,
                clientMessageId: 'bob-xss-1',
                createdAt: '2026-12-02T09:59:00Z',
                updatedAt: '2026-12-02T09:59:00Z',
                edited: false,
                deleted: false,
              },
            ],
            hasMore: false,
            nextCursorCreatedAt: null,
            nextCursorMessageId: null,
            unreadCount: 0,
            lastReadMessageId: null,
            lastReadCreatedAt: null,
          },
        })
      }
      if (url.includes('/chat/messages/675000000000000000000802') && method === 'PATCH') {
        const body = JSON.parse(String(init?.body ?? '{}')) as { content: string }
        patchMock(body)
        return jsonResponse({
          data: {
            id: '675000000000000000000802',
            workspaceId: WORKSPACE_ID,
            senderId: 'user-1',
            senderName: 'alice_dev',
            content: body.content,
            messageType: 'TEXT',
            language: null,
            parentMessageId: '675000000000000000000801',
            parentPreviewSender: 'bob_dev',
            parentPreviewSnippet: '<img src=x onerror="alert(1)"><script>window.__xss=1</script>',
            clientMessageId: 'cid-retry-test',
            createdAt: '2026-12-02T10:00:00Z',
            updatedAt: '2026-12-02T10:00:10Z',
            edited: true,
            deleted: false,
          },
        })
      }
      if (url.includes('/chat/messages/675000000000000000000802') && method === 'DELETE') {
        deleteMock()
        return jsonResponse({
          data: {
            id: '675000000000000000000802',
            workspaceId: WORKSPACE_ID,
            senderId: 'user-1',
            senderName: 'alice_dev',
            content: 'This message was deleted',
            messageType: 'TEXT',
            language: null,
            parentMessageId: null,
            parentPreviewSender: null,
            parentPreviewSnippet: null,
            clientMessageId: 'cid-retry-test',
            createdAt: '2026-12-02T10:00:00Z',
            updatedAt: '2026-12-02T10:00:20Z',
            edited: true,
            deleted: true,
          },
        })
      }
      return jsonResponse({ data: { workspaceId: WORKSPACE_ID, unreadCount: 0, lastReadMessageId: null, lastReadCreatedAt: null } })
    })

    const writeTextSpy = vi.fn().mockResolvedValue(undefined)
    Object.assign(navigator, { clipboard: { writeText: writeTextSpy } })

    const { container } = render(<StandaloneChatHarness wsClient={wsClient} />)

    // First load fails cleanly with Retry button -> retry succeeds & renders XSS string as inert text
    expect(await screen.findByText('MongoDB temporarily unreachable')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: /Retry/i }))

    const xssMsg = await screen.findByTestId('chat-message-675000000000000000000801')
    expect(xssMsg).toHaveTextContent('<img src=x onerror="alert(1)"><script>window.__xss=1</script>')
    expect(container.querySelectorAll('img, script')).toHaveLength(0)

    // Typing indicator from collaborator appears & clears
    deliverServerEnvelope({
      type: 'CHAT_TYPING',
      payload: { workspaceId: WORKSPACE_ID, userId: 'user-2', username: 'bob_dev', typing: true, expiresAt: new Date(Date.now() + 5000).toISOString() },
    })
    expect(await screen.findByText('bob_dev is typing...')).toBeInTheDocument()
    deliverServerEnvelope({
      type: 'CHAT_TYPING',
      payload: { workspaceId: WORKSPACE_ID, userId: 'user-2', username: 'bob_dev', typing: false, expiresAt: new Date().toISOString() },
    })
    await waitFor(() => expect(screen.queryByText('bob_dev is typing...')).not.toBeInTheDocument())

    // Reply to Bob + Shift+Enter inserts newline without sending + Enter submits optimistically
    fireEvent.click(within(xssMsg).getByRole('button', { name: /Reply to message/i }))
    expect(screen.getByText(/Replying to/i)).toBeInTheDocument()

    const input = screen.getByLabelText('Chat message input')
    fireEvent.keyDown(input, { key: 'Enter', shiftKey: true })
    expect(mockState.sentEnvelopes.filter((e) => e.type === 'CHAT_MESSAGE')).toHaveLength(0)

    fireEvent.change(input, { target: { value: 'Safe reply text' } })
    fireEvent.keyDown(input, { key: 'Enter', shiftKey: false })

    expect(await screen.findByText('Sending...')).toBeInTheDocument()
    const firstAttempt = mockState.sentEnvelopes.find((e) => e.type === 'CHAT_MESSAGE')!
    const clientMsgId = String((firstAttempt.payload as Record<string, unknown>).clientMessageId)
    expect((firstAttempt.payload as Record<string, unknown>).parentMessageId).toBe('675000000000000000000801')

    // Simulate failed persistence ACK -> message shows Retry button -> Retry keeps same clientMessageId
    deliverServerEnvelope({
      type: 'CHAT_DELIVERY_ACK',
      payload: {
        workspaceId: WORKSPACE_ID,
        clientMessageId: clientMsgId,
        status: 'PERSISTENCE_FAILED',
        persisted: false,
        note: 'Mongo write timeout',
      },
    })
    expect(await screen.findByText('Mongo write timeout')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: /Retry/i }))

    const retryAttempts = mockState.sentEnvelopes.filter((e) => e.type === 'CHAT_MESSAGE')
    expect(retryAttempts).toHaveLength(2)
    expect((retryAttempts[1].payload as Record<string, unknown>).clientMessageId).toBe(clientMsgId)

    // Durable ACK confirms message -> transitions to PERSISTED and supports Edit + Delete
    deliverServerEnvelope({
      type: 'CHAT_DELIVERY_ACK',
      payload: {
        workspaceId: WORKSPACE_ID,
        clientMessageId: clientMsgId,
        status: 'PERSISTED',
        persisted: true,
        message: {
          id: '675000000000000000000802',
          workspaceId: WORKSPACE_ID,
          senderId: 'user-1',
          senderName: 'alice_dev',
          content: 'Safe reply text',
          messageType: 'TEXT',
          language: null,
          parentMessageId: '675000000000000000000801',
          parentPreviewSender: 'bob_dev',
          parentPreviewSnippet: '<img src=x onerror="alert(1)"><script>window.__xss=1</script>',
          clientMessageId: clientMsgId,
          createdAt: '2026-12-02T10:00:00Z',
          updatedAt: '2026-12-02T10:00:00Z',
          edited: false,
          deleted: false,
        },
      },
    })

    const ownBubble = await screen.findByTestId('chat-message-675000000000000000000802')
    fireEvent.click(within(ownBubble).getByRole('button', { name: /Edit message/i }))
    fireEvent.change(screen.getByLabelText('Edit chat message'), { target: { value: 'Edited reply text' } })
    fireEvent.click(screen.getByRole('button', { name: /^Save$/i }))

    await waitFor(() => expect(patchMock).toHaveBeenCalledWith({ content: 'Edited reply text' }))
    expect(await screen.findByText(/\(edited\)/)).toBeInTheDocument()

    fireEvent.click(within(screen.getByTestId('chat-message-675000000000000000000802')).getByRole('button', { name: /Delete message/i }))
    await waitFor(() => expect(deleteMock).toHaveBeenCalledTimes(1))
    expect(await screen.findByText('This message was deleted')).toBeInTheDocument()

    // Reconnect triggers history sync without duplicating existing messages
    const callsBeforeReconnect = historyCalls
    mockState.transportHooks?.onWebSocketClose()
    mockState.transportHooks?.onConnect()
    deliverServerEnvelope({ type: 'ROOM_JOINED', payload: { roomId: WORKSPACE_ID, participants: ['user-1'], activeUsers: [] } })
    await waitFor(() => expect(historyCalls).toBeGreaterThan(callsBeforeReconnect))
    expect(screen.getAllByTestId('chat-message-675000000000000000000801')).toHaveLength(1)
  })
})
