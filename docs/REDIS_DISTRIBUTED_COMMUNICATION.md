# Phase 12: Redis Pub/Sub & Distributed Real-Time Communication

## 1. Why Redis Is Required

Before Phase 12, Sync Engine stored WebSocket connections (`InMemoryConnectionRegistry`), workspace rooms (`RoomManager`), open document sessions (`DocumentCollaborationManager`), and presence/cursors/selections (`PresenceManager`, `CursorService`, `SelectionService`) strictly inside local JVM memory. While fast for a single backend server, two users connected to different Spring Boot instances could not see each other's presence, cursors, selections, or live CRDT edits.

Redis introduces a lightweight, shared distributed backplane so multiple independent Spring Boot backend instances cooperate seamlessly while each instance continues managing its own local WebSocket client connections.

## 2. Single-Instance Limitations vs. Distributed Architecture

```text
Frontend Clients (Monaco + CRDT + WebSocket)
      |                             |
      v (ws://...:8080/ws)          v (ws://...:8081/ws)
+----------------------+      +----------------------+
|  Backend Instance 1  |      |  Backend Instance 2  |
|  - Local WebSockets  |      |  - Local WebSockets  |
|  - RoomManager       |      |  - RoomManager       |
|  - PresenceManager   |      |  - PresenceManager   |
|  - CRDT Sessions     |      |  - CRDT Sessions     |
+----------+-----------+      +-----------+----------+
           |                              |
           +-------- Redis Pub/Sub -------+
                    & Ephemeral TTL Store
                 (Shared localhost:6379 / Private Redis)
```

Live STOMP/WebSocket session objects always stay in local JVM memory. Redis distributes only validated, sanitized collaboration events and temporary connection presence leases.

## 3. Redis Integration & Configuration

- **Dependency (`backend/pom.xml`):** `spring-boot-starter-data-redis` (Lettuce client + `StringRedisTemplate` + `RedisMessageListenerContainer`), compatible with Spring Boot `4.2.0` and Java `21`. Test scope uses `com.github.codemonstur:embedded-redis:1.4.3` for isolated multi-instance and outage tests.
- **Environment-Driven Configuration (`backend/src/main/resources/application.yml`):**
  ```yaml
  spring:
    data:
      redis:
        host: ${REDIS_HOST:localhost}
        port: ${REDIS_PORT:6379}
        username: ${REDIS_USERNAME:}
        password: ${REDIS_PASSWORD:}
        connect-timeout: ${REDIS_CONNECT_TIMEOUT:3000ms}
        timeout: ${REDIS_TIMEOUT:3000ms}
        ssl:
          enabled: ${REDIS_SSL_ENABLED:false}
        repositories:
          enabled: false

  app:
    redis:
      enabled: ${REDIS_ENABLED:true}
      instance-id: ${SYNC_INSTANCE_ID:}
      channel-prefix: ${REDIS_CHANNEL_PREFIX:sync-engine:v1}
      key-prefix: ${REDIS_KEY_PREFIX:sync-engine:v1}
      presence-ttl-seconds: ${REDIS_PRESENCE_TTL_SECONDS:45}
      heartbeat-refresh-ms: ${REDIS_HEARTBEAT_REFRESH_MS:15000}
      max-event-bytes: ${REDIS_MAX_EVENT_BYTES:131072}
      publish-timeout-ms: ${REDIS_PUBLISH_TIMEOUT_MS:2000}
  ```
- **Profiles & TLS:** Notice that Redis Cloud databases differ by plan: non-TLS endpoints (such as plaintext `redis://`) require `REDIS_SSL_ENABLED=false` (verified when plaintext TCP returns `-NOAUTH Authentication required`), while TLS-enabled plans use `REDIS_SSL_ENABLED=true`. `RedisConfiguration` configures Lettuce `autoReconnect(true)`, `pingBeforeActivateConnection(true)`, `SocketOptions.connectTimeout(3s)`, and `keepAlive(true)` via `LettuceClientConfigurationBuilderCustomizer`. `application-test.yml` disables Redis by default (`app.redis.enabled: false`) so single-instance unit/MVC tests run rapidly offline.

