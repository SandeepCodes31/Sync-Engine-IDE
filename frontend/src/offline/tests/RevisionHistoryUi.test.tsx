import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { AppRoutes } from '../../routes/AppRoutes'
import { defaultReconnectionMonitor } from '../../offline'
import { useAuthStore } from '../../store/authStore'
import { useEditorStore } from '../../store/editorStore'
import type { RevisionDetail, RevisionDiff, RevisionPage, RevisionSummary } from '../../types/revision'
import {
  WebSocketClient,
  type StompTransportAdapter,
  type StompTransportHooks,
  type WsEnvelope,
} from '../../websocket'

const mockState = vi.hoisted(() => ({
  transportHooks: null as StompTransportHooks | null,
  subscriber: null as ((msg: { body: string }) => void) | null,
  activeClient: null as WebSocketClient | null,
}))

vi.mock('@monaco-editor/react', async () => {
  const React = await import('react')
  function MockEditor({
    path,
    value,
    onMount,
    options,
  }: {
    path?: string
    value?: string
    onMount?: (editor: unknown, monacoApi: unknown) => void
    options?: { readOnly?: boolean }
  }) {
    const onMountRef = React.useRef(onMount)
    onMountRef.current = onMount

    React.useEffect(() => {
      if (options?.readOnly || !path) return
      const fakeModel = {
        getValue: () => 'live document content',
        setValue: () => undefined,
        getPositionAt: () => ({ lineNumber: 1, column: 1 }),
        applyEdits: () => undefined,
        onDidChangeContent: () => ({ dispose: () => undefined }),
      }
      onMountRef.current?.(
        { getModel: () => fakeModel, addCommand: vi.fn() },
        { KeyMod: { CtrlCmd: 2048 }, KeyCode: { KeyS: 49 } },
      )
    }, [path, options?.readOnly])

    if (options?.readOnly) {
      return (
        <textarea
          readOnly
          data-testid="monaco-preview-readonly"
          value={value ?? ''}
        />
      )
    }

    return <textarea readOnly data-testid="monaco-live-editor" defaultValue="live document content" />
  }

  function MockDiffEditor({
    original,
    modified,
  }: {
    original?: string
    modified?: string
  }) {
    return (
      <div data-testid="monaco-diff-editor">
        <pre data-testid="diff-original">{original}</pre>
        <pre data-testid="diff-modified">{modified}</pre>
      </div>
    )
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
              subscribe(_dest, callback) {
                mockState.subscriber = callback
                return { id: 'sub', unsubscribe: () => { mockState.subscriber = null } }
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

const WS_ID = '675000000000000000000101'
const FILE_ID = '675000000000000000000202'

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

function makeSummary(id: string, num: number, msg: string, type: RevisionSummary['type'] = 'AUTO'): RevisionSummary {
  return {
    id,
    workspaceId: WS_ID,
    fileId: FILE_ID,
    revisionNumber: num,
    authorId: 'u-1',
    authorDisplayName: 'alice_dev',
    authorType: 'USER',
    type,
    message: msg,
    contentSha256: `sha-${num}`,
    byteSize: 20,
    lineCount: 2,
    visibleLength: 20,
    crdtSequence: num * 5,
    fileRevision: num,
    sourceOperationCount: 5,
    parentRevisionId: null,
    restoredFromRevisionId: null,
    restoredFromRevisionNumber: null,
    createdAt: `2026-12-03T00:0${num}:00Z`,
  }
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

function setupBaseFetchMock(customRevisionHandler?: (url: string, init?: RequestInit) => Promise<Response>) {
  return vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input)
    if (url.includes('/revisions') && customRevisionHandler) {
      return customRevisionHandler(url, init)
    }
    if (url.endsWith(`/workspaces/${WS_ID}`)) {
      return jsonResponse({
        data: {
          id: WS_ID,
          name: 'Phase15 Studio',
          description: 'Revisions',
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
            id: FILE_ID,
            workspaceId: WS_ID,
            parentId: null,
            name: 'App.tsx',
            path: '/App.tsx',
            type: 'FILE',
            language: 'typescript',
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
    if (url.endsWith(`/files/${FILE_ID}`)) {
      return jsonResponse({
        data: {
          id: FILE_ID,
          workspaceId: WS_ID,
          parentId: null,
          name: 'App.tsx',
          path: '/App.tsx',
          type: 'FILE',
          language: 'typescript',
          content: 'live document content',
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
}

describe('Phase 15 Revision History, Preview, Diff & Restoration UI', () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    defaultReconnectionMonitor.markBackendReachable()
    mockState.transportHooks = null
    mockState.subscriber = null
    mockState.activeClient?.disconnect()
    mockState.activeClient = null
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

  it('covers loading, empty, error+retry, unauthorized 403, pagination, preview+exit, diff comparison, and cancel/confirm restore', async () => {
    const rev1 = makeSummary('rev-1', 1, 'Initial document creation', 'INITIAL')
    const rev2 = makeSummary('rev-2', 2, 'Changes made by alice_dev', 'AUTO')
    const rev3 = makeSummary('rev-3', 3, 'Before auth changes', 'MANUAL')
    const detail1: RevisionDetail = { ...rev1, content: 'v1 old code', integrityVerified: true }
    const diff12: RevisionDiff = {
      baseRevision: rev1,
      targetRevision: rev2,
      identical: false,
      addedLines: 1,
      deletedLines: 0,
      modifiedLines: 1,
      unchangedLines: 0,
      lines: [
        { type: 'MODIFIED', baseLineNumber: 1, targetLineNumber: 1, baseLine: 'v1 old', targetLine: 'v2 new' },
        { type: 'ADDED', baseLineNumber: null, targetLineNumber: 2, baseLine: null, targetLine: 'export {}' },
      ],
    }

    let listMode: 'hang' | 'empty' | 'error' | 'forbidden' | 'populated' = 'empty'
    let restoreCalled = false
    const pendingFetchHolder: { resolve?: (res: Response) => void } = {}

    setupBaseFetchMock(async (url, init) => {
      if (url.includes('/revisions/compare')) {
        return jsonResponse({ data: diff12 })
      }
      if (url.includes('/restore') && init?.method === 'POST') {
        restoreCalled = true
        return jsonResponse({
          data: {
            restoredRevision: makeSummary('rev-4', 4, 'Restored to Revision #1', 'RESTORATION'),
            preRestoreSafetyCheckpoint: rev3,
            updatedFileRevision: 2,
            crdtSequence: 25,
            generatedOperationCount: 4,
            content: 'v1 old code',
          },
        })
      }
      if (url.match(/\/revisions\/rev-1$/)) {
        return jsonResponse({ data: detail1 })
      }
      if (url.includes('page=1')) {
        const page1: RevisionPage = {
          revisions: [rev1],
          page: 1,
          size: 20,
          totalElements: 3,
          totalPages: 2,
          hasNext: false,
        }
        return jsonResponse({ data: page1 })
      }
      if (listMode === 'hang') {
        return new Promise<Response>((resolve) => { pendingFetchHolder.resolve = resolve })
      }
      if (listMode === 'error') {
        throw new TypeError('Network failure')
      }
      if (listMode === 'forbidden') {
        return jsonResponse({ message: 'Forbidden access' }, 403)
      }
      if (listMode === 'empty') {
        const empty: RevisionPage = {
          revisions: [],
          page: 0,
          size: 20,
          totalElements: 0,
          totalPages: 0,
          hasNext: false,
        }
        return jsonResponse({ data: empty })
      }
      const page0: RevisionPage = {
        revisions: [rev3, rev2],
        page: 0,
        size: 20,
        totalElements: 3,
        totalPages: 2,
        hasNext: true,
      }
      return jsonResponse({ data: page0 })
    })

    const user = userEvent.setup()
    renderEditor()

    // Open App.tsx
    await waitFor(
      () => expect(screen.getByText('App.tsx')).toBeInTheDocument(),
      { timeout: 5000 },
    )
    await user.click(screen.getByRole('button', { name: 'App.tsx' }))
    await waitFor(() => expect(screen.getByTestId('monaco-live-editor')).toBeInTheDocument())

    // Deliver minimal WS CONNECTION_ACK so editor stays synchronized cleanly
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
    })

    // 1. Empty state when opening History
    await user.click(screen.getByRole('button', { name: /history/i }))
    expect(await screen.findByText('No revision history recorded for this file yet.')).toBeInTheDocument()

    // 2. Loading state
    listMode = 'hang'
    await user.click(screen.getByRole('button', { name: 'Refresh revision history' }))
    expect(await screen.findByText('Loading revision history...')).toBeInTheDocument()
    pendingFetchHolder.resolve?.(jsonResponse({ data: { revisions: [], page: 0, size: 20, totalElements: 0, totalPages: 0, hasNext: false } }))

    // 3. Unauthorized 403 state
    listMode = 'forbidden'
    await user.click(screen.getByRole('button', { name: 'Refresh revision history' }))
    expect(await screen.findByText('Permission denied')).toBeInTheDocument()

    // 4. Network error & Retry recovery -> populated history + pagination
    listMode = 'error'
    await user.click(screen.getByRole('button', { name: 'Refresh revision history' }))
    expect(await screen.findByRole('button', { name: 'Retry' })).toBeInTheDocument()

    listMode = 'populated'
    await user.click(screen.getByRole('button', { name: 'Retry' }))
    expect(await screen.findByText('Revision #3')).toBeInTheDocument()
    expect(screen.getByText('Revision #2')).toBeInTheDocument()

    // Load older revisions pagination
    await user.click(screen.getByRole('button', { name: 'Load older revisions' }))
    expect(await screen.findByText('Revision #1')).toBeInTheDocument()

    // 5. Preview Revision #1 & Exit preview keeps live editor untouched
    const previewButtons = screen.getAllByRole('button', { name: 'Preview' })
    await user.click(previewButtons[2])
    expect(await screen.findByTestId('monaco-preview-readonly')).toHaveValue('v1 old code')
    await user.click(screen.getByRole('button', { name: 'Exit preview' }))
    expect(screen.queryByTestId('monaco-preview-readonly')).not.toBeInTheDocument()
    expect(screen.getByTestId('monaco-live-editor')).toBeInTheDocument()

    // 6. Compare Revisions -> DiffEditor renders & Exit compare returns cleanly
    const diffPrevBtns = screen.getAllByRole('button', { name: 'Diff prev' })
    await user.click(diffPrevBtns[0])
    expect(await screen.findByTestId('monaco-diff-editor')).toBeInTheDocument()
    expect(screen.getByText('+1 added')).toBeInTheDocument()
    expect(screen.getByText('~1 modified')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Exit compare' }))

    // 7. Restore confirmation dialog: Cancel keeps live doc untouched, Confirm executes backend restore
    const restoreBtns = screen.getAllByRole('button', { name: 'Restore' })
    await user.click(restoreBtns[2])
    expect(await screen.findByText(/Your current document content will be replaced by the selected historical content/i)).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(restoreCalled).toBe(false)

    await user.click(screen.getAllByRole('button', { name: 'Restore' })[2])
    await user.click(screen.getByRole('button', { name: 'Confirm restore' }))
    await waitFor(() => expect(restoreCalled).toBe(true))
  }, 20000)
})
