import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import * as Y from 'yjs'
import { uint8ArrayToBase64 } from '../../utils/base64'
import { defaultReconnectionMonitor } from '../../offline'
import { AppRoutes } from '../../routes/AppRoutes'
import { useAuthStore } from '../../store/authStore'
import { useEditorStore } from '../../store/editorStore'
import type { ExecutionCapabilities, ExecutionResult } from '../../types/execution'
import {
  WebSocketClient,
  type StompTransportAdapter,
  type StompTransportHooks,
  type WsEnvelope,
} from '../../websocket'

const mockState = vi.hoisted(() => ({
  transportHooks: null as StompTransportHooks | null,
  subscriber: null as ((msg: { body: string }) => void) | null,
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
      const existing = mockState.models.get(path) ?? { value: 'public class Main {}' }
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

    return <textarea readOnly data-testid="monaco-live-editor" value={path ?? ''} />
  }

  function MockDiffEditor() {
    return <div data-testid="monaco-diff-editor" />
  }

  return { default: MockEditor, DiffEditor: MockDiffEditor }
})

vi.mock('../../websocket/WebSocketManager', () => ({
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
              get active() { return isActive },
              get connected() { return isConnected },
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

const WS_ID = '675000000000000000000301'
const JAVA_FILE_ID = '675000000000000000000401'
const PY_FILE_ID = '675000000000000000000402'

function jsonResponse(body: unknown, status = 200) {
  return new Response(
    JSON.stringify({
      success: status >= 200 && status < 300,
      message: status >= 200 && status < 300 ? 'OK' : 'Error',
      data: null,
      timestamp: '2026-12-03T00:00:00Z',
      ...(typeof body === 'object' && body !== null ? body : {}),
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  )
}

function renderEditor() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <QueryClientProvider client={qc}>
      <MemoryRouter initialEntries={[`/workspaces/${WS_ID}/editor`]}>
        <AppRoutes />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

describe('Phase 16 Code Execution Engine Frontend UI', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    defaultReconnectionMonitor.markBackendReachable()
    mockState.transportHooks = null
    mockState.subscriber = null
    mockState.activeClient?.disconnect()
    mockState.activeClient = null
    mockState.models.clear()
    useEditorStore.getState().resetWorkspace()
    useAuthStore.getState().setSession(
      {
        id: 'u-1',
        username: 'alice_dev',
        email: 'alice@example.com',
        createdAt: '2026-12-03T00:00:00Z',
      },
      'jwt-token',
    )
  })

  it('supports verified languages, stdin, output, compilation/runtime/timeout errors, cancellation, and per-file isolation', async () => {
    const capsAvailable = true
    let scenario: 'completed' | 'compile_error' | 'runtime_error' | 'timeout' | 'cancellable' = 'completed'
    let pollStep = 0
    const submittedHolder: {
      payload: Record<string, unknown> | null
      submitCount: number
    } = { payload: null, submitCount: 0 }
    let cancelCalled = false

    const makeCaps = (available: boolean): ExecutionCapabilities => ({
      sandboxAvailable: available,
      sandboxStatus: available ? 'READY' : 'PROVIDER_UNAVAILABLE',
      sandboxMessage: available
        ? 'OnlineCompiler execution provider is ready.'
        : 'Code execution provider is unavailable.',
      interactiveStdinSupported: false,
      provider: 'onlinecompiler',
      limits: {
        maxExecutionTimeMs: 10000,
        maxCompileTimeMs: 10000,
        maxSourceBytes: 102400,
        maxStdinBytes: 32768,
        maxOutputBytes: 1048576,
        maxMemoryMb: 512,
      },
      languages: [
        {
          id: 'java',
          label: 'Java',
          fileExtension: '.java',
          compiles: true,
          stdinSupported: true,
          available,
          memoryLimitMb: 512,
          unavailableReason: available ? null : 'Provider unavailable',
        },
        {
          id: 'python',
          label: 'Python',
          fileExtension: '.py',
          compiles: false,
          stdinSupported: true,
          available,
          memoryLimitMb: 256,
          unavailableReason: available ? null : 'Provider unavailable',
        },
      ],
    })

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input)
      if (url.includes('/executions/capabilities')) {
        return jsonResponse({ data: makeCaps(capsAvailable) })
      }
      if (url.includes('/executions/history')) {
        return jsonResponse({ data: [] })
      }
      if (url.endsWith('/executions') && init?.method === 'POST') {
        const parsed = JSON.parse(String(init.body)) as Record<string, unknown>
        submittedHolder.payload = parsed
        submittedHolder.submitCount += 1
        pollStep = 0
        const queued: ExecutionResult = {
          executionId: 'exec-1',
          workspaceId: WS_ID,
          fileId: JAVA_FILE_ID,
          status: 'QUEUED',
          language: String(parsed.language),
          stdout: '',
          stderr: '',
          compileOutput: '',
          exitCode: null,
          executionTimeMs: 0,
          timedOut: false,
          outputTruncated: false,
          errorMessage: null,
          createdAt: '2026-12-03T00:00:00Z',
          completedAt: null,
        }
        return jsonResponse({ data: queued }, 202)
      }
      if (url.endsWith('/executions/exec-1/cancel') && init?.method === 'POST') {
        cancelCalled = true
        const cancelled: ExecutionResult = {
          executionId: 'exec-1',
          workspaceId: WS_ID,
          fileId: JAVA_FILE_ID,
          status: 'CANCELLED',
          language: 'java',
          stdout: '',
          stderr: '',
          compileOutput: '',
          exitCode: -1,
          executionTimeMs: 42,
          timedOut: false,
          outputTruncated: false,
          errorMessage: 'Execution cancelled by user.',
          createdAt: '2026-12-03T00:00:00Z',
          completedAt: '2026-12-03T00:00:01Z',
        }
        return jsonResponse({ data: cancelled })
      }
      if (url.endsWith('/executions/exec-1')) {
        pollStep += 1
        if (scenario === 'cancellable') {
          const running: ExecutionResult = {
            executionId: 'exec-1',
            workspaceId: WS_ID,
            fileId: JAVA_FILE_ID,
            status: 'RUNNING',
            language: 'java',
            stdout: '',
            stderr: '',
            compileOutput: '',
            exitCode: null,
            executionTimeMs: 0,
            timedOut: false,
            outputTruncated: false,
            errorMessage: null,
            createdAt: '2026-12-03T00:00:00Z',
            completedAt: null,
          }
          return jsonResponse({ data: running })
        }
        if (pollStep === 1) {
          const compiling: ExecutionResult = {
            executionId: 'exec-1',
            workspaceId: WS_ID,
            fileId: JAVA_FILE_ID,
            status: 'COMPILING',
            language: 'java',
            stdout: '',
            stderr: '',
            compileOutput: '',
            exitCode: null,
            executionTimeMs: 0,
            timedOut: false,
            outputTruncated: false,
            errorMessage: null,
            createdAt: '2026-12-03T00:00:00Z',
            completedAt: null,
          }
          return jsonResponse({ data: compiling })
        }
        if (scenario === 'compile_error') {
          return jsonResponse({
            data: {
              executionId: 'exec-1',
              workspaceId: WS_ID,
              fileId: JAVA_FILE_ID,
              status: 'COMPILATION_ERROR',
              language: 'java',
              stdout: '',
              stderr: '',
              compileOutput: "Main.java:3: error: ';' expected",
              exitCode: 1,
              executionTimeMs: 88,
              timedOut: false,
              outputTruncated: false,
              errorMessage: 'Compilation failed.',
              createdAt: '2026-12-03T00:00:00Z',
              completedAt: '2026-12-03T00:00:01Z',
            },
          })
        }
        if (scenario === 'runtime_error') {
          return jsonResponse({
            data: {
              executionId: 'exec-1',
              workspaceId: WS_ID,
              fileId: JAVA_FILE_ID,
              status: 'RUNTIME_ERROR',
              language: 'java',
              stdout: '',
              stderr: 'Exception in thread "main" java.lang.ArithmeticException: / by zero',
              compileOutput: '',
              exitCode: 1,
              executionTimeMs: 65,
              timedOut: false,
              outputTruncated: false,
              errorMessage: 'Process exited with non-zero code 1.',
              createdAt: '2026-12-03T00:00:00Z',
              completedAt: '2026-12-03T00:00:01Z',
            },
          })
        }
        if (scenario === 'timeout') {
          return jsonResponse({
            data: {
              executionId: 'exec-1',
              workspaceId: WS_ID,
              fileId: JAVA_FILE_ID,
              status: 'TIMEOUT',
              language: 'java',
              stdout: '',
              stderr: '',
              compileOutput: '',
              exitCode: -1,
              executionTimeMs: 5000,
              timedOut: true,
              outputTruncated: false,
              errorMessage: 'Execution timed out after 5000 ms.',
              createdAt: '2026-12-03T00:00:00Z',
              completedAt: '2026-12-03T00:00:05Z',
            },
          })
        }
        return jsonResponse({
          data: {
            executionId: 'exec-1',
            workspaceId: WS_ID,
            fileId: JAVA_FILE_ID,
            status: 'COMPLETED',
            language: 'java',
            stdout: 'Sum = 30\n',
            stderr: '',
            compileOutput: '',
            exitCode: 0,
            executionTimeMs: 112,
            timedOut: false,
            outputTruncated: false,
            errorMessage: null,
            createdAt: '2026-12-03T00:00:00Z',
            completedAt: '2026-12-03T00:00:01Z',
          },
        })
      }
      if (url.endsWith(`/workspaces/${WS_ID}`)) {
        return jsonResponse({
          data: {
            id: WS_ID,
            name: 'Execution Studio',
            description: 'Phase 16',
            ownerId: 'u-1',
            currentUserRole: 'OWNER',
            memberCount: 1,
            createdAt: '2026-12-03T00:00:00Z',
            updatedAt: '2026-12-03T00:00:00Z',
            members: [],
          },
        })
      }
      if (url.endsWith(`/workspaces/${WS_ID}/files`)) {
        return jsonResponse({
          data: [
            {
              id: JAVA_FILE_ID,
              workspaceId: WS_ID,
              parentId: null,
              name: 'Main.java',
              path: '/Main.java',
              type: 'FILE',
              language: 'java',
              revision: 1,
              createdBy: 'u-1',
              lastModifiedBy: 'u-1',
              createdAt: '2026-12-03T00:00:00Z',
              updatedAt: '2026-12-03T00:00:00Z',
              children: [],
            },
            {
              id: PY_FILE_ID,
              workspaceId: WS_ID,
              parentId: null,
              name: 'notes.py',
              path: '/notes.py',
              type: 'FILE',
              language: 'python',
              revision: 1,
              createdBy: 'u-1',
              lastModifiedBy: 'u-1',
              createdAt: '2026-12-03T00:00:00Z',
              updatedAt: '2026-12-03T00:00:00Z',
              children: [],
            },
          ],
        })
      }
      if (url.endsWith(`/files/${JAVA_FILE_ID}`)) {
        mockState.models.set('/Main.java', { value: 'public class Main { /* java */ }' })
        return jsonResponse({
          data: {
            id: JAVA_FILE_ID,
            workspaceId: WS_ID,
            parentId: null,
            name: 'Main.java',
            path: '/Main.java',
            type: 'FILE',
            language: 'java',
            content: 'public class Main { /* java */ }',
            revision: 1,
            createdBy: 'u-1',
            lastModifiedBy: 'u-1',
            createdAt: '2026-12-03T00:00:00Z',
            updatedAt: '2026-12-03T00:00:00Z',
          },
        })
      }
      if (url.endsWith(`/files/${PY_FILE_ID}`)) {
        mockState.models.set('/notes.py', { value: 'print("python file")' })
        return jsonResponse({
          data: {
            id: PY_FILE_ID,
            workspaceId: WS_ID,
            parentId: null,
            name: 'notes.py',
            path: '/notes.py',
            type: 'FILE',
            language: 'python',
            content: 'print("python file")',
            revision: 1,
            createdBy: 'u-1',
            lastModifiedBy: 'u-1',
            createdAt: '2026-12-03T00:00:00Z',
            updatedAt: '2026-12-03T00:00:00Z',
          },
        })
      }
      return jsonResponse({ message: 'Not found' }, 404)
    })

    const user = userEvent.setup()
    renderEditor()

    const javaSeedDoc = new Y.Doc()
    javaSeedDoc.getText('content').insert(0, 'public class Main { /* java */ }')
    const javaSnapshotBase64 = uint8ArrayToBase64(Y.encodeStateAsUpdate(javaSeedDoc))
    javaSeedDoc.destroy()

    // Open Main.java and verify language synced + only verified languages shown
    await waitFor(
      () => expect(screen.getByText('Main.java')).toBeInTheDocument(),
      { timeout: 5000 },
    )

    act(() => {
      mockState.subscriber?.({
        body: JSON.stringify({
          protocolVersion: 1,
          messageId: 'ack',
          type: 'CONNECTION_ACK',
          roomId: null,
          correlationId: null,
          timestamp: '2026-12-03T00:00:00Z',
          payload: { connectionId: 'conn-1', userId: 'u-1', username: 'alice_dev' },
        } as WsEnvelope),
      })
      mockState.subscriber?.({
        body: JSON.stringify({
          protocolVersion: 1,
          messageId: 'joined',
          type: 'ROOM_JOINED',
          roomId: WS_ID,
          correlationId: null,
          timestamp: '2026-12-03T00:00:00Z',
          payload: { roomId: WS_ID, connectionId: 'conn-1' },
        } as WsEnvelope),
      })
    })

    await user.click(screen.getByRole('button', { name: 'Main.java' }))
    await waitFor(() => expect(screen.getByTestId('monaco-live-editor')).toBeInTheDocument())

    const docTopic = `/topic/workspaces/${WS_ID}/docs/${JAVA_FILE_ID}`
    await waitFor(() => expect(mockState.subscribers.has(docTopic)).toBe(true))

    act(() => {
      mockState.subscribers.get(docTopic)?.({
        body: JSON.stringify({
          messageType: 'DOCUMENT_SYNC_RESPONSE',
          documentId: `${WS_ID}:${JAVA_FILE_ID}`,
          workspaceId: WS_ID,
          fileId: JAVA_FILE_ID,
          senderId: null,
          senderUsername: null,
          clientSessionId: null,
          targetClientSessionId: null,
          updateId: null,
          sequence: 31,
          updatePayloadBase64: null,
          stateVectorBase64: null,
          snapshotBase64: javaSnapshotBase64,
          snapshotVersion: 1,
          snapshotBaseSequence: 31,
          updates: [],
          requiresSeedFromContent: null,
          persisted: true,
          snapshotRecommended: null,
          errorCode: null,
          message: null,
          timestamp: '2026-12-03T00:00:00Z',
        }),
      })
    })

    const langSelect = await screen.findByLabelText('Execution language')
    expect((langSelect as HTMLSelectElement).value).toBe('java')

    // Open integrated Terminal & verify tabs (Problems, Output, Terminal, History)
    await user.click(screen.getByRole('button', { name: 'Terminal' }))
    expect(screen.getByRole('tab', { name: /Problems/i })).toBeInTheDocument()
    expect(screen.getByRole('tab', { name: /Output/i })).toBeInTheDocument()
    expect(screen.getByRole('tab', { name: /Terminal/i })).toBeInTheDocument()
    expect(screen.getByRole('tab', { name: /History/i })).toBeInTheDocument()

    // 1. Pre-run stdin entered in terminal stdin box, Run submits it verbatim with interactive=false, stdout appears
    const stdinBox = screen.getByTestId('execution-stdin-input')
    await user.type(stdinBox, '  10 \n20')
    await user.click(screen.getByRole('button', { name: 'Run' }))
    await waitFor(
      () =>
        expect(screen.getByTestId('execution-stdout')).toHaveTextContent('Sum = 30'),
      { timeout: 5000 },
    )
    expect(await screen.findByText('Completed')).toBeInTheDocument()
    expect(submittedHolder.payload?.interactive).toBe(false)
    expect(submittedHolder.payload?.stdin).toBe('  10 \n20')
    expect(submittedHolder.payload?.sourceCode).toBe('public class Main { /* java */ }')
    expect(screen.getByTestId('execution-stdout')).toHaveTextContent(/Pre-supplied stdin/i)

    // Simulated STOMP duplicate STDOUT delivery after poll already printed it must NOT duplicate stdout
    act(() => {
      mockState.subscribers.get('/user/queue/executions')?.({
        body: JSON.stringify({
          executionId: 'exec-1',
          workspaceId: WS_ID,
          fileId: JAVA_FILE_ID,
          type: 'STDOUT',
          status: 'COMPLETED',
          chunk: 'Sum = 30\n',
          exitCode: 0,
          executionTimeMs: 42,
          timedOut: false,
          outputTruncated: false,
          errorMessage: null,
          timestamp: '2026-12-03T00:00:01Z',
        }),
      })
    })
    const stdoutOccurrences = (
      screen.getByTestId('execution-stdout').textContent ?? ''
    ).match(/Sum = 30/g)
    expect(stdoutOccurrences).toHaveLength(1)

    // 2. Switching to notes.py isolates per-file execution & stdin state AND preserves selected bottom panel
    await user.click(screen.getByRole('tab', { name: /Output/i }))
    expect(await screen.findByTestId('bottom-panel-output')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'notes.py' }))
    await waitFor(() => expect((screen.getByLabelText('Execution language') as HTMLSelectElement).value).toBe('python'))
    // Must stay on Output tab when switching files!
    expect(screen.getByTestId('bottom-panel-output')).toBeInTheDocument()
    expect(screen.queryByText('Completed')).not.toBeInTheDocument()
    await user.click(screen.getByRole('tab', { name: /Terminal/i }))
    expect((screen.getByTestId('execution-stdin-input') as HTMLTextAreaElement).value).toBe('')

    // Switch back to Main.java -> running code while on Output/History must NOT redirect to Terminal!
    await user.click(screen.getByRole('button', { name: 'Main.java' }))
    await user.click(screen.getByRole('tab', { name: /Output/i }))
    scenario = 'compile_error'
    await user.click(screen.getByRole('button', { name: 'Run' }))
    await waitFor(() => expect(screen.getByTestId('execution-status-badge')).toHaveTextContent('Compilation Error'))
    // Stayed on Output tab without forcing redirect to Problems or Terminal
    expect(screen.getByTestId('bottom-panel-output')).toBeInTheDocument()
    // Clicking Problems opens Problems panel cleanly and shows the compile diagnostic
    await user.click(screen.getByRole('tab', { name: /Problems/i }))
    expect(await screen.findByTestId('execution-compile-output')).toHaveTextContent("error: ';' expected")

    // Running code while on Problems stays on Problems; running while on History stays on History
    await user.click(screen.getByRole('tab', { name: /History/i }))
    expect(await screen.findByTestId('bottom-panel-history')).toBeInTheDocument()
    scenario = 'runtime_error'
    await user.click(screen.getByRole('button', { name: 'Run' }))
    await waitFor(() => expect(screen.getByTestId('execution-status-badge')).toHaveTextContent('Runtime Error'))
    expect(screen.getByTestId('bottom-panel-history')).toBeInTheDocument()

    await user.click(screen.getByRole('tab', { name: /Output/i }))
    expect(await screen.findByTestId('execution-stderr')).toHaveTextContent('ArithmeticException')

    // Verify all 4 panels switch cleanly in arbitrary order without redirecting back to Terminal
    for (const tabRegex of [/Problems/i, /History/i, /Output/i, /Terminal/i, /History/i, /Problems/i]) {
      await user.click(screen.getByRole('tab', { name: tabRegex }))
      const expectedAttr = tabRegex.source.toLowerCase()
      expect(screen.getByRole('tab', { name: tabRegex })).toHaveAttribute('aria-selected', 'true')
      if (expectedAttr !== 'terminal') {
        expect(await screen.findByTestId(`bottom-panel-${expectedAttr}`)).toBeInTheDocument()
      }
    }

    // 4. Timeout
    await user.click(screen.getByRole('tab', { name: /Terminal/i }))
    scenario = 'timeout'
    await user.click(screen.getByRole('button', { name: 'Run' }))
    expect(await screen.findByText('Timed Out')).toBeInTheDocument()

    // 5. Running state disables fake live stdin in terminal, prevents duplicate requests, and Stop cancels cleanly
    scenario = 'cancellable'
    const countBefore = submittedHolder.submitCount
    await user.click(screen.getByRole('button', { name: 'Run' }))
    const stopBtn = await screen.findByRole('button', { name: 'Stop' })
    expect(screen.getByLabelText('Terminal standard input')).toBeDisabled()
    expect(submittedHolder.submitCount).toBe(countBefore + 1)
    await user.click(stopBtn)
    await waitFor(() => expect(cancelCalled).toBe(true))
    expect(await screen.findByText('Cancelled')).toBeInTheDocument()
  }, 25000)

  it('disables Run and shows Provider Unavailable without Docker sandbox UI when provider is unavailable', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input)
      if (url.includes('/executions/capabilities')) {
        return jsonResponse({
          data: {
            sandboxAvailable: false,
            sandboxStatus: 'PROVIDER_UNAVAILABLE',
            sandboxMessage: 'Code execution provider API key is not configured on the backend.',
            interactiveStdinSupported: false,
            provider: 'onlinecompiler',
            limits: {
              maxExecutionTimeMs: 10000,
              maxCompileTimeMs: 10000,
              maxSourceBytes: 102400,
              maxStdinBytes: 32768,
              maxOutputBytes: 1048576,
              maxMemoryMb: 512,
            },
            languages: [
              {
                id: 'java',
                label: 'Java',
                fileExtension: '.java',
                compiles: true,
                stdinSupported: true,
                available: false,
                memoryLimitMb: 512,
                unavailableReason: 'Provider unavailable',
              },
            ],
          },
        })
      }
      if (url.endsWith(`/workspaces/${WS_ID}`)) {
        return jsonResponse({
          data: {
            id: WS_ID,
            name: 'Execution Studio',
            description: 'Phase 16',
            ownerId: 'u-1',
            currentUserRole: 'OWNER',
            memberCount: 1,
            createdAt: '2026-12-03T00:00:00Z',
            updatedAt: '2026-12-03T00:00:00Z',
            members: [],
          },
        })
      }
      if (url.endsWith(`/workspaces/${WS_ID}/files`)) {
        return jsonResponse({
          data: [
            {
              id: JAVA_FILE_ID,
              workspaceId: WS_ID,
              parentId: null,
              name: 'Main.java',
              path: '/Main.java',
              type: 'FILE',
              language: 'java',
              revision: 1,
              createdBy: 'u-1',
              lastModifiedBy: 'u-1',
              createdAt: '2026-12-03T00:00:00Z',
              updatedAt: '2026-12-03T00:00:00Z',
              children: [],
            },
          ],
        })
      }
      if (url.endsWith(`/files/${JAVA_FILE_ID}`)) {
        mockState.models.set('/Main.java', { value: 'public class Main {}' })
        return jsonResponse({
          data: {
            id: JAVA_FILE_ID,
            workspaceId: WS_ID,
            parentId: null,
            name: 'Main.java',
            path: '/Main.java',
            type: 'FILE',
            language: 'java',
            content: 'public class Main {}',
            revision: 1,
            createdBy: 'u-1',
            lastModifiedBy: 'u-1',
            createdAt: '2026-12-03T00:00:00Z',
            updatedAt: '2026-12-03T00:00:00Z',
          },
        })
      }
      return jsonResponse({ message: 'Not found' }, 404)
    })

    const user = userEvent.setup()
    renderEditor()

    await waitFor(
      () => expect(screen.getByText('Main.java')).toBeInTheDocument(),
      { timeout: 5000 },
    )
    await user.click(screen.getByRole('button', { name: 'Main.java' }))
    await waitFor(() => expect(screen.getByTestId('monaco-live-editor')).toBeInTheDocument())

    const runBtn = await screen.findByRole('button', { name: 'Run' })
    expect(runBtn).toBeDisabled()
    await user.click(screen.getByRole('button', { name: 'Terminal' }))
    expect(screen.getByTestId('execution-status-badge')).toHaveTextContent('Provider Unavailable')
    expect(screen.queryByRole('button', { name: 'Recheck sandbox' })).not.toBeInTheDocument()
    expect(screen.queryByText(/Docker/i)).not.toBeInTheDocument()
  }, 15000)
})