## 4. Pub/Sub Channel Design (`RedisChannelRegistry`)

| Channel Name | Purpose |
| :--- | :--- |
| `{channelPrefix}:crdt` | Cross-instance `CRDT_OPERATION` replication |
| `{channelPrefix}:presence` | `PRESENCE_JOIN`, `PRESENCE_LEAVE`, `PRESENCE_ACTIVITY`, `DOCUMENT_VIEW_CHANGED`, `INSTANCE_HEARTBEAT_SYNC` |
| `{channelPrefix}:cursor` | Document-scoped CRDT cursor updates (`CURSOR_UPDATE`) |
| `{channelPrefix}:selection` | Document-scoped CRDT selection updates (`SELECTION_UPDATE`) |
| `{channelPrefix}:room` | `ROOM_JOINED`, `ROOM_LEFT`, `ROOM_BROADCAST` fan-out |

## 5. Distributed Event Envelope & Validation (`DistributedEventEnvelope` & `DistributedEventValidator`)

Every event published to Redis uses `protocolVersion = 1`:
```json
{
  "eventId": "evt-...",
  "eventType": "CRDT_OPERATION",
  "protocolVersion": 1,
  "sourceInstanceId": "instance-alpha",
  "workspaceId": "675000000000000000000010",
  "roomId": "675000000000000000000010",
  "documentId": "675000000000000000000020",
  "userId": "675000000000000000000001",
  "connectionId": "conn-123",
  "timestamp": "2026-12-02T07:10:00Z",
  "payload": {}
}
```
Incoming messages from Redis are treated as untrusted: `RedisEventSubscriber` and `DistributedEventValidator` enforce size bounds (`<= maxEventBytes`), `protocolVersion == 1`, non-blank `eventId`/`sourceInstanceId`/`timestamp`, 24-hex workspace/room scope matching, required `documentId`/`userId` by event type, and reject any forbidden credential fields (`password`, `passwordHash`, `jwt`, `accessToken`, `refreshToken`, `secret`, `email`).

## 6. Instance Identity, Self-Origin & Duplicate Protection

- **Instance Identity (`InstanceIdentityService`):** Uses explicit `SYNC_INSTANCE_ID` if configured or generates a stable `inst-<hostname>-<shortUuid>` identifier for the JVM lifetime.
- **Loop Prevention (`DistributedEventRouter`):** Any incoming event whose `sourceInstanceId` matches this backend's `instanceId` is discarded immediately.
- **Duplicate Suppression:** A bounded LRU cache (`4096` recent `eventId`s) suppresses transient Pub/Sub duplicate event envelopes, while Phase 8 `CrdtDocumentSession` (`OperationProcessor`) retains exact per-operation idempotency by `operationId` (`ElementId`).

## 7. Distributed CRDT Operation Broadcasting

1. User A edits a document on Backend Instance 1.
2. Instance 1 validates room membership and replica ownership, runs Phase 8 RGA `OperationProcessor`, acknowledges User A (`DOCUMENT_OPERATION_ACK`), and delivers to Instance 1 local participants.
3. Instance 1 publishes `CRDT_OPERATION` to `{channelPrefix}:crdt`.
4. Backend Instance 2 receives the envelope via `RedisEventSubscriber -> DistributedEventRouter`, ignores self-origin/duplicates, and calls `DocumentCollaborationManager.handleDistributedOperation` -> `CollaborativeDocumentSession.applyRemoteInstanceOperation`.
5. Instance 2 applies the operation through its RGA processor (preserving causal dependency buffering and idempotency) and pushes `WsMessageType.DOCUMENT_OPERATION` exclusively to local participants of that `workspaceId:fileId`.

