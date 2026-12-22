import { Activity, Plug, PlugZap, Radio, Send, Trash2, Unplug } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { useAuthStore } from '../../store/authStore'
import { useWebSocket } from '../../websocket'
import { Badge } from '../ui/Badge'
import { Button } from '../ui/Button'
import { Card } from '../ui/Card'
import { Input } from '../ui/Input'

interface WebSocketDiagnosticsCardProps {
  defaultRoomId: string
}

export function WebSocketDiagnosticsCard({ defaultRoomId }: WebSocketDiagnosticsCardProps) {
  const user = useAuthStore((s) => s.user)
  const {
    connectionState,
    connectionId,
    joinedRooms,
    lastError,
    reconnectAttempt,
    lastHeartbeatAt,
    recentMessages,
    connect,
    disconnect,
    joinRoom,
    leaveRoom,
    sendMessage,
    sendPing,
    clearMessages,
  } = useWebSocket()

  const [expanded, setExpanded] = useState(false)
  const [roomInput, setRoomInput] = useState(defaultRoomId)
  const [testMessage, setTestMessage] = useState('')

  const isConnected = connectionState === 'CONNECTED'
  const isJoinedTarget = joinedRooms.includes(roomInput.trim())

  const statusBadgeVariant = connectionState === 'CONNECTED' ? 'accent' : 'neutral'
  const statusBadgeClass =
    connectionState === 'FAILED' ? 'border-red-500/40 bg-red-500/10 text-red-300' : ''

  const handleSendTestMessage = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const targetRoom = roomInput.trim()
    const content = testMessage.trim()
    if (!targetRoom || !content) {
      return
    }
    if (sendMessage(targetRoom, content)) {
      setTestMessage('')
    }
  }

  return (
    <Card className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="space-y-0.5">
          <div className="flex items-center gap-2">
            <Radio className="h-4 w-4 text-accent" aria-hidden="true" />
            <h2 className="text-sm font-semibold text-ink">
              WebSocket Protocol Diagnostics
            </h2>
            <Badge variant={statusBadgeVariant} className={statusBadgeClass}>
              {connectionState}
            </Badge>
          </div>
          <p className="text-xs text-ink-subtle">
            Verify authenticated STOMP room messaging, heartbeats, and reconnect behavior across sessions.
          </p>
        </div>

        <Button
          type="button"
          variant="secondary"
          onClick={() => setExpanded((prev) => !prev)}
        >
          {expanded ? 'Hide Console' : 'Open Console'}
        </Button>
      </div>

      {expanded && (
        <div className="space-y-4 border-t border-border pt-4">
          <div className="flex flex-col gap-1.5 rounded-md border border-border bg-canvas/50 px-3 py-2 text-[11px] text-ink-muted md:flex-row md:flex-nowrap md:items-center md:gap-0 md:overflow-x-auto">
            <div className="shrink-0 whitespace-nowrap">
              <span className="text-ink-subtle">User:</span>{' '}
              <span className="font-medium text-ink">{user?.username ?? '—'}</span>
            </div>
            <span aria-hidden="true" className="hidden px-2 text-border-strong md:inline">
              |
            </span>
            <div className="shrink-0 whitespace-nowrap">
              <span className="text-ink-subtle">Connection ID:</span>{' '}
              <span className="font-mono text-ink">{connectionId ?? '—'}</span>
            </div>
            <span aria-hidden="true" className="hidden px-2 text-border-strong md:inline">
              |
            </span>
            <div className="shrink-0 whitespace-nowrap">
              <span className="text-ink-subtle">Reconnect attempts:</span>{' '}
              <span className="font-medium text-ink">{reconnectAttempt}</span>
            </div>
            <span aria-hidden="true" className="hidden px-2 text-border-strong md:inline">
              |
            </span>
            <div className="shrink-0 whitespace-nowrap">
              <span className="text-ink-subtle">Last activity:</span>{' '}
              <span className="font-mono text-ink">
                {lastHeartbeatAt ? new Date(lastHeartbeatAt).toLocaleTimeString() : '—'}
              </span>
            </div>
          </div>

          {lastError && (
            <div
              role="alert"
              className="rounded-md border border-red-500/40 bg-red-500/10 px-3 py-2 text-xs text-red-300"
            >
              <span className="font-semibold">{lastError.code}:</span> {lastError.message}
            </div>
          )}

          <div className="flex flex-wrap items-center gap-2">
            <Button
              type="button"
              variant="primary"
              onClick={connect}
              disabled={connectionState === 'CONNECTED' || connectionState === 'CONNECTING'}
            >
              <Plug className="h-3.5 w-3.5" aria-hidden="true" />
              Connect
            </Button>
            <Button
              type="button"
              variant="secondary"
              onClick={disconnect}
              disabled={connectionState === 'DISCONNECTED'}
            >
              <Unplug className="h-3.5 w-3.5" aria-hidden="true" />
              Disconnect
            </Button>
            <Button
              type="button"
              variant="secondary"
              onClick={sendPing}
              disabled={!isConnected}
            >
              <Activity className="h-3.5 w-3.5" aria-hidden="true" />
              Send Ping
            </Button>
          </div>

          <div className="flex flex-col gap-2 sm:flex-row sm:items-end">
            <div className="flex-1">
              <Input
                label="Room ID (workspace ObjectId)"
                type="text"
                value={roomInput}
                onChange={(e) => setRoomInput(e.target.value)}
                placeholder="24-hex room identifier"
              />
            </div>
            <div className="flex gap-2">
              <Button
                type="button"
                variant="secondary"
                onClick={() => joinRoom(roomInput)}
                disabled={!isConnected || !roomInput.trim()}
              >
                <PlugZap className="h-3.5 w-3.5" aria-hidden="true" />
                Join Room
              </Button>
              <Button
                type="button"
                variant="secondary"
                onClick={() => leaveRoom(roomInput)}
                disabled={!isConnected || !isJoinedTarget}
              >
                Leave Room
              </Button>
            </div>
          </div>

          {joinedRooms.length > 0 && (
            <div className="flex flex-wrap items-center gap-1.5 text-xs">
              <span className="text-ink-subtle">Joined rooms:</span>
              {joinedRooms.map((id) => (
                <Badge key={id} variant="accent">
                  {id}
                </Badge>
              ))}
            </div>
          )}

          <form onSubmit={handleSendTestMessage} className="flex flex-col gap-2 sm:flex-row sm:items-end">
            <div className="flex-1">
              <Input
                label="Broadcast test message"
                type="text"
                value={testMessage}
                onChange={(e) => setTestMessage(e.target.value)}
                placeholder="Hello from browser session..."
                disabled={!isConnected || !isJoinedTarget}
              />
            </div>
            <Button
              type="submit"
              variant="primary"
              disabled={!isConnected || !isJoinedTarget || !testMessage.trim()}
            >
              <Send className="h-3.5 w-3.5" aria-hidden="true" />
              Send Test Message
            </Button>
          </form>

          <div className="space-y-2">
            <div className="flex items-center justify-between">
              <span className="text-xs font-medium text-ink-muted">
                Received protocol frames ({recentMessages.length})
              </span>
              <button
                type="button"
                onClick={clearMessages}
                className="inline-flex items-center gap-1 text-xs text-ink-subtle hover:text-ink"
              >
                <Trash2 className="h-3 w-3" aria-hidden="true" />
                Clear
              </button>
            </div>

            <div className="max-h-56 space-y-1.5 overflow-y-auto rounded-md border border-border bg-canvas/70 p-2 font-mono text-[11px]">
              {recentMessages.length === 0 ? (
                <p className="py-4 text-center text-ink-subtle">
                  No frames captured yet. Connect and join a room to verify live routing.
                </p>
              ) : (
                recentMessages.map((frame) => (
                  <div
                    key={frame.messageId}
                    className="rounded border border-border/60 bg-surface/60 px-2.5 py-1.5 text-ink-muted"
                  >
                    <div className="flex items-center justify-between text-[10px] text-ink-subtle">
                      <span className="font-semibold text-accent">{frame.type}</span>
                      <span>{frame.roomId ?? 'control'}</span>
                    </div>
                    <pre className="mt-1 overflow-x-auto whitespace-pre-wrap break-all text-ink">
                      {JSON.stringify(frame.payload)}
                    </pre>
                  </div>
                ))
              )}
            </div>
          </div>
        </div>
      )}
    </Card>
  )
}
