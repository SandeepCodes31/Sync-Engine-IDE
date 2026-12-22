import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import * as Y from 'yjs'
import {
  listDirectoryChildren,
  normalizeWorkspacePath,
  parseCompilerDiagnostics,
  resolveFileInWorkspace,
  tokenizeCommandArgs,
} from '../components/editor/terminalCommandEngine'
import { CollaboratorPanel } from '../components/collaboration/CollaboratorPanel'
import { EditorToolbar } from '../components/editor/EditorToolbar'
import { Sidebar } from '../components/layout/Sidebar'
import { BrandLockup } from '../components/ui/BrandLockup'
import { defaultReconnectionMonitor } from '../offline'
import { AppRoutes } from '../routes/AppRoutes'
import { useAuthStore } from '../store/authStore'
import { useEditorStore } from '../store/editorStore'
import {
  DEFAULT_TERMINAL_PREFERENCES,
  useSettingsStore,
} from '../store/settingsStore'
import {
  DEFAULT_APPEARANCE_PREFERENCES,
  DEFAULT_EDITOR_PREFERENCES,
} from '../types/settings'
import type { WorkspaceFileTreeNode } from '../types/editor'
import { uint8ArrayToBase64 } from '../utils/base64'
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
  revealPosition: vi.fn(),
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
      const existing = mockState.models.get(path) ?? { value: 'console.log("init")' }
      mockState.models.set(path, existing)
      const fakeModel = {
        uri: { toString: () => `file:///${path}` },
        getValue: () => existing.value,
        setValue: (next: string) => {
          existing.value = next
        },
        getPositionAt: () => ({ lineNumber: 1, column: 1 }),
        applyEdits: () => undefined,
        onDidChangeContent: () => ({ dispose: () => undefined }),
      }
      onMountRef.current?.(
        {
          getModel: () => fakeModel,
          addCommand: vi.fn(),
          revealPositionInCenter: mockState.revealPosition,
          setPosition: vi.fn(),
          focus: vi.fn(),
          getAction: () => null,
        },
        {
          KeyMod: { CtrlCmd: 2048 },
          KeyCode: { KeyS: 49 },
          MarkerSeverity: { Error: 8, Warning: 4, Info: 2 },
          languages: {
            typescript: {
              typescriptDefaults: { setDiagnosticsOptions: vi.fn() },
              javascriptDefaults: { setDiagnosticsOptions: vi.fn() },
            },
          },
          editor: {
            getModelMarkers: () => [],
            onDidChangeMarkers: () => ({ dispose: () => undefined }),
          },
        },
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

function jsonResponse(payload: unknown, status = 200) {
  return new Response(
    JSON.stringify({
      success: status >= 200 && status < 300,
      message: status >= 200 && status < 300 ? 'OK' : 'Error',
      data: null,
      timestamp: '2026-12-22T00:00:00Z',
      ...(typeof payload === 'object' && payload !== null ? payload : {}),
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  )
}

const WS_ID = 'ws-panel-1'
const JS_FILE_ID = 'file-js-1'
const PY_FILE_ID = 'file-py-1'
const JAVA_FILE_ID = 'file-java-1'
const CPP_FILE_ID = 'file-cpp-1'

function makeNode(
  partial: Partial<WorkspaceFileTreeNode> & { id: string; name: string; path: string },
): WorkspaceFileTreeNode {
  return {
    workspaceId: WS_ID,
    parentId: null,
    type: 'FILE',
    language: 'plaintext',
    revision: 1,
    createdBy: 'u-1',
    lastModifiedBy: 'u-1',
    createdAt: '2026-12-22T00:00:00Z',
    updatedAt: '2026-12-22T00:00:00Z',
    children: [],
    ...partial,
  }
}

describe('Editor bottom tabs, settings dialog, and terminal command engine', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    localStorage.clear()
    mockState.subscribers.clear()
    mockState.models.clear()
    mockState.activeClient = null
    mockState.transportHooks = null
    mockState.revealPosition.mockClear()
    defaultReconnectionMonitor.markBackendReachable()
    useEditorStore.getState().resetWorkspace()
    useSettingsStore.setState({
      editor: { ...DEFAULT_EDITOR_PREFERENCES },
      appearance: { ...DEFAULT_APPEARANCE_PREFERENCES },
      terminal: { ...DEFAULT_TERMINAL_PREFERENCES },
    })
    useAuthStore.getState().setSession(
      {
        id: 'u-1',
        username: 'sandeep',
        email: 'sandeep@example.com',
        createdAt: '2026-12-22T00:00:00Z',
      },
      'jwt-token',
    )
  })

  it('tokenizes terminal commands, resolves paths, and parses compiler diagnostics cleanly', () => {
    expect(tokenizeCommandArgs('g++ "hello world.cpp" -o app')).toEqual([
      'g++',
      'hello world.cpp',
      '-o',
      'app',
    ])
    expect(normalizeWorkspacePath('/src/nested', '../main.py')).toBe('/src/main.py')
    expect(normalizeWorkspacePath('/src', '/')).toBe('/')

    const tree: WorkspaceFileTreeNode[] = [
      makeNode({
        id: 'dir-src',
        name: 'src',
        path: '/src',
        type: 'FOLDER',
        children: [
          makeNode({ id: 'f-1', parentId: 'dir-src', name: 'App.java', path: '/src/App.java', language: 'java' }),
        ],
      }),
      makeNode({ id: 'f-2', name: 'main.py', path: '/main.py', language: 'python' }),
    ]

    expect(listDirectoryChildren(tree, '/').children.map((n) => n.name)).toEqual(['src', 'main.py'])
    expect(resolveFileInWorkspace(tree, '/src', 'App.java')?.id).toBe('f-1')
    expect(resolveFileInWorkspace(tree, '/', 'src/App.java')?.id).toBe('f-1')

    const diags = parseCompilerDiagnostics(
      "App.java:14:21: error: ';' expected\ncalc.cpp:9:5: warning: unused variable 'x'",
      '',
      'f-1',
      'App.java',
      'exec-test-1',
    )
    expect(diags).toHaveLength(2)
    expect(diags[0]).toMatchObject({
      severity: 'error',
      fileName: 'App.java',
      line: 14,
      column: 21,
      message: "';' expected",
    })
    expect(diags[1]).toMatchObject({
      severity: 'warning',
      fileName: 'calc.cpp',
      line: 9,
      column: 5,
    })
  })

  it('switches Problems, Output, Terminal, and History tabs, persists Editor & Terminal Settings without redirecting, and runs sandbox commands', async () => {
    let treeData: WorkspaceFileTreeNode[] = [
      makeNode({ id: JS_FILE_ID, name: 'main.js', path: '/main.js', language: 'javascript' }),
      makeNode({ id: PY_FILE_ID, name: 'main.py', path: '/main.py', language: 'python' }),
      makeNode({ id: JAVA_FILE_ID, name: 'App.java', path: '/App.java', language: 'java' }),
      makeNode({ id: CPP_FILE_ID, name: 'calc.cpp', path: '/calc.cpp', language: 'cpp' }),
    ]

    const contentsByFile: Record<string, string> = {
      [JS_FILE_ID]: 'console.log("JS_OK")',
      [PY_FILE_ID]: 'print("PY_OK")',
      [JAVA_FILE_ID]: 'public class App { public static void main(String[] a){ System.out.println("JAVA_OK"); } }',
      [CPP_FILE_ID]: '#include <iostream>\nint main(){ std::cout << "CPP_OK\\n"; }',
    }

    const submittedExecutions: Array<Record<string, unknown>> = []
    const editorSettingsPutBodies: Array<Record<string, unknown>> = []
    const createdNodes: Array<Record<string, unknown>> = []
    const pollCounts = new Map<string, number>()

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input)
      const method = (init?.method ?? 'GET').toUpperCase()

      if (url.includes('/executions/capabilities')) {
        return jsonResponse({
          data: {
            sandboxAvailable: true,
            sandboxMessage: 'Sandbox ready',
            limits: {
              maxExecutionTimeMs: 5000,
              maxCompileTimeMs: 10000,
              maxSourceBytes: 102400,
              maxStdinBytes: 32768,
              maxOutputBytes: 1048576,
              cpus: 1,
              pidsLimit: 32,
            },
            languages: [
              { id: 'java', displayName: 'Java 21', extension: '.java', image: 'eclipse-temurin:21-jdk-alpine', available: true, message: 'Ready' },
              { id: 'python', displayName: 'Python 3', extension: '.py', image: 'python:3.12-alpine', available: true, message: 'Ready' },
              { id: 'cpp', displayName: 'C++', extension: '.cpp', image: 'gcc:14-bookworm', available: true, message: 'Ready' },
              { id: 'javascript', displayName: 'JavaScript', extension: '.js', image: 'node:22-alpine', available: true, message: 'Ready' },
            ],
          },
        })
      }

      if (url.includes('/executions/history')) {
        return jsonResponse({ data: [] })
      }

      if (url.endsWith('/executions') && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>
        submittedExecutions.push(body)
        const execId = `exec-${submittedExecutions.length}`
        return jsonResponse({ data: { executionId: execId, status: 'QUEUED' } }, 202)
      }

      if (url.includes('/executions/exec-') && method === 'GET') {
        const execId = url.split('/').pop()!
        const idx = Number(execId.replace('exec-', '')) - 1
        const payload = submittedExecutions[idx]
        const nextCount = (pollCounts.get(execId) ?? 0) + 1
        pollCounts.set(execId, nextCount)
        const isCompileErrorTest = payload?.language === 'java' && payload?.compileOnly && String(payload?.sourceCode ?? '').includes('public class App')
        return jsonResponse({
          data: {
            executionId: execId,
            workspaceId: WS_ID,
            fileId: payload?.fileId ?? null,
            fileName: payload?.fileName ?? 'main',
            language: payload?.language ?? 'javascript',
            status: 'COMPLETED',
            stdout: payload?.compileOnly
              ? ''
              : `${String(payload?.language).toUpperCase()}_OK\n`,
            stderr: '',
            compileOutput: isCompileErrorTest ? '' : '',
            exitCode: 0,
            durationMs: 42,
            timedOut: false,
            outputTruncated: false,
            waitingForInput: false,
            errorMessage: null,
            createdAt: '2026-12-22T00:00:00Z',
            completedAt: '2026-12-22T00:00:01Z',
          },
        })
      }

      if (url.endsWith('/settings/editor') && method === 'PATCH') {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>
        editorSettingsPutBodies.push(body)
        return jsonResponse({ data: body })
      }

      if (url.endsWith('/settings/appearance') && method === 'PATCH') {
        return jsonResponse({ data: JSON.parse(String(init?.body)) })
      }

      if (url.endsWith(`/workspaces/${WS_ID}`) && method === 'GET') {
        return jsonResponse({
          data: {
            id: WS_ID,
            name: 'IDE Test Workspace',
            description: 'Testing IDE panels',
            ownerId: 'u-1',
            currentUserRole: 'OWNER',
            memberCount: 1,
            createdAt: '2026-12-22T00:00:00Z',
            updatedAt: '2026-12-22T00:00:00Z',
            members: [],
          },
        })
      }

      if (url.endsWith(`/workspaces/${WS_ID}/files`) && method === 'GET') {
        return jsonResponse({ data: treeData })
      }

      const fileGetMatch = url.match(new RegExp(`/workspaces/${WS_ID}/files/([^/?]+)$`))
      if (fileGetMatch && method === 'GET') {
        const fId = decodeURIComponent(fileGetMatch[1])
        const allNodes = treeData.flatMap((n) => [n, ...(n.children ?? [])])
        const found = allNodes.find((n) => n.id === fId)
        if (found) {
          return jsonResponse({
            data: {
              ...found,
              content: contentsByFile[fId] ?? '',
            },
          })
        }
      }

      if (
        (url.endsWith(`/workspaces/${WS_ID}/files`) ||
          url.endsWith(`/workspaces/${WS_ID}/folders`)) &&
        method === 'POST'
      ) {
        const isFolder = url.endsWith(`/workspaces/${WS_ID}/folders`)
        const body = JSON.parse(String(init?.body)) as { name: string; parentId?: string | null }
        const nodeType: 'FILE' | 'FOLDER' = isFolder ? 'FOLDER' : 'FILE'
        createdNodes.push({ ...body, type: nodeType })
        const parentPath = body.parentId
          ? (treeData.find((n) => n.id === body.parentId)?.path ?? '')
          : ''
        const created = makeNode({
          id: `created-${createdNodes.length}`,
          name: body.name,
          parentId: body.parentId ?? null,
          path: `${parentPath}/${body.name}`,
          type: nodeType,
        })
        if (body.parentId) {
          treeData = treeData.map((n) =>
            n.id === body.parentId ? { ...n, children: [...n.children, created] } : n,
          )
        } else {
          treeData = [...treeData, created]
        }
        return jsonResponse({ data: created }, 201)
      }

      if (url.includes('/collaboration/snapshot')) {
        const match = url.match(/\/files\/([^/]+)\/collaboration\/snapshot/)
        const fId = match?.[1] ?? JS_FILE_ID
        const doc = new Y.Doc()
        doc.getText('content').insert(0, contentsByFile[fId] ?? '')
        return jsonResponse({
          data: {
            workspaceId: WS_ID,
            fileId: fId,
            snapshotBase64: uint8ArrayToBase64(Y.encodeStateAsUpdate(doc)),
            stateVectorBase64: uint8ArrayToBase64(Y.encodeStateVector(doc)),
            snapshotVersion: 1,
            snapshotBaseSequence: 1,
            updates: [],
            requiresSeedFromContent: null,
            persisted: true,
            snapshotRecommended: null,
            errorCode: null,
            message: null,
            timestamp: '2026-12-22T00:00:00Z',
          },
        })
      }

      if (url.includes('/revisions')) {
        return jsonResponse({
          data: {
            revisions: [
              {
                id: 'rev-2',
                workspaceId: WS_ID,
                fileId: JS_FILE_ID,
                revisionNumber: 2,
                authorId: 'u-1',
                authorDisplayName: 'Sandeep',
                authorType: 'USER',
                type: 'MANUAL',
                message: 'Added greeting log',
                contentSha256: 'abc',
                byteSize: 20,
                lineCount: 1,
                visibleLength: 20,
                crdtSequence: 2,
                fileRevision: 2,
                sourceOperationCount: 1,
                parentRevisionId: 'rev-1',
                restoredFromRevisionId: null,
                restoredFromRevisionNumber: null,
                createdAt: '2026-12-22T00:00:00Z',
              },
            ],
            page: 0,
            size: 20,
            totalElements: 1,
            totalPages: 1,
            hasNext: false,
          },
        })
      }

      if (url.includes('/chat/') || url.includes('/notifications')) {
        return jsonResponse({ data: { messages: [], notifications: [], unreadCount: 0 } })
      }

      return jsonResponse({ data: {} })
    })

    const queryClient = new QueryClient({
      defaultOptions: { queries: { retry: false } },
    })
    const user = userEvent.setup()

    render(
      <QueryClientProvider client={queryClient}>
        <MemoryRouter initialEntries={[`/workspaces/${WS_ID}/editor`]}>
          <AppRoutes />
        </MemoryRouter>
      </QueryClientProvider>,
    )

    // 1. Open bottom IDE panel from toolbar Terminal toggle even BEFORE opening any file tab,
    // then verify clicking Problems / Output / History switches cleanly!
    const toggleTerminalBtn = await screen.findByRole('button', { name: /^Terminal$/i })
    await user.click(toggleTerminalBtn)

    const bottomTabs = await screen.findByRole('tablist', { name: 'Bottom panel views' })
    await user.click(within(bottomTabs).getByRole('tab', { name: /Problems/i }))
    expect(
      await screen.findByText(/No problems detected in active editor files\./i),
    ).toBeInTheDocument()

    await user.click(within(bottomTabs).getByRole('tab', { name: /Output/i }))
    expect(
      await screen.findByText(/No execution output yet\./i),
    ).toBeInTheDocument()
    expect(screen.queryByText(/Sandbox Limits:/i)).not.toBeInTheDocument()

    // Toolbar cleanup checks: single Share button, no visible Command Palette or CRDT Info buttons
    expect(screen.getAllByRole('button', { name: /Share/i })).toHaveLength(1)
    expect(screen.queryByRole('button', { name: 'Command Palette' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /CRDT Info/i })).not.toBeInTheDocument()

    await user.click(within(bottomTabs).getByRole('tab', { name: /History/i }))
    expect(
      await screen.findByText(/Open a file in the editor to view its persisted revision history/i),
    ).toBeInTheDocument()

    // 2. Open main.js and check History tab loads real persisted revisions
    await user.click(await screen.findByText('main.js'))
    await user.click(within(bottomTabs).getByRole('tab', { name: /History/i }))
    await waitFor(() => expect(screen.getByText('Rev #2')).toBeInTheDocument())
    expect(screen.getByText('Added greeting log')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: /Inspect/i })).toBeInTheDocument()

    // 3. Click toolbar Editor Settings gear button -> opens dialog without leaving the editor!
    const gearBtn = screen.getByRole('button', { name: 'Editor settings' })
    await user.click(gearBtn)
    const settingsDialog = await screen.findByRole('dialog', {
      name: 'Editor & Terminal Settings',
    })
    expect(screen.getByRole('tablist', { name: 'Bottom panel views' })).toBeInTheDocument()

    const fontInput = within(settingsDialog).getByLabelText(/^Font Size \(px\)$/i, {
      selector: 'input',
    })
    await user.clear(fontInput)
    await user.type(fontInput, '16')

    const wordWrapSelect = within(settingsDialog).getByLabelText(/Word Wrap/i)
    await user.selectOptions(wordWrapSelect, 'on')

    const termFontInput = within(settingsDialog).getByLabelText(/Terminal Font Size \(px\)/i)
    await user.clear(termFontInput)
    await user.type(termFontInput, '15')

    await user.click(within(settingsDialog).getByRole('button', { name: 'Save Preferences' }))
    await waitFor(() =>
      expect(
        screen.queryByRole('dialog', { name: 'Editor & Terminal Settings' }),
      ).not.toBeInTheDocument(),
    )
    expect(editorSettingsPutBodies.at(-1)).toMatchObject({ fontSize: 16, wordWrap: 'on' })
    expect(useSettingsStore.getState().terminal.fontSize).toBe(15)
    expect(localStorage.getItem('sync_engine_ide_terminal_prefs_v1')).toContain('"fontSize":15')

    // 4. Document title consistently remains 'Sync Engine'
    expect(document.title).toBe('Sync Engine')

    // 5. Switch to Terminal tab and run built-in commands + command history + language runners
    await user.click(within(bottomTabs).getByRole('tab', { name: /Terminal/i }))
    const terminalInput = await screen.findByLabelText('Terminal standard input')

    const runCommand = async (cmd: string) => {
      await user.clear(terminalInput)
      await user.type(terminalInput, cmd)
      await user.keyboard('{Enter}')
    }

    await runCommand('pwd')
    await runCommand('mkdir utils')
    await waitFor(() => expect(createdNodes[0]).toMatchObject({ name: 'utils', type: 'FOLDER' }))

    await runCommand('cd utils')
    await runCommand('touch helper.py')
    await waitFor(() =>
      expect(createdNodes[1]).toMatchObject({ name: 'helper.py', type: 'FILE', parentId: 'created-1' }),
    )
    await runCommand('cd ..')

    // ArrowUp recalls previous command ('cd ..')
    fireEvent.keyDown(terminalInput, { key: 'ArrowUp' })
    expect((terminalInput as HTMLInputElement).value).toBe('cd ..')

    // Language runtime commands dispatch sequentially to Docker backend execution endpoint
    const runExecCommand = async (cmd: string, expectedCount: number) => {
      await runCommand(cmd)
      await waitFor(() => expect(submittedExecutions.length).toBe(expectedCount))
      await screen.findByPlaceholderText(/Enter command/i)
    }

    await runExecCommand('node main.js', 1)
    await runExecCommand('python main.py', 2)
    await runExecCommand('javac App.java', 3)
    await runExecCommand('java App', 4)
    await runExecCommand('g++ calc.cpp -o calc', 5)
    await runExecCommand('./calc', 6)

    expect(submittedExecutions[0]).toMatchObject({ language: 'javascript', fileName: 'main.js', compileOnly: false })
    expect(submittedExecutions[1]).toMatchObject({ language: 'python', fileName: 'main.py', compileOnly: false })
    expect(submittedExecutions[2]).toMatchObject({ language: 'java', fileName: 'App.java', compileOnly: true })
    expect(submittedExecutions[3]).toMatchObject({ language: 'java', fileName: 'App.java', compileOnly: false })
    expect(submittedExecutions[4]).toMatchObject({ language: 'cpp', fileName: 'calc.cpp', compileOnly: true })
    expect(submittedExecutions[5]).toMatchObject({ language: 'cpp', fileName: 'calc.cpp', compileOnly: false })

    // Switching to Output tab shows preserved execution output while keeping Terminal output intact
    await user.click(within(bottomTabs).getByRole('tab', { name: /Output/i }))
    const outputPanel = await screen.findByTestId('bottom-panel-output')
    await waitFor(() => expect(within(outputPanel).getByText(/CPP_OK/)).toBeInTheDocument())
    expect(within(outputPanel).queryByText(/Sandbox Limits:/i)).not.toBeInTheDocument()

    // Offline indicator stays centralized in toolbar (no repeated full-width offline banners)
    act(() => {
      defaultReconnectionMonitor.markBackendUnreachable('Server unavailable')
    })
    expect(await screen.findByText('Offline')).toBeInTheDocument()
    expect(
      screen.queryByText(/Offline mode — your edits are saved in local IndexedDB storage/i),
    ).not.toBeInTheDocument()
    act(() => {
      defaultReconnectionMonitor.markBackendReachable()
    })
    expect(await screen.findByText('Connected')).toBeInTheDocument()

    await user.click(within(bottomTabs).getByRole('tab', { name: /Terminal/i }))
    const preservedTerminal = screen.getByTestId('execution-stdout')
    expect(preservedTerminal).toHaveTextContent(/JAVASCRIPT_OK/)
    expect(preservedTerminal).toHaveTextContent(/CPP_OK/)
    expect(preservedTerminal.style.fontSize).toBe('15px')
  }, 25000)

  it('keeps toolbar single-row, hides redundant disabled Save button, and shows only self in toolbar while sidebar lists all collaborators', async () => {
    const user = userEvent.setup()
    const onManualSave = vi.fn()
    const collaborators = [
      { userId: 'u-1', username: 'test3', joinedAt: '2026-12-22T00:00:00Z' },
      { userId: 'u-2', username: 'test5', joinedAt: '2026-12-22T00:00:00Z' },
      { userId: 'u-3', username: 'alice', joinedAt: '2026-12-22T00:00:00Z' },
    ]

    const { rerender } = render(
      <MemoryRouter>
        <div>
          <EditorToolbar
            workspaceId={WS_ID}
            workspaceName="Real-Time Collab"
            activeFileName="Main.java"
            saveStatus="saved"
            saveError={null}
            syncStatus="synchronized"
            unacknowledgedCount={0}
            isDirty={false}
            connectionStatus="connected"
            connectionError={null}
            browserOnline={true}
            backendReachable={true}
            collaborators={collaborators}
            currentUserId="u-1"
            currentUserName="test3"
            onManualSave={onManualSave}
            onReconnect={vi.fn()}
            onOpenIdeSettings={vi.fn()}
          />
          <CollaboratorPanel
            collaborators={[
              {
                userId: 'u-1',
                displayName: 'test3',
                cursorColor: '#38bdf8',
                status: 'ACTIVE',
                activeDocumentIds: ['f-1'],
                lastActivityAt: '2026-12-22T00:00:00Z',
                connectionCount: 1,
              },
              {
                userId: 'u-2',
                displayName: 'test5',
                cursorColor: '#a855f7',
                status: 'ACTIVE',
                activeDocumentIds: ['f-1'],
                lastActivityAt: '2026-12-22T00:00:00Z',
                connectionCount: 1,
              },
              {
                userId: 'u-3',
                displayName: 'alice',
                cursorColor: '#10b981',
                status: 'IDLE',
                activeDocumentIds: [],
                lastActivityAt: '2026-12-22T00:00:00Z',
                connectionCount: 1,
              },
            ]}
            documentViewers={[]}
            activeFileName="Main.java"
            currentUserId="u-1"
            fileTree={[]}
          />
        </div>
      </MemoryRouter>,
    )

    // 1. Single-row nowrap fixed height header
    const header = screen.getByRole('banner')
    expect(header.className).toContain('flex-nowrap')
    expect(header.className).toContain('h-12')
    expect(header.className).toContain('overflow-x-auto')

    // 2. Saved state shows green Saved badge and NO redundant disabled Save button
    expect(screen.getByText('Saved')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Save' })).not.toBeInTheDocument()

    // 3. Top toolbar shows total collaborator count (3) and ONLY current user ('test3 (you)'),
    // while right Collaborators sidebar shows all 3 collaborators.
    const toolbarCollab = within(header).getByLabelText('Active collaborators')
    expect(within(toolbarCollab).getByText('3')).toBeInTheDocument()
    expect(within(toolbarCollab).getByText('test3 (you)')).toBeInTheDocument()
    expect(within(toolbarCollab).queryByText(/test5/i)).not.toBeInTheDocument()
    expect(within(toolbarCollab).queryByText(/alice/i)).not.toBeInTheDocument()

    const sidebarCollab = screen.getByLabelText('Collaborators')
    expect(within(sidebarCollab).getByText('Collaborators (3)')).toBeInTheDocument()
    expect(within(sidebarCollab).getByText('test3 (you)')).toBeInTheDocument()
    expect(within(sidebarCollab).getByText('test5')).toBeInTheDocument()
    expect(within(sidebarCollab).getByText('alice')).toBeInTheDocument()

    // 4. Unsaved state reveals enabled Save action; clicking triggers save; saving hides Save button
    rerender(
      <MemoryRouter>
        <EditorToolbar
          workspaceId={WS_ID}
          workspaceName="Real-Time Collab"
          activeFileName="Main.java"
          saveStatus="unsaved"
          saveError={null}
          syncStatus="syncing"
          unacknowledgedCount={2}
          isDirty={true}
          connectionStatus="reconnecting"
          connectionError={null}
          browserOnline={true}
          backendReachable={true}
          collaborators={collaborators}
          currentUserId="u-1"
          currentUserName="test3"
          onManualSave={onManualSave}
          onReconnect={vi.fn()}
          onOpenIdeSettings={vi.fn()}
        />
      </MemoryRouter>,
    )

    expect(screen.getByText('Persistence pending')).toBeInTheDocument()
    expect(screen.getByText('Reconnecting')).toBeInTheDocument()
    const saveBtn = screen.getByRole('button', { name: 'Save' })
    expect(saveBtn).toBeEnabled()
    await user.click(saveBtn)
    expect(onManualSave).toHaveBeenCalledTimes(1)

    // Saving state hides Save button and displays Persisting...
    rerender(
      <MemoryRouter>
        <EditorToolbar
          workspaceId={WS_ID}
          workspaceName="Real-Time Collab"
          activeFileName="Main.java"
          saveStatus="saving"
          saveError={null}
          syncStatus="synchronized"
          unacknowledgedCount={0}
          isDirty={true}
          connectionStatus="connected"
          connectionError={null}
          browserOnline={true}
          backendReachable={true}
          collaborators={collaborators}
          currentUserId="u-1"
          currentUserName="test3"
          onManualSave={onManualSave}
          onReconnect={vi.fn()}
          onOpenIdeSettings={vi.fn()}
        />
      </MemoryRouter>,
    )
    expect(screen.getByText('Persisting...')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Save' })).not.toBeInTheDocument()
  })

  it('renders square brand logo and rectangular wordmark in Sidebar and BrandLockup without text fallback', () => {
    render(
      <MemoryRouter>
        <div>
          <Sidebar />
          <BrandLockup size="md" />
        </div>
      </MemoryRouter>,
    )

    const wordmarks = screen.getAllByAltText('Sync Engine') as HTMLImageElement[]
    expect(wordmarks.length).toBeGreaterThanOrEqual(2)
    for (const wm of wordmarks) {
      expect(wm.getAttribute('src')).toBe('/brand-wordmark.png')
      expect(wm.className).toContain('object-contain')
    }
    const logos = document.querySelectorAll('img[src="/brand-logo.png"]')
    expect(logos.length).toBeGreaterThanOrEqual(2)
    for (const logo of logos) {
      expect(logo.className).toContain('object-contain')
    }
    expect(screen.queryByText('SYNC ENGINE')).not.toBeInTheDocument()
  })
})
