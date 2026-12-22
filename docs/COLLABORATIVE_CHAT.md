# Phase 17 — Collaborative Chat System

Sync Engine includes a persistent, distributed, room-isolated **Collaborative Workspace Chat** system that operates alongside—but strictly independent from—the CRDT collaborative editing, revision history, and code execution pipelines. Chat messages never mutate document contents, CRDT operations, or document revisions.

---

## 1. Architecture Overview

```text
WorkspaceEditorPage (Toolbar Chat toggle + badge + notification)
   ├── WorkspaceChatPanel + CodeSnippetBlock (XSS-safe React JSX tokenizer)
   ├── useWorkspaceChat (Optimistic state, ACK reconciliation, Retry with clientMessageId)
   │
   ├── REST (/api/v1/workspaces/{workspaceId}/chat/*)
   │      ├── GET  /messages   (cursor-paginated chronological history + unread count)
   │      ├── POST /messages   (idempotent durable send)
   │      ├── PATCH /messages/{messageId}  (sender-only edit)
   │      ├── DELETE /messages/{messageId} (sender or OWNER/ADMIN soft delete)
   │      ├── POST /read       (monotonic per-user watermark)
   │      └── GET  /unread     (unread count & watermark)
   │
   └── Existing STOMP WebSocket (/ws -> /app/ws, /user/queue/ws)
          └── ChatWebSocketHandler (bounded chat-persist-worker pool offloads MongoDB I/O)
                 ├── ChatService -> MongoDB (chat_messages, chat_read_positions)
                 ├── CHAT_DELIVERY_ACK (emitted only AFTER durable MongoDB save)
                 └── ChatRealtimeBroadcaster
                        ├── Local Room Broadcast (WebSocketMessageSender)
                        └── Redis Pub/Sub (channel <prefix>:chat) -> DistributedEventRouter
```

---

## 2. MongoDB Schema & Indexes

All durable chat records live in MongoDB Atlas / MongoDB:

### `chat_messages` (`ChatMessageEntity`)
- **Fields:** `id`, `workspaceId`, `senderId`, `senderName`, `content`, `messageType` (`TEXT` | `CODE_SNIPPET`), `language` (`java` | `python` | `cpp` | `javascript` | `plaintext`), `parentMessageId`, `clientMessageId`, `createdAt` (UTC), `updatedAt` (UTC), `edited`, `deleted`, `deletedByUserId`, `deletedAt`.
- **Indexes:**
  - `idx_chat_ws_created_id`: `{ workspaceId: 1, createdAt: 1, _id: 1 }` for deterministic cursor pagination.
  - `idx_chat_ws_parent`: `{ workspaceId: 1, parentMessageId: 1 }` for reply previews.
  - `uniq_chat_ws_sender_client_msg` (`unique: true`): `{ workspaceId: 1, senderId: 1, clientMessageId: 1 }` for idempotent retry deduplication.

### `chat_read_positions` (`ChatReadPositionEntity`)
- **Fields:** `id` (`<workspaceId>:<userId>`), `workspaceId`, `userId`, `lastReadMessageId`, `lastReadCreatedAt`, `updatedAt`.
- **Indexes:**
  - `uniq_chat_read_ws_user` (`unique: true`): `{ workspaceId: 1, userId: 1 }`.
- Unread counts exclude messages authored by the user and soft-deleted messages (`deleted == false`). Watermarks only move forward monotonically.

---

## 3. WebSocket STOMP Messages & Redis Distribution

Reuses the existing `/ws` STOMP connection and `RoomManager` workspace room membership:

- **Client → Server (`/app/ws`):**
  - `CHAT_MESSAGE`: `{ content, messageType, language, parentMessageId, clientMessageId }`
  - `CHAT_TYPING`: `{ typing }` (ephemeral only; never saved in MongoDB; throttled to 1.2s / 5s TTL; auto-cleared on send, room leave, or WebSocket disconnect)
  - `CHAT_READ_RECEIPT`: `{ lastReadMessageId }`
- **Server → Client (`/user/queue/ws`):**
  - `CHAT_DELIVERY_ACK`: `{ workspaceId, clientMessageId, status, persisted, note, message? }`
    - `status`: `PERSISTED` (`persisted: true`), `DUPLICATE_IGNORED` (`persisted: true`), `RATE_LIMIT_EXCEEDED` (`persisted: false`), `REJECTED` (`persisted: false`), `PERSISTENCE_FAILED` (`persisted: false`)
  - `CHAT_MESSAGE_CREATED`
  - `CHAT_MESSAGE_UPDATED`
  - `CHAT_MESSAGE_DELETED`
  - `CHAT_TYPING`
  - `CHAT_READ_RECEIPT` (synced across active tabs of the same user)

### Redis Pub/Sub Integration
- Channel: `<app.redis.channel-prefix>:chat` (default `sync-engine:v1:chat`) registered in `RedisChannelRegistry`.
- Event types (`DistributedEventType`): `CHAT_MESSAGE_CREATED`, `CHAT_MESSAGE_UPDATED`, `CHAT_MESSAGE_DELETED`, `CHAT_TYPING`, `CHAT_READ_RECEIPT`.
- When Redis is disabled or temporarily unavailable, chat continues working cleanly on single-node deployments (`app.redis.enabled=false` or degraded fallback) without losing MongoDB persistence, and the chat header displays `Single-node`.

---

## 4. Security & Input Guardrails

- **Identity derivation:** `senderId` and `senderName` are always resolved server-side from the authenticated JWT principal and workspace membership; any client-supplied sender fields are ignored.
- **Authorization:** Every REST endpoint and STOMP frame enforces `WorkspaceAuthorizationService.requireWorkspaceMember(...)` and room membership. Edits are restricted strictly to the original sender; soft deletion is permitted to the original sender or workspace `OWNER` / `ADMIN`.
- **Rate limiting & limits:**
  - `TEXT` max length: `4,000` characters (`ChatService.MAX_TEXT_LENGTH`).
  - `CODE_SNIPPET` max length: `16,000` characters (`ChatService.MAX_CODE_SNIPPET_LENGTH`).
  - Sliding-window rate limit per `(workspaceId, userId)`: configurable via `app.chat.rate-limit-max-messages` (default `30`) and `app.chat.rate-limit-window-seconds` (default `10`), returning HTTP `429 Too Many Requests` on REST or `RATE_LIMIT_EXCEEDED` ACK on WebSocket.
- **XSS safety:** Raw snippet/text characters are preserved in MongoDB (NUL bytes stripped) and rendered exclusively via React JSX text nodes and pure React token spans in `CodeSnippetBlock` without `dangerouslySetInnerHTML`.

---

## 5. Verification

Run unit, integration, distributed Redis, and UI test suites:

- **Backend:**
  - `ChatServiceUnitTest` (unit validation, idempotency, rate limit, soft delete, cursor pagination, monotonic read positions)
  - `WorkspaceChatIntegrationTest` (MockMvc + live STOMP WebSocket + MongoDB + 50-message throughput benchmark `[CHAT_PERF_BENCHMARK]`)
  - `ChatDistributedIntegrationTest` (two Spring Boot instances + embedded Redis Pub/Sub cross-node delivery & failover)
- **Frontend:**
  - `frontend/src/chat/tests/WorkspaceChatUi.test.tsx` (toolbar toggle, unread badge & notifications, editor non-interference, snippet sharing, retry idempotency, edit/delete, XSS protection, typing indicator, reconnect catch-up)