Redis Pub/Sub is transient: missed operations during disconnects continue using Phase 10's `DOCUMENT_SYNC_REQUEST` synchronization against converged document state (durable MongoDB CRDT log storage belongs to Phase 13).

## 8. Distributed Presence, Multi-Tab Aggregation, Cursors & Selections

`DistributedPresenceStore` stores strictly ephemeral operational state in Redis with automatic TTL expiration (`presenceTtlSeconds = 45s`, refreshed every `15s` by `RedisRecoveryCoordinator`):
- `{keyPrefix}:instance:{instanceId}` (TTL `45s`)
- `{keyPrefix}:conn:{connectionId}` (JSON `DistributedPresenceRecord` with owning `instanceId`, TTL `45s`)
- `{keyPrefix}:room:{roomId}:conns` (Set of live connection IDs in room; expired connections auto-pruned during reads)
- `{keyPrefix}:doc:{roomId}:{documentId}:conns` (Set of live connection IDs viewing file)
- `{keyPrefix}:cursor:{roomId}:{documentId}` (Hash of `{connectionId -> RemoteCursorState}`)
- `{keyPrefix}:selection:{roomId}:{documentId}` (Hash of `{connectionId -> RemoteSelectionState}`)

**Ownership & Multi-Instance Safety:**
- An instance only deletes `conn:{connectionId}` keys matching its own `instanceId`.
- Closing Tab 1 on Instance 1 removes Tab 1 while leaving Tab 2 on Instance 2 active (`userFullyOfflineInRoom: false`, `connectionCount: 1`).
- Remote cursor/selection updates retain Phase 11 immutable `CrdtAnchor` structures, deterministic `PresenceColorAssigner` colors, and timestamp-guarded remote caches (`cacheRemoteCursor` / `cacheRemoteSelection`) so stale reordered Pub/Sub events cannot overwrite newer cursor positions.
- Late joiners on Instance 2 immediately hydrate active cursors and selections originating from users connected to Instance 1.

## 9. Failure Handling, Recovery & Health Monitoring

- **Non-Fatal Startup:** `RedisMessageListenerContainer` disables blocking auto-startup (`setAutoStartup(false)`); `RedisRecoveryCoordinator` verifies Redis safely on `ApplicationReadyEvent` and scheduled heartbeats. If Redis is down at startup, Spring Boot starts cleanly in `DEGRADED` local-only mode.
- **Outage & Recovery:** Publish/store failures catch `RuntimeException`, flip `RedisHealthTracker` to `DEGRADED`, keep local room/CRDT collaboration active, and notify connected clients with `SERVER_MESSAGE` (`category: "DISTRIBUTED_STATUS"`, `status: "DEGRADED"`), displayed subtly in `EditorToolbar` as `Local sync only`. When Redis returns, `RedisRecoveryCoordinator` restarts the subscription container, renews all active local connection keys/cursors/selections, reconciles presence rooms, broadcasts `INSTANCE_HEARTBEAT_SYNC`, and notifies clients of recovery (`status: "UP"`).
- **Endpoints:**
  - Actuator health contributor `distributedCommunication` (`org.springframework.boot.health.contributor.HealthIndicator`) reports `UP` or `DEGRADED` without leaking hostnames or passwords.
  - `GET /api/v1/system/distributed-status` returns non-sensitive operational status (`instanceId`, `status`, `redisConnected`, `publisherAvailable`, `subscriberActive`, `lastStateChangeAt`).

## 10. Known Limitations

- Redis Pub/Sub does not replay missed messages across long client disconnects or while a backend instance had not opened a document session prior to another instance's unsaved edits (durable op-log persistence and replay belong to Phase 13).
- Horizontal load balancing and sticky-session proxy routing (NGINX/Kubernetes) are deferred to Phase 20.
- Formal high-concurrency throughput benchmarking belongs to Phase 19.

