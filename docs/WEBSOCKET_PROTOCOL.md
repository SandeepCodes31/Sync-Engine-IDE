# Sync Engine — WebSocket Communication Protocol (Phase 9)

## 1. Architecture Decision: STOMP over Spring WebSocket

Sync Engine standardizes on **STOMP over Spring WebSocket** rather than running an unframed raw WebSocket handler alongside STOMP:

- **Native Re-use:** Phases 6–7 already established Spring WebSocket (`/ws`) + `@EnableWebSocketMessageBroker` + `StompAuthChannelInterceptor` + `@stomp/stompjs`. Keeping a single protocol avoids duplicate WebSocket transports and preserves seamless forward compatibility with existing workspace file events and future CRDT message channels.
- **Native Destination Routing & Frame Headers:** STOMP natively carries per-frame headers (`Authorization` during `CONNECT`, destination paths on `SUBSCRIBE`/`SEND`) and clean heartbeat frames alongside structured application envelopes.

```text
React Frontend (useWebSocket / WebSocketManager / WebSocketClient)
        |   STOMP /ws (Bearer JWT in CONNECT header)
        v
Spring Boot WebSocket Endpoint (/ws, CorsProperties allowed origins)
        |
        v
StompAuthChannelInterceptor (JWT verification + destination authorization)
        |
        v
WebSocketGatewayController (@MessageMapping("/ws"))
        |
        v
WebSocketMessageRouter (protocol v1 validation, rate limit, duplicate messageId check)
        |
        +--> HeartbeatMessageHandler (CONNECTED, PING/PONG)
        +--> RoomMessageHandler (JOIN_ROOM, LEAVE_ROOM -> RoomManager)
        +--> CommunicationMessageHandler (CLIENT_MESSAGE -> ROOM_BROADCAST + MESSAGE_ACK)
        +--> SyncProtocolPlaceholderHandler (Phase 10 validated CRDT envelopes)
```

---

## 2. WebSocket Endpoint & Connection Lifecycle

- **Endpoint:** `ws://<host>:<port>/ws` (or `wss://...` in TLS deployments, configured via `VITE_WS_URL`).
- **Allowed Origins:** Enforced via `app.cors.allowed-origins` (`CorsProperties`).
- **Frame Size Limits:** 3 MB STOMP transport buffer (`MAX_MESSAGE_BYTES = 3 * 1024 * 1024`) and application payload content bound (`app.websocket.max-message-length`, default `65536` chars).

### Connection Lifecycle

1. Client obtains current JWT access token (refreshing single-flight via HttpOnly cookie if expired/missing in memory).
2. Client opens STOMP WebSocket to `/ws` passing `Authorization: Bearer <ACCESS_TOKEN>` in STOMP `CONNECT` headers (never in URL query parameters).
3. `StompAuthChannelInterceptor` validates signature, expiry, and enabled user status via `JwtService` + `UserDetailsServiceImpl` and binds `UserPrincipal` onto the WebSocket session.
4. `WebSocketLifecycleListener` registers `WebSocketConnectionMetadata` inside `InMemoryConnectionRegistry` (`ConnectionRegistry` interface) enforcing `maxConnectionsPerUser` (default `10`).
5. Client subscribes to `/user/queue/ws` and sends `CONNECTED` (or receives automatic ACK on subscribe). Server responds strictly to that `connectionId` with `CONNECTION_ACK`.
6. Upon disconnect, network failure, or heartbeat timeout eviction, `WebSocketLifecycleListener` / `WebSocketHeartbeatMonitor` removes the connection from `ConnectionRegistry` and evicts it from all rooms in `RoomManager`.

---

## 3. Authentication & Security Rules

- **No URL query-string tokens:** Long-lived JWTs are never placed in WebSocket URL query parameters and never logged in application logs.
- **No frontend-trusted identities:** `userId`, `username`, and `senderConnectionId` on outgoing events are always derived strictly from the server-verified `UserPrincipal` and `simpSessionId`.
- **Workspace/Room Authorization:** Each room ID matches a 24-character hex workspace ObjectId (`^[a-fA-F0-9]{24}$`). Both `StompAuthChannelInterceptor` (on `/topic/rooms/{roomId}`) and `RoomManager` (on `JOIN_ROOM`) call `WorkspaceAuthorizationService.requireWorkspaceMember(roomId, userId)`.
- **Strict Server-Side Recipients:** Client messages never accept recipient lists; `WebSocketMessageSender.broadcastToRoom` resolves active targets strictly from `RoomManager.getRoomConnectionIds(roomId)`.
- **Rate Limiting & Bounded Caches:** Per-connection sliding window (`maxMessagesPerWindow = 120` per `10s`) and FIFO recent-`messageId` ring (`seenMessageCacheSize = 500`) prevent flooding and replay bloat.

---

## 4. Standardized Versioned Message Envelope

All Phase 9 messages exchanged on `/app/ws` and `/user/queue/ws` conform to `WsEnvelope`:

```json
{
  "protocolVersion": 1,
  "messageId": "9f432b1c-8c7b-4f88-9020-2b05a1b0411a",
  "type": "JOIN_ROOM",
  "roomId": "675000000000000000000010",
  "correlationId": null,
  "timestamp": "2026-12-02T10:00:00Z",
  "payload": {
    "roomId": "675000000000000000000010"
  }
}
```

