# Sync Engine — System Architecture

Sync Engine is a distributed, real-time collaborative code editor combining a custom Replicated Growable Array (RGA) CRDT engine, STOMP WebSockets, Redis Pub/Sub cross-instance distribution, durable MongoDB persistence, browser IndexedDB offline recovery, line-level revision history, workspace chat, and Docker-isolated 4-language code execution.

---

## 1. High-Level System Architecture

```mermaid
flowchart LR
    B1["Browser Client A (React + Monaco + IndexedDB)"] -->|HTTPS / WSS| PX["Nginx Reverse Proxy"]
    B2["Browser Client B (React + Monaco + IndexedDB)"] -->|HTTPS / WSS| PX

    PX -->|"/api/*, /ws, /actuator/health"| BE1["Spring Boot Instance 1 (Java 21)"]
    PX -->|"/* (SPA Bundle)"| FE["Frontend Container (Nginx)"]

    BE1 <-->|"Pub/Sub + Ephemeral Presence + Rate Limits"| RD["Redis Cloud / Server"]
    BE1 -->|"Durable CRDT Ops, Snapshots, Revisions, Chat, Users"| MG["MongoDB Atlas"]
    BE1 -->|"Docker Socket (--network none, UID 65534)"| DK["Ephemeral Sandbox Containers (Java / Python / C++ / JS)"]

    PR["Prometheus (Internal Scrape)"] -->|"X-Metrics-Token"| BE1
    GR["Grafana"] --> PR
```

---

## 2. Core Data & Collaboration Flows

### A. Authentication & Security Flow
1. Clients register (`POST /api/v1/auth/register`) and log in (`POST /api/v1/auth/login`) using BCrypt password verification.
2. The backend issues a short-lived HMAC-SHA256 access JWT (`15 min`, held strictly in frontend memory in `authStore`) plus a `256-bit` SHA-256-hashed opaque refresh token in an `HttpOnly` `SameSite` cookie (`Path=/api/v1/auth`).
3. Refresh token rotation (`POST /api/v1/auth/refresh`) uses atomic conditional MongoDB updates (`findAndModify`) with reuse detection and `OriginCsrfProtectionFilter` validation.
4. Every REST endpoint and STOMP `CONNECT` / `SUBSCRIBE` / `SEND` frame is verified by `JwtAuthenticationFilter` / `StompAuthChannelInterceptor` and `WorkspaceAuthorizationService`.

### B. Custom RGA CRDT Real-Time Collaboration & Offline Recovery
```mermaid
sequenceDiagram
    participant Ed as Monaco Editor (Client A)
    participant CRDT as RgaDocument / RgaEngine
    participant IDB as IndexedDB Offline Store
    participant WS as Backend WS Router
    participant Mg as MongoDB (Async Batched)
    participant Rd as Redis Pub/Sub

    Ed->>CRDT: Local insert / delete
    CRDT-->>Ed: Immediate local update
    CRDT->>IDB: Queue PendingOperationRecord
    CRDT->>WS: DOCUMENT_OPERATION_BATCH
    WS->>WS: Validate causal predecessors & apply to session
    WS->>Rd: Publish remote batch to peer instances
    Rd-->>Ed: Deliver remote ops to connected peers
    WS->>Mg: Enqueue RgaAsyncPersistenceCoordinator
    Mg-->>WS: Atomic sequence & batch insert confirmed
    WS-->>Ed: DOCUMENT_OPERATION_BATCH_ACK (persisted=true)
    Ed->>IDB: Mark operations synced cleanly
```
- **Frontend $O(1)$ Cursor Cache:** `RgaDocument.ts` maintains a bounded sequential cursor cache (`64`-step local scan fallback) so large `10,000`-character pastes and deletes execute in tens of milliseconds without $O(N^2)$ list walks.
- **Durable Persistence & Compaction:** `RgaAsyncPersistenceCoordinator` coalesces per-document batches off the WebSocket inbound thread, persists idempotently to `rga_operations` (`unique (documentId, operationId)`), triggers snapshot compaction into `rga_snapshots` + `rga_documents`, and prunes drained per-document queues atomically.
- **Offline Recovery:** `IndexedDbOfflineStore` persists pending operations and snapshots across disconnects/refreshes per authenticated user scope (`userId:workspaceId:fileId`) and reconciles cleanly upon verified STOMP reconnection.

### C. Presence, Cursors, Chat & Revisions
- **Presence & Cursors:** Ephemeral workspace membership, active document viewers, and anchor-based cursor/selection decorations stay scoped to `/topic/rooms/{workspaceId}` and Redis TTL keys (never written permanently to MongoDB).
- **Collaborative Chat:** Independent pipeline (`chat_messages`, `chat_read_positions`) supporting cursor-based pagination, `TEXT` & `CODE_SNIPPET` messages, sender edits, soft deletion, typing indicators, unread counts, and optional Redis multi-instance fan-out.
- **Revision History:** `DocumentRevisionService` records immutable checkpoints (`INITIAL`, `AUTOMATIC`, `MANUAL`, `RESTORATION`) into `document_revisions`, computes line-level diffs via `RevisionDiffService`, and restores past versions by emitting valid CRDT replacement operations so collaborators stay synchronized.

### D. Remote Provider Code Execution Architecture
1. Authorized workspace members submit code (`POST /api/v1/executions`) for supported runtimes (`java`, `python`, `c`, `cpp`, `javascript`, `typescript`, `go`, `csharp`, `php`, `ruby`, `rust`).
2. `CodeExecutionService` enforces workspace permissions, source/stdin size caps, and per-user concurrency/rate limits, then delegates execution via the `ExecutionProvider` abstraction (`OnlineCompilerExecutionProvider`) to `POST https://api.onlinecompiler.io/api/run-code-sync/`.
3. Pre-run `stdin` (`input` parameter) is sent as part of the batch execution request; mid-run interactive stdin is explicitly disabled (`interactiveStdinSupported=false`), and backend API credentials never leave the Spring Boot backend.
