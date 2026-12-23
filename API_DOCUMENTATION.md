# Sync Engine — REST & WebSocket API Documentation

All REST APIs wrap payloads inside `ApiResponse<T>`:
```json
{
  "success": true,
  "message": "...",
  "data": {},
  "timestamp": "2026-12-10T18:00:00Z"
}
```
Validation/domain errors return `ErrorResponse` (`timestamp`, `status`, `error`, `message`, `path`, optional `validationErrors`). Protected endpoints require `Authorization: Bearer <accessToken>` unless marked **Public**.

---

## 1. System & Monitoring (`/api/v1/system` & `/actuator`)

| Method | Path | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/system/status` | Public | Application metadata, availability (`UP`/`DOWN`), profile, UTC timestamp |
| `GET` | `/api/v1/system/distributed-status` | Bearer JWT | Instance ID, Redis state (`UP`/`DEGRADED`/`DISABLED`), connectivity flags |
| `GET` | `/api/v1/system/sync-metrics` | Bearer JWT | `SyncPerformanceMetrics.Snapshot` (CRDT/Mongo/ACK/Redis/Chat/Execution/WS/RateLimit metrics) |
| `GET` | `/actuator/health`, `/liveness`, `/readiness` | Public (details on Auth) | Spring Boot Actuator health probes (`when-authorized` shows component tree) |
| `GET` | `/actuator/info` | Public | Application info metadata (no secrets/env in prod) |
| `GET` | `/actuator/prometheus` | Bearer JWT or `X-Metrics-Token` | Prometheus exposition format (`sync_engine_*`, `jvm_*`, `http_server_*`) |

---

## 2. Authentication (`/api/v1/auth`)

| Method | Path | Auth | Request / Cookie | Response (`data`) & Errors |
|---|---|---|---|---|
| `POST` | `/api/v1/auth/register` | Public (Rate Limited) | `{ username, email, password, confirmPassword }` | `201 Created`: `UserResponse` (`id`, `username`, `email`, `createdAt`). Errors: `400`, `409`, `429` |
| `POST` | `/api/v1/auth/login` | Public (Rate Limited) | `{ email, password }` | `200 OK` + `Set-Cookie: sync_refresh_token` (`HttpOnly`): `AuthResponse` (`accessToken`, `expiresInMs`, `user`). Errors: `401`, `429` |
| `POST` | `/api/v1/auth/refresh` | Refresh Cookie + CSRF Origin/Header | `sync_refresh_token` cookie + `Origin` / `X-Requested-With` | `200 OK`: rotated `AuthResponse` + new cookie. Errors: `401`, `403`, `429` |
| `POST` | `/api/v1/auth/logout` | Refresh Cookie + CSRF Origin/Header | `sync_refresh_token` cookie | `200 OK` + clears refresh cookie |
| `GET` | `/api/v1/auth/me` | Bearer JWT | — | `200 OK`: `UserResponse` |

---

## 3. Workspaces & Members (`/api/v1/workspaces`)

| Method | Path | Auth / Role | Description & Body |
|---|---|---|---|
| `POST` | `/api/v1/workspaces` | Member (Rate Limited) | `201 Created`: Create workspace `{ name, description }` (`WorkspaceResponse`) |
| `GET` | `/api/v1/workspaces` | Member | `200 OK`: List user's workspaces (`WorkspaceSummaryResponse[]`, sorted by `updatedAt DESC`) |
| `GET` | `/api/v1/workspaces/{workspaceId}` | Workspace Member | `200 OK`: `WorkspaceResponse` with member details |
| `PUT` | `/api/v1/workspaces/{workspaceId}` | `OWNER` / `ADMIN` | `200 OK`: Update `{ name, description }` |
| `DELETE` | `/api/v1/workspaces/{workspaceId}` | `OWNER` | `200 OK`: Delete workspace & associated resources |
| `POST` | `/api/v1/workspaces/{workspaceId}/members` | `OWNER` / `ADMIN` | `201 Created`: Add member by email `{ email, role }` |
| `GET` | `/api/v1/workspaces/{workspaceId}/members` | Workspace Member | `200 OK`: `WorkspaceMemberResponse[]` |
| `PUT` | `/api/v1/workspaces/{workspaceId}/members/{userId}/role` | `OWNER` | `200 OK`: Update member role `{ role }` |
| `DELETE` | `/api/v1/workspaces/{workspaceId}/members/me` | Non-Owner Member | `200 OK`: Leave workspace |
| `DELETE` | `/api/v1/workspaces/{workspaceId}/members/{userId}` | `OWNER` / `ADMIN` | `200 OK`: Remove member |

---

## 4. Workspace Files & Folders (`/api/v1/workspaces/{workspaceId}`)

| Method | Path | Body / Params | Response & Status |
|---|---|---|---|
| `GET` | `/files` | — | `200 OK`: Hierarchical `WorkspaceFileTreeNodeResponse[]` |
| `POST` | `/files` | `{ name, parentId, content }` | `201 Created`: `WorkspaceFileResponse` (`409` on duplicate path) |
| `POST` | `/folders` | `{ name, parentId }` | `201 Created`: `WorkspaceFileResponse` |
| `GET` | `/files/{fileId}` | — | `200 OK`: `WorkspaceFileResponse` (with recovered RGA text) |
| `PUT` | `/files/{fileId}/content` | `{ content, expectedRevision? }` | `200 OK`: Save content (`409` if optimistic revision mismatch) |
| `PUT` | `/files/{fileId}/materialize` | `{ content }` | `200 OK`: Persist CRDT-converged plaintext to `workspace_files` |
| `PATCH` | `/files/{fileId}` | `{ name }` | `200 OK`: Rename file/folder & cascade paths |
| `DELETE` | `/files/{fileId}` | — | `200 OK`: Delete file or recursive folder tree |

---

## 5. Document Revision History (`/api/v1/workspaces/{workspaceId}/files/{fileId}/revisions`)

| Method | Path | Params / Body | Description |
|---|---|---|---|
| `GET` | `/` | `?page=0&size=20` | `200 OK`: `RevisionPageResponse` (newest first, paginated) |
| `GET` | `/{revisionId}` | — | `200 OK`: `RevisionDetailResponse` (full immutable snapshot content & checksum) |
| `GET` | `/compare` | `?baseRevisionId=...&targetRevisionId=...` | `200 OK`: `RevisionDiffResponse` (line-level added/removed/unchanged diff) |
| `POST` | `/` | `{ message? }` | `201 Created`: Manual checkpoint `RevisionSummaryResponse` |
| `POST` | `/{revisionId}/restore` | `{ message? }` | `200 OK`: Restores content via CRDT operations (`RestoreRevisionResponse`) and appends a `RESTORATION` revision |

---

## 6. Workspace Chat (`/api/v1/workspaces/{workspaceId}/chat`)

| Method | Path | Params / Body | Description |
|---|---|---|---|
| `GET` | `/messages` | `?beforeCreatedAt=&beforeMessageId=&limit=50` | `200 OK`: Cursor-paginated `ChatHistoryResponse` (`limit <= 100`) |
| `POST` | `/messages` | `{ content, messageType, language?, parentMessageId?, clientMessageId? }` | `201 Created` (or `200 OK` on idempotent duplicate `clientMessageId`) |
| `PATCH` | `/messages/{messageId}` | `{ content }` | `200 OK`: Sender-only message edit (`edited=true`) |
| `DELETE` | `/messages/{messageId}` | — | `200 OK`: Soft delete (original sender or `OWNER`/`ADMIN`) |
| `POST` | `/read` | `{ lastReadMessageId }` | `200 OK`: Update read watermark (`ChatUnreadSummaryResponse`) |
| `GET` | `/unread` | — | `200 OK`: `ChatUnreadSummaryResponse` |

---

## 7. Remote Code Execution (`/api/v1/executions`)

| Method | Path | Body / Params | Description |
|---|---|---|---|
| `GET` | `/capabilities` | `?refresh=false` | `200 OK`: `ExecutionCapabilitiesResponse` (verified OnlineCompiler.io languages, provider limits, `interactiveStdinSupported=false`) |
| `POST` | `/` | `{ workspaceId, fileId?, fileName?, language, sourceCode, stdin? }` | `202 Accepted`: Queues execution job (`ExecutionResponse`) via `ExecutionProvider`. Errors: `400`, `403`, `429`, `503` |
| `GET` | `/{executionId}` | — | `200 OK`: Owner-only full `ExecutionResponse` (`stdout`, `stderr`, `compileOutput`, `exitCode`, `executionTimeMs`, `timedOut`, `outputTruncated`) |
| `GET` | `/{executionId}/status` | — | `200 OK`: Lightweight `ExecutionStatusResponse` |
| `POST` | `/{executionId}/cancel` | — | `200 OK`: Owner-only cancellation of active execution job |

---

## 8. WebSocket / STOMP Protocol (`/ws`)

- **Handshake & Auth:** Connect via WebSocket to `/ws` passing `Authorization: Bearer <accessToken>` in STOMP `CONNECT` headers.
- **Destinations:**
  - Publish frames (`WsEnvelope`): `/app/ws`
  - Personal ACKs & errors: `/user/queue/ws`
  - Workspace room fan-out (requires workspace membership): `/topic/rooms/{workspaceId}`
- **Primary `WsMessageType` Frames:**
  - Lifecycle & Rooms: `CONNECTED`, `CONNECTION_ACK`, `JOIN_ROOM`, `ROOM_JOINED`, `LEAVE_ROOM`, `PING`, `PONG`
  - CRDT Document Sync: `DOCUMENT_SYNC_REQUEST`, `DOCUMENT_SYNC_RESPONSE`, `DOCUMENT_OPERATION`, `DOCUMENT_OPERATION_ACK`, `DOCUMENT_OPERATION_BATCH`, `DOCUMENT_OPERATION_BATCH_ACK`, `DOCUMENT_LEAVE`
  - Presence & Cursors: `PRESENCE_JOIN`, `PRESENCE_LEAVE`, `PRESENCE_ACTIVITY`, `DOCUMENT_VIEW_STARTED`, `DOCUMENT_VIEW_STOPPED`, `CURSOR_UPDATE`, `SELECTION_UPDATE`, `PRESENCE_SNAPSHOT`, `USER_JOINED`, `USER_LEFT`, `DOCUMENT_VIEWERS_UPDATED`, `CURSOR_BROADCAST`, `SELECTION_BROADCAST`
  - Workspace Chat: `CHAT_MESSAGE`, `CHAT_MESSAGE_CREATED`, `CHAT_MESSAGE_UPDATED`, `CHAT_MESSAGE_DELETED`, `CHAT_TYPING`, `CHAT_READ_RECEIPT`, `CHAT_DELIVERY_ACK`