### Supported `WsMessageType` Values

- **Connection:** `CONNECTED`, `CONNECTION_ACK`, `CONNECTION_ERROR`, `DISCONNECTED`
- **Room Membership:** `JOIN_ROOM`, `ROOM_JOINED`, `LEAVE_ROOM`, `ROOM_LEFT`, `ROOM_ERROR`
- **Messaging:** `CLIENT_MESSAGE`, `SERVER_MESSAGE`, `ROOM_BROADCAST`, `MESSAGE_ACK`
- **Heartbeat:** `PING`, `PONG`
- **Phase 10 Sync-Ready Placeholders (validated structure only):** `DOCUMENT_SYNC_REQUEST`, `DOCUMENT_SYNC_RESPONSE`, `DOCUMENT_OPERATION`, `DOCUMENT_OPERATION_ACK`

---

## 5. Sample Protocol Payloads

### Join Room (`JOIN_ROOM` -> `ROOM_JOINED`)

Request (`/app/ws`):
```json
{
  "protocolVersion": 1,
  "messageId": "msg-join-1",
  "type": "JOIN_ROOM",
  "roomId": "675000000000000000000010",
  "correlationId": null,
  "timestamp": "2026-12-02T10:00:00Z",
  "payload": { "roomId": "675000000000000000000010" }
}
```

Response (`/user/queue/ws`):
```json
{
  "protocolVersion": 1,
  "messageId": "srv-...",
  "type": "ROOM_JOINED",
  "roomId": "675000000000000000000010",
  "correlationId": "msg-join-1",
  "timestamp": "2026-12-02T10:00:00.010Z",
  "payload": {
    "roomId": "675000000000000000000010",
    "connectionId": "sess-123",
    "userId": "675000000000000000000001",
    "username": "alice_dev",
    "participantCount": 2,
    "participantUserIds": ["675000000000000000000001", "675000000000000000000002"]
  }
}
```

### Room Broadcast & Acknowledgement (`CLIENT_MESSAGE` -> `ROOM_BROADCAST` + `MESSAGE_ACK`)

- `MESSAGE_ACK` with `"status": "ACCEPTED_FOR_ROUTING"` confirms the backend validated the frame, confirmed room membership, and dispatched it to currently joined room connections. Duplicate retries with an already-seen `messageId` return `"status": "DUPLICATE_IGNORED"` without re-broadcasting.
- **Delivery guarantee boundary:** Best-effort at-most-once broker dispatch over TCP WebSocket while connected; it does **not** guarantee client UI receipt after abrupt network drops (durable offline replay belongs to Phase 14).

### Structured Errors (`CONNECTION_ERROR` / `ROOM_ERROR`)

```json
{
  "protocolVersion": 1,
  "messageId": "srv-...",
  "type": "ROOM_ERROR",
  "roomId": "675000000000000000000099",
  "correlationId": "msg-join-99",
  "timestamp": "2026-12-02T10:00:02Z",
  "payload": {
    "code": "ROOM_ACCESS_DENIED",
    "message": "You do not have permission to join this room",
    "relatedMessageId": "msg-join-99",
    "timestamp": "2026-12-02T10:00:02Z",
    "recoverable": false
  }
}
```

---

## 6. Heartbeat & Timeout Trade-offs

- **Interval (`heartbeatIntervalMs = 15000`):** Lightweight STOMP + JSON `PING`/`PONG` every 15s keeps reverse proxies/NATs alive without excessive bandwidth overhead.
- **Timeout (`heartbeatTimeoutMs = 45000`):** 3x interval accommodates modern browser background-tab timer throttling while still reclaiming zombie sockets and room slots within 45s via a single shared scheduled task (`WebSocketHeartbeatMonitor`) — zero per-connection background threads.

---

## 7. Frontend Reconnection Policy

`WebSocketClient` exposes explicit states `DISCONNECTED | CONNECTING | CONNECTED | RECONNECTING | FAILED`:

- Exponential backoff (`1000ms` base, capped at `30000ms`) with `±25%` random jitter (`computeReconnectDelayMs`), max `6` attempts.
- Stops cleanly on intentional `disconnect()` or unrecoverable STOMP authentication errors (`AUTHENTICATION_FAILED` -> `FAILED`).
- Upon reconnection, automatically re-subscribes `/user/queue/ws`, sends `CONNECTED`, and replays `JOIN_ROOM` for every active `intendedRooms` entry.

---

## 8. Two-Browser Manual Verification

1. Start backend (`cd backend && .\mvnw.cmd spring-boot:run`) and frontend (`cd frontend && npm run dev`).
2. Browser A: sign in as User A, create a workspace, add User B as a member, and open **Workspace Details**.
3. Browser B (or Incognito): sign in as User B and open the same **Workspace Details** page.
4. Expand **WebSocket Protocol Diagnostics** -> click **Open Console** in both browsers -> click **Connect** -> click **Join Room** (room ID is pre-filled with the workspace ID).
5. Send a test message from Browser A and verify Browser B receives the `ROOM_BROADCAST` frame with `senderUsername`.
6. Click **Leave Room** or **Disconnect** in Browser B and confirm Browser A continues working and receives subsequent heartbeats (`Send Ping` -> `PONG`).
