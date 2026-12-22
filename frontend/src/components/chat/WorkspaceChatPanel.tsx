import {
  AlertCircle,
  ArrowDown,
  Check,
  Code2,
  CornerUpLeft,
  Loader2,
  MessageSquare,
  Pencil,
  RefreshCw,
  Send,
  Trash2,
  X,
} from 'lucide-react'
import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent } from 'react'
import type {
  ChatCodeLanguage,
  ChatMessageItem,
  ChatMessageType,
  ChatTypingUser,
} from '../../types/chat'
import type { ConnectionStatus } from '../../types/editor'
import { Button } from '../ui/Button'
import { CodeSnippetBlock } from './CodeSnippetBlock'

const MAX_TEXT_CHARS = 4000
const MAX_CODE_CHARS = 16000

const CODE_LANGUAGES: Array<{ id: ChatCodeLanguage; label: string }> = [
  { id: 'java', label: 'Java' },
  { id: 'python', label: 'Python' },
  { id: 'cpp', label: 'C++' },
  { id: 'javascript', label: 'JavaScript' },
  { id: 'plaintext', label: 'Plain text' },
]

export interface WorkspaceChatPanelProps {
  workspaceName: string
  participantCount: number
  currentUserId: string | null
  canModerate: boolean
  connectionStatus: ConnectionStatus
  distributedDegraded?: boolean
  messages: ChatMessageItem[]
  hasMore: boolean
  isLoadingInitial: boolean
  isLoadingOlder: boolean
  historyError: string | null
  actionError: string | null
  typingUsers: ChatTypingUser[]
  onClose: () => void
  onRetryHistory: () => void
  onLoadOlder: () => void
  onSendMessage: (params: {
    content: string
    messageType: ChatMessageType
    language: string | null
    parentMessage: ChatMessageItem | null
  }) => void
  onRetryMessage: (clientMessageId: string) => void
  onEditMessage: (messageId: string, updatedContent: string) => Promise<void>
  onDeleteMessage: (messageId: string) => Promise<void>
  onTypingChange: (typing: boolean) => void
  onNearBottomChange: (nearBottom: boolean) => void
}

function formatMessageTime(iso: string): string {
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return ''
  return date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
}

function formatTypingBanner(typingUsers: ChatTypingUser[]): string | null {
  if (typingUsers.length === 0) return null
  if (typingUsers.length === 1) {
    return `${typingUsers[0].username} is typing...`
  }
  if (typingUsers.length === 2) {
    return `${typingUsers[0].username} and ${typingUsers[1].username} are typing...`
  }
  return `${typingUsers.length} people are typing...`
}