## 11. Local Windows Development Setup (PowerShell)

### Option A: Connect to Redis Cloud (Recommended for Multi-Instance Staging/Live Test)
Set the rotated credentials only in your active PowerShell sessions (never commit real passwords):
```powershell
$env:REDIS_HOST = 'friction-step-joyous-89285.db.redis.io'
$env:REDIS_PORT = '15939'
$env:REDIS_USERNAME = 'default'
$env:REDIS_PASSWORD = 'YOUR_NEW_ROTATED_PASSWORD'
$env:REDIS_SSL_ENABLED = 'false'
```

To verify connectivity directly with `redis-cli` (or use `RedisCloudLiveConnectivityTest` if `redis-cli` is not installed locally):
```powershell
redis-cli -h $env:REDIS_HOST -p $env:REDIS_PORT --user $env:REDIS_USERNAME --askpass
# Inside redis-cli:
# PING -> PONG
# SET sync-engine:test connected -> OK
# GET sync-engine:test -> "connected"
# DEL sync-engine:test -> (integer) 1

# Or run the isolated Java Lettuce + Two-Instance Redis Cloud test directly:
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21.0.12'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
cd backend
.\mvnw.cmd test -Dtest=RedisCloudLiveConnectivityTest
```
*Note on `redis-cli` for Windows:* `redis-cli` (client CLI only, not Redis server) is available inside WSL (`wsl redis-cli ...`) or via Redis's official Redis-CLI / Redis Insight tooling.

### Option B: Start Local Redis via Docker Compose
```powershell
docker compose -f docker-compose.redis.yml up -d
docker exec sync-engine-redis redis-cli ping
```

### Start Two Backend Instances (:8080 & :8081) Against Redis Cloud
```powershell
# Terminal 1 — Backend Instance A (:8080)
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21.0.12'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$env:SERVER_PORT = '8080'
$env:SYNC_INSTANCE_ID = 'backend-1'
$env:REDIS_ENABLED = 'true'
$env:REDIS_HOST = 'friction-step-joyous-89285.db.redis.io'
$env:REDIS_PORT = '15939'
$env:REDIS_USERNAME = 'default'
$env:REDIS_PASSWORD = 'YOUR_NEW_ROTATED_PASSWORD'
$env:REDIS_SSL_ENABLED = 'false'
cd backend
.\mvnw.cmd spring-boot:run

# Terminal 2 — Backend Instance B (:8081)
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21.0.12'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$env:SERVER_PORT = '8081'
$env:SYNC_INSTANCE_ID = 'backend-2'
$env:REDIS_ENABLED = 'true'
$env:REDIS_HOST = 'friction-step-joyous-89285.db.redis.io'
$env:REDIS_PORT = '15939'
$env:REDIS_USERNAME = 'default'
$env:REDIS_PASSWORD = 'YOUR_NEW_ROTATED_PASSWORD'
$env:REDIS_SSL_ENABLED = 'false'
cd backend
.\mvnw.cmd spring-boot:run
```

### Start Two Frontend Browsers & Verify Health
```powershell
# Terminal 3 — Client A (:5173 -> Backend A :8080)
cd frontend
npm run dev

# Terminal 4 — Client B (:5174 -> Backend B :8081)
cd frontend
$env:VITE_API_BASE_URL = 'http://localhost:8081/api/v1'
$env:VITE_WS_URL = 'ws://localhost:8081/ws'
npm run dev -- --port 5174

# Health & Distributed Status Check
Invoke-RestMethod http://localhost:8080/api/v1/system/distributed-status
Invoke-RestMethod http://localhost:8081/api/v1/system/distributed-status
```
Both `http://localhost:5173` and `http://localhost:5174` are permitted in `app.cors.allowed-origins` (`FRONTEND_ORIGIN` and `FRONTEND_SECONDARY_ORIGIN`) across REST, CSRF checks, and STOMP WebSocket origins.