export function WorkspaceChatPanel({
  workspaceName,
  participantCount,
  currentUserId,
  canModerate,
  connectionStatus: _connectionStatus,
  messages,
  hasMore,
  isLoadingInitial,
  isLoadingOlder,
  historyError,
  actionError,
  typingUsers,
  onClose,
  onRetryHistory,
  onLoadOlder,
  onSendMessage,
  onRetryMessage,
  onEditMessage,
  onDeleteMessage,
  onTypingChange,
  onNearBottomChange,
}: WorkspaceChatPanelProps) {
  const [draft, setDraft] = useState('')
  const [messageType, setMessageType] = useState<ChatMessageType>('TEXT')
  const [snippetLanguage, setSnippetLanguage] = useState<ChatCodeLanguage>('javascript')
  const [replyTarget, setReplyTarget] = useState<ChatMessageItem | null>(null)
  const [editingMessageId, setEditingMessageId] = useState<string | null>(null)
  const [editDraft, setEditDraft] = useState('')
  const [isSavingEdit, setIsSavingEdit] = useState(false)
  const [deletingMessageId, setDeletingMessageId] = useState<string | null>(null)
  const [showJumpToBottom, setShowJumpToBottom] = useState(false)

  const scrollContainerRef = useRef<HTMLDivElement | null>(null)
  const nearBottomRef = useRef(true)
  const prevMsgCountRef = useRef(messages.length)

  const charLimit = messageType === 'CODE_SNIPPET' ? MAX_CODE_CHARS : MAX_TEXT_CHARS
  const trimmedNonEmpty = messageType === 'CODE_SNIPPET' ? draft.trim().length > 0 : draft.trim().length > 0
  const overLimit = draft.length > charLimit

  const scrollToBottom = () => {
    const el = scrollContainerRef.current
    if (!el) return
    el.scrollTop = el.scrollHeight
    nearBottomRef.current = true
    setShowJumpToBottom(false)
    onNearBottomChange(true)
  }

  useEffect(() => {
    scrollToBottom()
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  useEffect(() => {
    const grew = messages.length > prevMsgCountRef.current
    prevMsgCountRef.current = messages.length
    if (!grew) return
    if (nearBottomRef.current) {
      const el = scrollContainerRef.current
      if (el) {
        el.scrollTop = el.scrollHeight
      }
    } else {
      setShowJumpToBottom(true)
    }
  }, [messages.length])

  const handleScroll = () => {
    const el = scrollContainerRef.current
    if (!el) return
    const distanceFromBottom = el.scrollHeight - el.scrollTop - el.clientHeight
    const nearBottom = distanceFromBottom <= 48
    if (nearBottomRef.current !== nearBottom) {
      nearBottomRef.current = nearBottom
      onNearBottomChange(nearBottom)
    }
    if (nearBottom) {
      setShowJumpToBottom(false)
    }
  }

  const submitCurrentDraft = () => {
    if (!trimmedNonEmpty || overLimit) return
    const outgoingContent = messageType === 'CODE_SNIPPET' ? draft : draft.trim()
    onSendMessage({
      content: outgoingContent,
      messageType,
      language: messageType === 'CODE_SNIPPET' ? snippetLanguage : null,
      parentMessage: replyTarget,
    })
    setDraft('')
    setReplyTarget(null)
    scrollToBottom()
  }

  const handleFormSubmit = (e: FormEvent) => {
    e.preventDefault()
    submitCurrentDraft()
  }

  const handleTextareaKeyDown = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (messageType === 'TEXT' && e.key === 'Enter' && !e.shiftKey) {
      e.preventDefault()
      submitCurrentDraft()
    } else if (messageType === 'CODE_SNIPPET' && e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
      e.preventDefault()
      submitCurrentDraft()
    }
  }

  const handleSaveEdit = async (msgId: string) => {
    if (!editDraft.trim() || isSavingEdit) return
    setIsSavingEdit(true)
    try {
      await onEditMessage(msgId, editDraft)
      setEditingMessageId(null)
      setEditDraft('')
    } catch {
      // Action error banner displays backend error message
    } finally {
      setIsSavingEdit(false)
    }
  }

  const handleConfirmDelete = async (msgId: string) => {
    if (deletingMessageId) return
    setDeletingMessageId(msgId)
    try {
      await onDeleteMessage(msgId)
    } finally {
      setDeletingMessageId(null)
    }
  }

  const typingText = formatTypingBanner(typingUsers)

  return (
    <aside
      aria-label="Workspace Chat"
      className="flex h-full max-h-[28rem] shrink-0 flex-col border-t border-border bg-sidebar lg:max-h-none lg:w-80 lg:border-t-0 lg:border-l"
    >
      {/* Header */}
      <div className="flex items-center justify-between gap-2 border-b border-border px-3 py-2">
        <div className="min-w-0">
          <div className="flex items-center gap-1.5">
            <MessageSquare className="h-3.5 w-3.5 shrink-0 text-accent" aria-hidden="true" />
            <span className="truncate text-xs font-semibold tracking-tight text-ink">
              {workspaceName} Chat
            </span>
          </div>
          <div className="mt-0.5 flex items-center gap-2 text-[10px] text-ink-muted">
            <span>
              {participantCount} {participantCount === 1 ? 'participant' : 'participants'}
            </span>
          </div>
        </div>
        <button
          type="button"
          onClick={onClose}
          aria-label="Close workspace chat"
          title="Close chat panel"
          className="rounded p-1 text-ink-muted hover:bg-surface-elevated hover:text-ink"
        >
          <X className="h-3.5 w-3.5" aria-hidden="true" />
        </button>
      </div>

      {/* Action Error Banner */}
      {actionError && (
        <div
          role="alert"
          className="flex items-center gap-1.5 border-b border-red-500/30 bg-red-500/10 px-3 py-1.5 text-[11px] text-red-200"
        >
          <AlertCircle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
          <span className="truncate">{actionError}</span>
        </div>
      )}

      {/* Message List */}
      <div className="relative flex min-h-0 flex-1 flex-col">
        <div
          ref={scrollContainerRef}
          onScroll={handleScroll}
          className="flex-1 space-y-2.5 overflow-y-auto px-3 py-2.5"
        >
          {hasMore && (
            <div className="flex justify-center">
              <Button
                variant="secondary"
                size="sm"
                onClick={onLoadOlder}
                disabled={isLoadingOlder}
              >
                {isLoadingOlder ? 'Loading older...' : 'Load older messages'}
              </Button>
            </div>
          )}

          {isLoadingInitial && messages.length === 0 ? (
            <div className="flex items-center justify-center gap-2 py-8 text-xs text-ink-muted">
              <Loader2 className="h-4 w-4 animate-spin text-accent" aria-hidden="true" />
              <span>Loading chat history...</span>
            </div>
          ) : historyError && messages.length === 0 ? (
            <div className="rounded-md border border-red-500/30 bg-red-500/10 p-3 text-center text-xs text-red-200">
              <p className="mb-2">{historyError}</p>
              <Button
                variant="secondary"
                size="sm"
                leadingIcon={<RefreshCw className="h-3 w-3" />}
                onClick={onRetryHistory}
              >
                Retry
              </Button>
            </div>
          ) : messages.length === 0 ? (
            <div className="rounded-md border border-dashed border-border px-3 py-6 text-center text-xs text-ink-muted">
              No messages yet. Start a conversation or share a code snippet with your team.
            </div>
          ) : (
            messages.map((msg) => {
              const isOwn = Boolean(currentUserId && msg.senderId === currentUserId)
              const canEdit = isOwn && !msg.deleted && msg.deliveryState !== 'SENDING' && msg.deliveryState !== 'FAILED'
              const canDelete =
                (isOwn || canModerate) &&
                !msg.deleted &&
                msg.deliveryState !== 'SENDING' &&
                msg.deliveryState !== 'FAILED'
              const isEditing = editingMessageId === msg.id

              return (
                <div
                  key={msg.clientMessageId || msg.id}
                  data-testid={`chat-message-${msg.id}`}
                  className={`flex flex-col ${isOwn ? 'items-end' : 'items-start'}`}
                >
                  <div
                    className={`max-w-[92%] rounded-lg border px-2.5 py-2 text-xs ${
                      msg.deleted
                        ? 'border-border/60 bg-surface/40 text-ink-subtle'
                        : msg.deliveryState === 'FAILED'
                          ? 'border-red-500/40 bg-red-500/10 text-ink'
                          : isOwn
                            ? 'border-accent/40 bg-accent/15 text-ink'
                            : 'border-border bg-surface text-ink'
                    }`}
                  >
                    {/* Header: Sender + Timestamp */}
                    <div className="mb-1 flex items-center justify-between gap-2 text-[10px]">
                      <span className="font-semibold text-ink">
                        {isOwn ? `${msg.senderName} (you)` : msg.senderName}
                      </span>
                      <span className="shrink-0 text-ink-subtle">
                        {formatMessageTime(msg.createdAt)}
                        {msg.edited && !msg.deleted ? ' (edited)' : ''}
                      </span>
                    </div>

                    {/* Reply Quote */}
                    {msg.parentMessageId && !msg.deleted && (
                      <div className="mb-1.5 rounded border-l-2 border-accent/60 bg-canvas/70 px-2 py-1 text-[10px] text-ink-muted">
                        <span className="font-medium text-ink">
                          {msg.parentPreviewSender ?? 'Previous message'}:{' '}
                        </span>
                        <span className="break-words">
                          {msg.parentPreviewSnippet ?? 'Replied message'}
                        </span>
                      </div>
                    )}

                    {/* Content or Edit Form */}
                    {msg.deleted ? (
                      <p className="italic text-ink-subtle">This message was deleted</p>
                    ) : isEditing ? (
                      <div className="space-y-1.5">
                        <textarea
                          aria-label="Edit chat message"
                          value={editDraft}
                          onChange={(e) => setEditDraft(e.target.value)}
                          rows={msg.messageType === 'CODE_SNIPPET' ? 4 : 2}
                          className="w-full rounded border border-border bg-canvas px-2 py-1 text-xs text-ink focus:border-accent focus:outline-none"
                        />
                        <div className="flex justify-end gap-1.5">
                          <button
                            type="button"
                            onClick={() => {
                              setEditingMessageId(null)
                              setEditDraft('')
                            }}
                            className="rounded border border-border px-2 py-0.5 text-[10px] text-ink-muted hover:text-ink"
                          >
                            Cancel
                          </button>
                          <button
                            type="button"
                            disabled={isSavingEdit || !editDraft.trim()}
                            onClick={() => void handleSaveEdit(msg.id)}
                            className="inline-flex items-center gap-1 rounded bg-accent px-2 py-0.5 text-[10px] font-medium text-white hover:bg-accent-strong disabled:opacity-50"
                          >
                            <Check className="h-3 w-3" aria-hidden="true" />
                            Save
                          </button>
                        </div>
                      </div>
                    ) : msg.messageType === 'CODE_SNIPPET' ? (
                      <CodeSnippetBlock code={msg.content} language={msg.language} />
                    ) : (
                      <p className="whitespace-pre-wrap break-words leading-relaxed">
                        {msg.content}
                      </p>
                    )}

                    {/* Delivery status or Message actions */}
                    {msg.deliveryState === 'SENDING' && (
                      <p className="mt-1 text-[10px] text-ink-muted">Sending...</p>
                    )}

                    {msg.deliveryState === 'FAILED' && msg.clientMessageId && (
                      <div className="mt-1.5 flex items-center justify-between gap-2 text-[10px] text-red-200">
                        <span className="truncate">
                          {msg.deliveryError ?? 'Failed to deliver'}
                        </span>
                        <button
                          type="button"
                          onClick={() => onRetryMessage(msg.clientMessageId!)}
                          className="inline-flex shrink-0 items-center gap-1 rounded border border-red-400/40 bg-red-500/20 px-1.5 py-0.5 font-medium text-red-100 hover:bg-red-500/30"
                        >
                          <RefreshCw className="h-2.5 w-2.5" aria-hidden="true" />
                          Retry
                        </button>
                      </div>
                    )}

                    {!msg.deleted &&
                      !isEditing &&
                      msg.deliveryState !== 'SENDING' &&
                      msg.deliveryState !== 'FAILED' && (
                        <div className="mt-1.5 flex items-center justify-end gap-2 text-[10px] text-ink-muted">
                          <button
                            type="button"
                            onClick={() => setReplyTarget(msg)}
                            aria-label="Reply to message"
                            className="inline-flex items-center gap-0.5 hover:text-ink"
                          >
                            <CornerUpLeft className="h-2.5 w-2.5" aria-hidden="true" />
                            Reply
                          </button>
                          {canEdit && (
                            <button
                              type="button"
                              onClick={() => {
                                setEditingMessageId(msg.id)
                                setEditDraft(msg.content)
                              }}
                              aria-label="Edit message"
                              className="inline-flex items-center gap-0.5 hover:text-ink"
                            >
                              <Pencil className="h-2.5 w-2.5" aria-hidden="true" />
                              Edit
                            </button>
                          )}
                          {canDelete && (
                            <button
                              type="button"
                              disabled={deletingMessageId === msg.id}
                              onClick={() => void handleConfirmDelete(msg.id)}
                              aria-label="Delete message"
                              className="inline-flex items-center gap-0.5 hover:text-red-300 disabled:opacity-50"
                            >
                              <Trash2 className="h-2.5 w-2.5" aria-hidden="true" />
                              Delete
                            </button>
                          )}
                        </div>
                      )}
                  </div>
                </div>
              )
            })
          )}
        </div>

        {showJumpToBottom && (
          <button
            type="button"
            onClick={scrollToBottom}
            className="absolute bottom-2 left-1/2 inline-flex -translate-x-1/2 items-center gap-1 rounded-full border border-accent/50 bg-surface-elevated px-3 py-1 text-[11px] font-medium text-accent shadow-md hover:bg-surface"
          >
            <ArrowDown className="h-3 w-3" aria-hidden="true" />
            New messages
          </button>
        )}
      </div>

      {/* Typing Status */}
      {typingText && (
        <div
          aria-live="polite"
          className="border-t border-border/60 bg-canvas/40 px-3 py-1 text-[11px] italic text-ink-muted"
        >
          {typingText}
        </div>
      )}

      {/* Composer */}
      <form onSubmit={handleFormSubmit} className="border-t border-border bg-sidebar p-2.5">
        {replyTarget && (
          <div className="mb-1.5 flex items-center justify-between gap-2 rounded border border-border bg-surface px-2 py-1 text-[10px] text-ink-muted">
            <span className="truncate">
              Replying to <strong className="text-ink">{replyTarget.senderName}</strong>:{' '}
              {replyTarget.deleted ? 'Deleted message' : replyTarget.content.slice(0, 60)}
            </span>
            <button
              type="button"
              onClick={() => setReplyTarget(null)}
              aria-label="Cancel reply"
              className="shrink-0 text-ink-subtle hover:text-ink"
            >
              <X className="h-3 w-3" aria-hidden="true" />
            </button>
          </div>
        )}

        <div className="mb-1.5 flex items-center justify-between gap-2">
          <div className="flex items-center gap-1">
            <button
              type="button"
              onClick={() => setMessageType('TEXT')}
              className={`rounded px-2 py-0.5 text-[10px] font-medium ${
                messageType === 'TEXT'
                  ? 'bg-accent/20 text-accent'
                  : 'text-ink-muted hover:text-ink'
              }`}
            >
              Text
            </button>
            <button
              type="button"
              onClick={() => setMessageType('CODE_SNIPPET')}
              className={`inline-flex items-center gap-1 rounded px-2 py-0.5 text-[10px] font-medium ${
                messageType === 'CODE_SNIPPET'
                  ? 'bg-accent/20 text-accent'
                  : 'text-ink-muted hover:text-ink'
              }`}
            >
              <Code2 className="h-3 w-3" aria-hidden="true" />
              Snippet
            </button>
          </div>

          {messageType === 'CODE_SNIPPET' && (
            <select
              aria-label="Snippet language"
              value={snippetLanguage}
              onChange={(e) => setSnippetLanguage(e.target.value as ChatCodeLanguage)}
              className="rounded border border-border bg-surface px-1.5 py-0.5 text-[10px] text-ink focus:border-accent focus:outline-none"
            >
              {CODE_LANGUAGES.map((lang) => (
                <option key={lang.id} value={lang.id}>
                  {lang.label}
                </option>
              ))}
            </select>
          )}
        </div>

        <textarea
          aria-label={messageType === 'CODE_SNIPPET' ? 'Code snippet input' : 'Chat message input'}
          value={draft}
          onChange={(e) => {
            setDraft(e.target.value)
            onTypingChange(e.target.value.trim().length > 0)
          }}
          onKeyDown={handleTextareaKeyDown}
          rows={messageType === 'CODE_SNIPPET' ? 4 : 2}
          placeholder={
            messageType === 'CODE_SNIPPET'
              ? 'Paste code snippet (Ctrl+Enter to send)...'
              : 'Message team (Enter to send, Shift+Enter for newline)...'
          }
          className={`w-full resize-none rounded-md border border-border bg-surface px-2.5 py-1.5 text-xs text-ink placeholder:text-ink-subtle focus:border-accent focus:outline-none ${
            messageType === 'CODE_SNIPPET' ? 'font-mono' : ''
          }`}
        />

        <div className="mt-1.5 flex items-center justify-between gap-2">
          <span
            className={`font-mono text-[10px] ${
              overLimit ? 'text-red-300' : 'text-ink-subtle'
            }`}
          >
            {draft.length} / {charLimit}
          </span>
          <Button
            type="submit"
            size="sm"
            variant="primary"
            disabled={!trimmedNonEmpty || overLimit}
            leadingIcon={<Send className="h-3 w-3" />}
          >
            Send
          </Button>
        </div>
      </form>
    </aside>
  )
}
