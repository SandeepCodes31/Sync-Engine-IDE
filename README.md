<div align="center">
  <p>
    <img src="./frontend/public/brand-logo.png" alt="Sync Engine Logo" width="72" />
  </p>
  <p>
    <img src="./frontend/public/brand-wordmark.png" alt="Sync Engine" height="44" />
  </p>

  <h3>A Distributed Real-Time Collaborative Development Environment</h3>

  <p>
    Sync Engine is a browser-based collaborative development platform that enables multiple developers to work together in shared coding workspaces through real-time editing, distributed synchronization, live collaboration, and isolated code execution.
  </p>

  <p>
    <img src="https://img.shields.io/badge/Java-21-ED8B00?style=flat-square&logo=openjdk&logoColor=white" alt="Java 21" />
    <img src="https://img.shields.io/badge/Spring%20Boot-4.2.0-6DB33F?style=flat-square&logo=springboot&logoColor=white" alt="Spring Boot 4.2.0" />
    <img src="https://img.shields.io/badge/React-19.3-61DAFB?style=flat-square&logo=react&logoColor=111" alt="React 19" />
    <img src="https://img.shields.io/badge/TypeScript-7.0-3178C6?style=flat-square&logo=typescript&logoColor=white" alt="TypeScript" />
    <img src="https://img.shields.io/badge/Yjs-CRDT-3B82F6?style=flat-square" alt="Yjs CRDT" />
    <img src="https://img.shields.io/badge/MongoDB-Persistence-47A248?style=flat-square&logo=mongodb&logoColor=white" alt="MongoDB" />
    <img src="https://img.shields.io/badge/Redis-Pub%2FSub-DC382D?style=flat-square&logo=redis&logoColor=white" alt="Redis" />
    <img src="https://img.shields.io/badge/Docker-Sandbox-2496ED?style=flat-square&logo=docker&logoColor=white" alt="Docker" />
  </p>
</div>

---

## Table of Contents

1. [Overview](#1-overview)
2. [Problem Statement](#2-problem-statement)
3. [Project Objectives](#3-project-objectives)
4. [Key Features](#4-key-features)
5. [Technology Stack](#5-technology-stack)
6. [System Architecture](#6-system-architecture)
7. [Project Structure](#7-project-structure)
8. [How Real-Time Collaboration Works](#8-how-real-time-collaboration-works)
9. [Authentication and Security](#9-authentication-and-security)
10. [Database Design](#10-database-design)
11. [API and Communication Architecture](#11-api-and-communication-architecture)
12. [Installation and Setup](#12-installation-and-setup)
13. [Environment Configuration](#13-environment-configuration)
14. [Running the Application](#14-running-the-application)
15. [Docker Setup](#15-docker-setup)
16. [Testing](#16-testing)
17. [Deployment](#17-deployment)
18. [Screenshots](#18-screenshots)
19. [Future Enhancements](#19-future-enhancements)
20. [Contributing](#20-contributing)
21. [License](#21-license)
22. [Author](#22-author)

---

## 1. Overview

Sync Engine is an incremental, full-stack collaborative browser IDE built around **Java 21 / Spring Boot**, **React 19 / TypeScript**, **Monaco Editor**, **Yjs CRDT**, **STOMP over WebSocket**, **MongoDB**, **Redis**, and **Docker**.

Authenticated developers can:

- Create and manage isolated coding workspaces and invite collaborators with granular roles.
- Manage nested workspace files and folders, import local files/folders, and edit multiple open file tabs concurrently in Monaco Editor.
- Edit shared documents simultaneously with automatic CRDT convergence, cursor/selection awareness, and live collaborator presence.
- Continue editing offline through browser IndexedDB persistence with automatic reconciliation on reconnect.
- Communicate in workspace-scoped real-time chat, monitor live notifications and activity streams, and search across workspaces, files, folders, and collaborators.
- Inspect immutable file revision snapshots, view line-level diffs, and restore prior revisions safely.
- Execute code directly from the toolbar or integrated terminal inside hardened, non-networked ephemeral Docker containers.

The codebase emphasizes **distributed systems reliability**, **stateless REST + authenticated WebSocket security**, **durable vs. ephemeral state separation**, and **container-isolated code execution**.

---

## 2. Problem Statement

Traditional local development workflows often create friction during live pair programming, technical interviews, mentoring, and collaborative debugging:

- **Environment fragmentation:** Developers work across mismatched local runtimes and editor setups, making ad-hoc collaboration slow to start.
- **Manual code sharing:** Syncing edits through screen sharing, patches, or frequent WIP commits interrupts flow and prevents simultaneous editing.
- **Concurrent editing conflicts:** Naive last-write-wins text syncing drops keystrokes or diverges when multiple participants type concurrently or reconnect after network drops.
- **Access control & isolation:** Sharing collaborative rooms requires workspace membership checks across both HTTP endpoints and WebSocket/STOMP subscriptions.
- **Untrusted execution risk:** Running arbitrary user-submitted code on a backend host exposes the server, filesystem, internal network, and databases unless strictly sandboxed.

Sync Engine addresses these challenges by combining CRDT synchronization (`Yjs`) for conflict-free document convergence, MongoDB as the durable source of truth, Redis Pub/Sub for optional horizontal fan-out, IndexedDB for offline resilience, and ephemeral Docker containers for code execution. While it provides strong isolation and resilience controls, multi-instance synchronization depends on Redis availability (`REDIS_ENABLED=true`) and sandbox execution requires access to a running Docker daemon.

---

## 3. Project Objectives

- Maintain **MongoDB** as the durable source of truth for users, workspaces, files, CRDT update logs/snapshots, revisions, chat messages, notifications, and activity logs.
- Use **Redis** strictly for cross-instance Pub/Sub event routing and short-lived presence TTLs, with clean single-node degradation when disabled.
- Deliver low-latency multi-user editing through **Yjs binary updates over STOMP** with causal persistence acknowledgements (`DOCUMENT_SYNC_COMPLETE`).
- Enforce workspace membership and RBAC consistently across REST APIs and WebSocket `CONNECT` / `SUBSCRIBE` / `SEND` frames.
- Prevent host or network compromise during code execution via fail-closed, non-root, `--network=none` Docker containers with strict CPU, memory, PID, output, and runtime bounds.

---

## 4. Key Features

### A. Authentication and User Management
- User registration, login, and logout (`BCryptPasswordEncoder` password hashing).
- Stateless HS256 **JWT access tokens** (`JwtService`) paired with **HttpOnly `sync_refresh_token` cookies** (`SameSite=Lax`, configurable `Secure`), refresh token rotation, and reuse detection (`TokenService`).
- Active session listing, individual session revocation, and bulk "revoke other sessions" management.
- Authenticated user profile management (`/api/v1/auth/me`, `/api/v1/settings/profile`) and multipart profile photo upload/retrieval/deletion backed by MongoDB GridFS (`ProfilePhotoService`, 5 MB upload ceiling).

### B. Workspace Management & RBAC
- Create, list, update, and delete workspaces; leave shared workspaces (`DELETE /api/v1/workspaces/{workspaceId}/members/me`).
- Direct member management and email-based workspace invitations (`WorkspaceInvitationController`) with accept/reject workflows and real-time sharing events (`SharingRealtimePublisher`).
- Enforced `WorkspaceRole` hierarchy (`WorkspaceAuthorizationService`, `WorkspaceService`, `WorkspaceInvitationService`):

| Role | Capabilities |
|---|---|
| `OWNER` | Full control: update or delete workspace, invite/add/remove members, assign/modify member roles (including `ADMIN`), manage files, chat moderation, run code, create/restore revisions. |
| `ADMIN` | Update workspace metadata, invite/add/remove non-owner members (`MEMBER`/`VIEWER`), manage files, moderate chat, run code, create/restore revisions. Cannot delete workspace or promote to `ADMIN`. |
| `MEMBER` | Read, create, rename, move, duplicate, import, edit, and delete files/folders; participate in real-time collaboration and chat; execute code; create/restore revisions. |
| `VIEWER` | Read-only inspection of workspace files, revision history/diffs, presence, and chat reading. Document mutations, file edits, execution mutations, and revision restorations are blocked. |

### C. Collaborative Code Editor
- **Monaco Editor** (`@monaco-editor/react`) with syntax highlighting, language-aware TS/JS diagnostics, configurable font size, tab size, word wrap, minimap, line numbers, bracket pair colorization, cursor style, layout density, and format-on-save (`IdeSettingsDialog` + `settingsStore`).
- Multi-tab editor (`EditorTabs`) with dirty tracking, drag-and-drop reordering, close others/all, reopen closed tabs, reveal in explorer, and file copy path.
- Interactive **File Explorer** (`FileExplorer`) supporting nested folders, search filtering, drag-and-drop move, duplicate, rename, delete, local file/folder upload (`POST /files/import`), and live tree sync across collaborators.
- **Command Palette** (`Ctrl+Shift+P`), **Quick Open** (`Ctrl+P`), single-row non-wrapping toolbar (`EditorToolbar`) showing actionable `Save` only when unsaved/pending, and **Editor Bottom Panel** (`Problems`, `Output`, `Terminal`, `History`).

### D. Real-Time Collaboration & Offline Recovery
- Live Yjs CRDT synchronization (`YjsCollaborationManager`, `YjsDocumentManager`, `YjsMonacoAdapter`) over STOMP (`/app/workspaces/{workspaceId}/crdt/{fileId}/*`).
- Live collaborator presence (`ACTIVE`/`IDLE`), per-document viewer lists, and remote cursor/selection awareness (`PresenceAndCursorHandler`, `PresenceManager`, `CursorManager`, `SelectionManager`).
- Browser **IndexedDB** offline cache (`OfflinePersistenceCoordinator`, `OfflineReconnectionMonitor`) scoped by user and workspace to retain edits across network drops or page refreshes and replay unacknowledged Yjs updates upon reconnection.

### E. Distributed Communication
- Optional **Redis Pub/Sub** (`REDIS_ENABLED=true`) bridging backend instances for CRDT relay (`YjsDistributedRelayService`), presence synchronization (`DistributedPresenceStore`), workspace sharing events, chat broadcasts, and activity streams (`RedisEventPublisher`, `RedisEventSubscriber`, `DistributedEventRouter`).
- Envelope validation (`DistributedEventValidator`), payload size guards (`131072` bytes default), and instance-origin filtering to prevent echo loops.
- Automatic single-node fallback when Redis is disabled or temporarily unreachable, surfacing readiness via `/actuator/health` and `/api/v1/system/distributed-status`.

### F. Communication, Notifications, Activity & Search
- **Collaborative Chat:** Workspace-scoped `TEXT` and `CODE_SNIPPET` messages, reply threading, author editing, soft deletion (`OWNER`/`ADMIN` moderation supported), typing indicators, unread counters, and read markers (`ChatController`, `ChatWebSocketHandler`).
- **Notifications & Recent Activity:** Persistent notification feed (`NotificationController`) and paginated workspace audit stream (`WorkspaceActivityController`) with category/actor/workspace filters, summary counts, and real-time STOMP delivery.
- **Global Search:** Authenticated cross-workspace search across workspaces, files, folders, and collaborators (`GET /api/v1/search`).

### G. Integrated Terminal & Remote Code Execution (OnlineCompiler.io)
- **Integrated Terminal (`IntegratedTerminal`, `terminalCommandEngine.ts`):** Uses `@xterm/xterm` + `@xterm/addon-fit` with virtual workspace commands (`help`, `cls`/`clear`, `pwd`, `cd`, `ls`/`dir`, `mkdir`, `touch`, `echo`, `exit`, `run`), a pre-run `Input (stdin)` bar, and `ArrowUp`/`ArrowDown` history.
- **Remote Provider Execution (`CodeExecutionService`, `ExecutionProvider`, `OnlineCompilerExecutionProvider`):** Delegates authenticated workspace executions via HTTPS to `https://api.onlinecompiler.io/api/run-code-sync/` via both the `Run` button and terminal commands (`node <file>`, `python`/`python3 <file>`, `javac <File.java>`, `java <ClassName>`, `g++ <file> [-o <out>]`, `./<out>`). Pre-run `stdin` (`input`) is supplied up front before clicking `Run`; interactive mid-run stdin streaming is not supported by OnlineCompiler.io's batch API.
- **Supported Languages (`ExecutionLanguage`):** **Java** (`openjdk-25`), **Python** (`python-3.14`), **C** (`gcc-15`), **C++** (`g++-15`), **JavaScript** (`nodejs-24`), **TypeScript** (`typescript-deno`), **Go** (`go-1.26`), **C#** (`dotnet-csharp-10`), **PHP** (`php-8.5`), **Ruby** (`ruby-4.0`), and **Rust** (`rust-1.93`).

### H. Revision History
- Persisted immutable document revisions (`DocumentRevisionEntity` in `document_revisions`) supporting `INITIAL`, `AUTO`, `MANUAL`, and `RESTORATION` checkpoints with SHA-256 content hashes, line/byte metadata, author attribution, line-by-line diffs (`RevisionDiffService`), preview inspection, and restoration into live collaborative sessions.

### I. Dashboard & Preferences
- **Dashboard (`DashboardPage`):** Time-aware greeting computed in **Indian Standard Time (`Asia/Kolkata`)**, workspace overview metrics (`Total Workspaces`, `Owned Workspaces`, `Shared With Me`), continue-working shortcut, recent workspaces, and recent activity feed.
- **Settings (`SettingsPage`):** Account profile & photo management, Editor defaults, Workspace defaults, Notification preferences, Appearance theme (`dark` / `light` / `system`, density, reduced motion), Terminal preferences (`localStorage`), password change, and active session management.

---

## 5. Technology Stack

| Layer | Technologies & Libraries (Verified from `pom.xml` & `package.json`) |
|---|---|
| **Frontend Core** | React `19.3.1`, TypeScript `~7.0.2`, Vite `8.4.0`, React Router DOM `7.18.7`, Tailwind CSS `v4.3.5` |
| **State & Data Fetching** | Zustand `5.1.0`, TanStack React Query `5.108.4` |
| **Editor, CRDT & Terminal** | `@monaco-editor/react` `4.7.0`, `yjs` `13.6.33`, `y-monaco` `0.1.6`, `y-protocols` `1.0.7`, `@stomp/stompjs` `7.5.0`, `@xterm/xterm` `6.0.0`, `@xterm/addon-fit` `0.11.0`, `lucide-react` `1.85.0`, IndexedDB |
| **Backend Core** | Java `21`, Spring Boot `4.2.0`, Maven Wrapper, Spring WebMVC, Spring Security, Bean Validation |
| **Real-Time & Messaging** | Spring WebSocket + STOMP message broker, Spring Data Redis (Pub/Sub + presence store) |
| **Persistence** | Spring Data MongoDB + MongoDB GridFS (`ProfilePhotoService`) |
| **Security & Auth** | `io.jsonwebtoken:jjwt` (`0.13.0`), BCrypt, `OriginCsrfProtectionFilter`, `StompAuthChannelInterceptor` |
| **Code Execution** | `ExecutionProvider` -> `OnlineCompilerExecutionProvider` (`https://api.onlinecompiler.io/api/run-code-sync/`) supporting 11 runtimes |
| **Observability** | Spring Boot Actuator (`/actuator/health`, `/actuator/info`, `/actuator/prometheus`), Micrometer Prometheus Registry, Grafana, cAdvisor |
| **Infrastructure & Proxy** | Docker, Docker Compose, Nginx (`nginxinc/nginx-unprivileged:1.27-alpine`) |
| **Testing & Quality** | Backend: JUnit 5, Spring Boot Test, Mockito, `embedded-redis` `1.4.3`; Frontend: Vitest `5.1.2`, React Testing Library `16.3.3`, `jsdom`, `oxlint` `1.94.0`; Load tests: `k6` (`performance-tests/`) |

---

## 6. System Architecture

```mermaid
flowchart TD
    DevA[Developer A Browser] --> FE[React 19 + Monaco + Yjs + xterm + IndexedDB]
    DevB[Developer B Browser] --> FE

    FE -->|HTTPS /api/v1/*| Proxy[Nginx Reverse Proxy]
    FE -->|WSS STOMP /ws| Proxy

    Proxy --> SB[Spring Boot Instance]

    subgraph Backend [Spring Boot Application]
        Sec[Security Filters & STOMP Interceptor]
        WS[Workspace, File, Revision, Search, Settings]
        Collab[CrdtSyncController & YjsAsyncPersistenceCoordinator]
        Presence[Presence & Chat Handlers]
        Exec[CodeExecutionService & OnlineCompilerExecutionProvider]
        Metrics[Actuator & Micrometer Prometheus]
    end

    SB --> Sec
    Sec --> WS
    Sec --> Collab
    Sec --> Presence
    Sec --> Exec

    WS --> Mongo[(MongoDB / GridFS)]
    Collab --> Mongo
    Presence --> Mongo
    Collab <-->|REDIS_ENABLED=true| Redis[(Redis Pub/Sub & Presence)]
    Presence <-->|REDIS_ENABLED=true| Redis
    Redis <--> SB2[Peer Spring Boot Instance]

    Exec -->|docker run --network=none| Sandbox[Ephemeral Language Containers]
    Prom[Prometheus] -->|Bearer Scrape Token| Metrics
    Grafana[Grafana] --> Prom
```

### Component Responsibilities

1. **React Frontend (`frontend/`):** Hosts workspace navigation, Monaco Editor bound to `Y.Doc`, offline IndexedDB queue, xterm.js integrated terminal, STOMP client (`WebSocketClient`), and centralized toolbar connection indicators.
2. **Spring Boot Backend (`backend/`):** Exposes stateless `/api/v1/*` REST APIs, handles WebSocket/STOMP sessions on `/ws`, enforces RBAC and rate limits, manages CRDT sequencing/persistence, and schedules sandboxed code execution jobs.
3. **Authentication & Authorization Layer:** `JwtAuthenticationFilter` + `OriginCsrfProtectionFilter` secure HTTP requests; `StompAuthChannelInterceptor` validates JWT on `CONNECT` and verifies workspace membership on `SUBSCRIBE` and `SEND`.
4. **MongoDB + GridFS:** Durable source of truth for workspace documents, CRDT update history/snapshots, file revisions, chat history, invitations, notifications, activity trails, preferences, and profile photos.
5. **Redis Pub/Sub:** Optional cross-instance coordination bus (`sync-engine:v1` channel/key prefix) broadcasting Yjs relays, presence updates, file events, chat, notifications, and workspace activities across horizontally scaled backend nodes.
6. **Docker Sandbox Executor:** Launches non-root, memory/CPU/PID-capped containers with `--network=none` for compilation and runtime execution without mutating workspace files unless explicitly saved.

---

## 7. Project Structure

```text
Sync Engine/
├── backend/
│   ├── Dockerfile
│   ├── mvnw / mvnw.cmd
│   ├── pom.xml
│   └── src/
│       ├── main/
│       │   ├── java/com/syncengine/
│       │   │   ├── activity/        # Workspace activity audit feed & real-time publisher
│       │   │   ├── chat/            # Collaborative workspace chat REST + STOMP handlers
│       │   │   ├── collaboration/   # Yjs async persistence & distributed relay
│       │   │   ├── config/          # Security, CORS, JWT, WebSocket, prod validators
│       │   │   ├── controller/      # Auth, Workspace, File, User, CRDT STOMP, System
│       │   │   ├── crdt/            # CRDT operations, models & custom RGA engine modules
│       │   │   ├── execution/       # ExecutionProvider, OnlineCompilerExecutionProvider, job service
│       │   │   ├── health/          # Execution provider & distributed Redis health indicators
│       │   │   ├── model/           # MongoDB @Document entities (User, Workspace, CRDT, etc.)
│       │   │   ├── notification/    # In-app notification persistence & controller
│       │   │   ├── presence/        # Room membership, cursors, selections, viewers
│       │   │   ├── redis/           # Lettuce config, Pub/Sub router, distributed presence
│       │   │   ├── revision/        # Immutable revisions, SHA-256 checks, diff & restore
│       │   │   ├── search/          # Global workspace/file/folder/collaborator search
│       │   │   ├── security/        # JWT, CSRF origin filter, STOMP interceptor, rate limits
│       │   │   ├── settings/        # User preferences & GridFS profile photo services
│       │   │   ├── sharing/         # Workspace invitations & real-time sharing events
│       │   │   └── websocket/       # Connection registry, gateway, protocol router
│       │   └── resources/           # application.yml, application-local.yml, application-prod.yml
│       └── test/java/com/syncengine/ # 48 unit & integration test classes
├── frontend/
│   ├── Dockerfile
│   ├── index.html                   # PNG favicon links & title "Sync Engine"
│   ├── nginx-frontend.conf
│   ├── package.json
│   ├── public/
│   │   ├── brand-logo.png           # Square Sync Engine emblem & browser favicon
│   │   ├── brand-wordmark.png       # Horizontal Sync Engine wordmark
│   │   └── runtime-config.js
│   └── src/
│       ├── chat/                    # Chat hooks & state integration
│       ├── collaboration/           # YjsCollaborationManager, YjsMonacoAdapter, cursors, selections
│       ├── components/              # UI, layout (Sidebar/Topbar), editor, chat, settings, sharing
│       ├── hooks/                   # React Query hooks for workspaces, activity, notifications
│       ├── offline/                 # IndexedDB persistence coordinator & reconnection monitor
│       ├── pages/                   # Login, Register, Dashboard, Workspaces, Editor, Settings, Help
│       ├── presence/                # PresenceManager & hooks
│       ├── services/                # Typed fetch API clients & YjsDocumentManager
│       ├── store/                   # Zustand auth, app, editor, and settings stores
│       ├── test/                    # Vitest + React Testing Library suites
│       └── websocket/               # StompTransport & WebSocketClient lifecycle manager
├── docs/                            # Protocol, CRDT, chat, presence, execution & screenshot dir
│   └── screenshots/
├── monitoring/                      # Prometheus alerts/config & Grafana dashboards/provisioning
├── nginx/                           # Reverse proxy configs (dev & TLS prod)
├── performance-tests/               # k6 load, stress, endurance & benchmark scripts
├── docker-compose.yml               # Local containerized stack (backend, frontend, proxy, monitoring)
├── docker-compose.redis.yml         # Standalone local Redis 7 container
├── docker-compose.prod.yml          # Production Compose stack with TLS & cAdvisor
└── .env.example                     # Safe environment variable template
```

---

## 8. How Real-Time Collaboration Works

> **Active Production Engine:** While earlier RGA synchronization modules remain in the codebase (`crdt/`), the active production collaborative editor (`WorkspaceEditorPage.tsx`) uses **Yjs (`Y.Doc` + `Y.Text('content')`)** paired with `y-monaco` (`MonacoBinding` wrapped by `YjsMonacoAdapter`) and `YjsCollaborationManager`.

### Step-by-Step Synchronization Workflow

1. **Authentication & Authorization:** The browser authenticates via `/api/v1/auth/login` (or `/refresh`), holds the short-lived JWT in memory (`authStore`), and opens an authenticated STOMP connection to `/ws` (`CONNECT` frame carries `Authorization: Bearer <token>`).
2. **STOMP Subscription Validation:** `StompAuthChannelInterceptor` verifies that the authenticated `UserPrincipal` is a current member of `{workspaceId}` before permitting subscriptions to `/topic/workspaces/{workspaceId}/docs/{fileId}`, `/topic/workspaces/{workspaceId}/presence`, `/topic/workspaces/{workspaceId}/events`, or `/user/queue/ws`.
3. **Document Open & Hydration:** Opening a file joins the Yjs room (`/app/workspaces/{workspaceId}/crdt/{fileId}/join`) with the client's encoded Yjs state vector. The server replies with the latest persisted `crdt_snapshots` entry plus trailing `crdt_updates` (`DOCUMENT_SYNC_RESPONSE`). If offline edits exist in browser IndexedDB (`OfflinePersistenceCoordinator`), `YjsDocumentManager` merges them cleanly before emitting deltas.
4. **Local Edit & Update Generation:** Typing in Monaco updates `Y.Text('content')` via `MonacoBinding`, emitting compact binary `Uint8Array` Yjs updates.
5. **Batching, Offline Guard & Transport:** `YjsDocumentManager` tracks pending updates (`updateId`, `clientSessionId`), stores them in IndexedDB for crash/offline safety, and sends Base64-encoded updates to `/app/workspaces/{workspaceId}/crdt/{fileId}/update`.
6. **Backend Sequencing & Durable Persistence:** `CrdtSyncController` authorizes the user (blocking `VIEWER` writes), deduplicates `updateId`, persists the update into MongoDB (`crdt_updates`) via `YjsAsyncPersistenceCoordinator` / `CrdtSyncService`, assigns a monotonic document sequence number, and broadcasts both an ACK (`DOCUMENT_SYNC_COMPLETE`) and the remote delta to `/topic/workspaces/{workspaceId}/docs/{fileId}`.
7. **Cross-Instance Fan-Out (when Redis enabled):** `YjsDistributedRelayService` publishes the update event to Redis Pub/Sub (`sync-engine:v1`), allowing peer backend instances to forward the delta to their locally connected WebSocket clients.
8. **Remote Application & Awareness:** Receiving clients ignore self-originated relays (`clientSessionId`), apply remote binary updates into their local `Y.Doc` (`Y.applyUpdate` with remote origin so `MonacoBinding` does not echo), and exchange cursor/selection awareness over `/app/workspaces/{workspaceId}/crdt/{fileId}/awareness`.
9. **Compaction:** Periodically (and via `/crdt/{fileId}/snapshot`), full `Y.Doc` state snapshots are persisted to `crdt_snapshots` so new joiners recover quickly without replaying unbounded update histories.

```mermaid
sequenceDiagram
    autonumber
    participant A as Developer A (Monaco + Yjs)
    participant IDB as IndexedDB (A)
    participant WS as Spring Boot STOMP + CrdtSyncController
    participant DB as MongoDB (crdt_updates)
    participant R as Redis Pub/Sub
    participant B as Developer B (Monaco + Yjs)

    A->>IDB: Store pending Yjs binary update (updateId)
    A->>WS: SEND /app/workspaces/{ws}/crdt/{file}/update
    WS->>WS: StompAuthChannelInterceptor + RBAC check (!VIEWER)
    WS->>DB: Deduplicate updateId & persist with monotonic sequence
    DB-->>WS: Persistence OK (seq = N)
    WS-->>A: Broadcast DOCUMENT_SYNC_COMPLETE (ACK)
    A->>IDB: Clear acknowledged update
    WS-->>B: Broadcast delta to /topic/workspaces/{ws}/docs/{file}
    WS->>R: Publish relay event (if REDIS_ENABLED=true)
    R-->>B: Relay via peer instance (if connected elsewhere)
    B->>B: Y.applyUpdate(doc, delta, remoteOrigin) -> MonacoBinding updates editor
```

---

## 9. Authentication and Security

Implemented backend and infrastructure security controls (verified in `SecurityConfig`, `JwtService`, `TokenService`, `OriginCsrfProtectionFilter`, `StompAuthChannelInterceptor`, `OnlineCompilerExecutionProvider`, and `ProdConfigurationValidator`):

- **JWT + Refresh Cookie Flow:** Access tokens are signed HS256 JWTs (`JWT_SECRET`, validated >= 32 bytes in `prod` by `ProdConfigurationValidator`). Refresh tokens are random opaque tokens hashed (`SHA-256`) before persistence in `refresh_tokens`, delivered via `HttpOnly` cookies scoped to `/api/v1/auth`, rotated on every `/refresh`, and revoked across the token family if reuse is detected.
- **Origin CSRF Filtering:** `OriginCsrfProtectionFilter` validates `Origin`/`Referer` headers on cookie-authenticated refresh/logout flows against configured `CORS_ALLOWED_ORIGINS`.
- **Security Headers:** Configured in `SecurityConfig` (`X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: strict-origin-when-cross-origin`, CSP `default-src 'self'; frame-ancestors 'none'; object-src 'none'`, HSTS, and `Permissions-Policy`).
- **Rate Limiting:** Sliding-window limits (`SecurityRateLimitService`) protect auth endpoints (`/register`, `/login`, `/refresh`), workspace creation, execution submissions, and WebSocket message rates (`WS_MAX_MESSAGES_PER_WINDOW`).
- **WebSocket & STOMP ACLs:** JWT checked at STOMP `CONNECT`; `ObjectId` format + workspace membership + role restrictions verified on `SUBSCRIBE` and `SEND`.
- **Remote Execution Isolation & Quota Protection:** `OnlineCompilerExecutionProvider` enforces HTTPS in `prod`, keeps `ONLINE_COMPILER_API_KEY` strictly on the backend (never forwarded to Vercel or logged), disables blind retries to prevent duplicate runs, validates payload sizes (`100 KB` source, `32 KB` stdin), caps execution duration (`10s` default / `30s` max), and enforces per-user + global provider rate limits (`50 req/min` < OnlineCompiler Free tier `60 req/min`).
- **Metrics Protection:** In `prod`, `/actuator/prometheus` and `/actuator/metrics` require a dedicated `METRICS_SCRAPE_TOKEN` via `MetricsScrapeAuthFilter`.

> **Security Scope Note:** Security controls rely on properly configured runtime secrets (`JWT_SECRET`, `ONLINE_COMPILER_API_KEY`, `METRICS_SCRAPE_TOKEN`, TLS termination at Nginx/reverse proxy with `COOKIE_SECURE=true`). Third-party execution runs inside OnlineCompiler.io's remote sandboxes (do not send application secrets or credentials inside code/stdin).

---

## 10. Database Design

Sync Engine uses **MongoDB** as its persistent database (with Spring Data MongoDB auto-indexing enabled) plus **GridFS** for uploaded user profile avatars.

| Collection (`@Document`) | Entity Class | Primary Purpose |
|---|---|---|
| `users` | `User` | Registered user accounts, hashed passwords, display names, and profile photo references. |
| `refresh_tokens` | `RefreshToken` | Hashed refresh tokens, device/session metadata, expiration, and rotation/revocation state. |
| `user_preferences` | `UserPreferencesEntity` | Persisted editor, workspace defaults, notification, appearance, and privacy preferences. |
| `workspaces` | `Workspace` | Workspace metadata (`name`, `description`, `ownerId`) and embedded `WorkspaceMember` list with `WorkspaceRole`. |
| `workspace_files` | `WorkspaceFile` | Hierarchical `FILE` and `FOLDER` metadata (`parentId`, `path`, `language`, `revision`) and fallback file content. |
| `workspace_invitations` | `WorkspaceInvitationEntity` | Pending/accepted/rejected/revoked email or user invitations with target role. |
| `crdt_documents` | `CrdtDocumentMetadata` | Active collaborative document sequence counters and snapshot version metadata. |
| `crdt_snapshots` | `CrdtSnapshot` | Binary Yjs state snapshots (`snapshotBase64` / `stateVector`) at specific sequence checkpoints. |
| `crdt_updates` | `CrdtUpdateRecord` | Ordered, deduplicated Yjs binary updates (`updateId`, `sequence`, author, timestamp). |
| `rga_documents` / `rga_snapshots` / `rga_operations` | `RgaDocumentEntity` / `RgaSnapshotEntity` / `RgaOperationEntity` | Custom RGA CRDT document metadata, snapshots, and operation logs retained alongside Yjs persistence modules. |
| `document_revisions` | `DocumentRevisionEntity` | Immutable revision history (`INITIAL`, `AUTO`, `MANUAL`, `RESTORATION`), SHA-256 checksum, author, and full content snapshot. |
| `chat_messages` / `chat_read_positions` | `ChatMessageEntity` / `ChatReadPositionEntity` | Workspace chat `TEXT` / `CODE_SNIPPET` history, replies, edits, soft deletes, and per-user read cursors. |
| `notifications` | `NotificationEntity` | Per-user notifications for invitations, membership changes, and workspace updates. |
| `workspace_activities` | `WorkspaceActivityEntity` | Chronological audit events across workspace, membership, file, revision, and collaboration actions. |

```mermaid
erDiagram
    USERS ||--o{ REFRESH_TOKENS : "owns sessions"
    USERS ||--|| USER_PREFERENCES : "configures"
    USERS ||--o{ WORKSPACES : "creates / owns"
    WORKSPACES ||--o{ WORKSPACE_INVITATIONS : "issues"
    WORKSPACES ||--o{ WORKSPACE_FILES : "contains"
    WORKSPACE_FILES ||--|| CRDT_DOCUMENTS : "tracks seq"
    WORKSPACE_FILES ||--o{ CRDT_SNAPSHOTS : "checkpoints"
    WORKSPACE_FILES ||--o{ CRDT_UPDATES : "appends ops"
    WORKSPACE_FILES ||--o{ DOCUMENT_REVISIONS : "versions"
    WORKSPACES ||--o{ CHAT_MESSAGES : "hosts chat"
    WORKSPACES ||--o{ WORKSPACE_ACTIVITIES : "audits"
    USERS ||--o{ NOTIFICATIONS : "receives"
```

---

## 11. API and Communication Architecture

### REST API Endpoints (`/api/v1`)

Unless noted as **Public**, endpoints require `Authorization: Bearer <accessToken>` and verify workspace membership / roles where `{workspaceId}` is present.

#### Authentication & Users
| Method | Endpoint | Auth / Access | Description |
|---|---|---|---|
| `POST` | `/api/v1/auth/register` | Public (rate-limited) | Register a new developer account. |
| `POST` | `/api/v1/auth/login` | Public (rate-limited) | Authenticate credentials; returns JWT + sets `HttpOnly` refresh cookie. |
| `POST` | `/api/v1/auth/refresh` | Refresh cookie + Origin CSRF | Rotate refresh token and issue a fresh JWT access token. |
| `POST` | `/api/v1/auth/logout` | Refresh cookie + Origin CSRF | Revoke current refresh session and clear cookie. |
| `GET` | `/api/v1/auth/me` | Authenticated | Retrieve current authenticated user profile. |
| `GET` | `/api/v1/users/search` | Authenticated | Search users by username/email for workspace sharing. |

#### Workspaces, Sharing & Invitations
| Method | Endpoint | Access | Description |
|---|---|---|---|
| `GET` / `POST` | `/api/v1/workspaces` | Authenticated | List accessible workspaces or create a new workspace. |
| `GET` | `/api/v1/workspaces/shared` | Authenticated | List workspaces shared with the user and overview stats. |
| `GET` | `/api/v1/workspaces/{workspaceId}` | Workspace Member | Fetch workspace metadata and member list. |
| `PUT` | `/api/v1/workspaces/{workspaceId}` | `OWNER` / `ADMIN` | Update workspace name and description. |
| `DELETE` | `/api/v1/workspaces/{workspaceId}` | `OWNER` | Permanently delete workspace and associated records. |
| `GET` / `POST` | `/api/v1/workspaces/{workspaceId}/members` | Member (`GET`) / `OWNER`,`ADMIN` (`POST`) | List or add workspace members directly. |
| `PUT` | `/api/v1/workspaces/{workspaceId}/members/{userId}/role` | `OWNER` / `ADMIN` (owner for `ADMIN`) | Update a member's workspace role. |
| `DELETE` | `/api/v1/workspaces/{workspaceId}/members/me` | Non-owner Member | Leave a shared workspace. |
| `DELETE` | `/api/v1/workspaces/{workspaceId}/members/{userId}` | `OWNER` / `ADMIN` | Remove a member from the workspace. |
| `GET` / `POST` | `/api/v1/workspaces/{workspaceId}/invitations` | `OWNER` / `ADMIN` | List or create workspace invitations. |
| `DELETE` | `/api/v1/workspaces/{workspaceId}/invitations/{invitationId}` | `OWNER` / `ADMIN` | Revoke a pending workspace invitation. |
| `GET` | `/api/v1/invitations` | Authenticated | List pending invitations for the current user. |
| `POST` | `/api/v1/invitations/{invitationId}/accept` / `reject` | Invitee | Accept or reject an invitation. |

#### Files, Folders & Revisions
| Method | Endpoint | Access | Description |
|---|---|---|---|
| `GET` | `/api/v1/workspaces/{workspaceId}/files` | Member | Retrieve hierarchical file/folder tree. |
| `POST` | `/api/v1/workspaces/{workspaceId}/files` | `OWNER` / `ADMIN` / `MEMBER` | Create a new file. |
| `POST` | `/api/v1/workspaces/{workspaceId}/folders` | `OWNER` / `ADMIN` / `MEMBER` | Create a new folder. |
| `GET` | `/api/v1/workspaces/{workspaceId}/files/{fileId}` | Member | Load file metadata and persisted content. |
| `PUT` | `/api/v1/workspaces/{workspaceId}/files/{fileId}/content` | `OWNER` / `ADMIN` / `MEMBER` | Save file content (`Ctrl+S` / manual save). |
| `PUT` | `/api/v1/workspaces/{workspaceId}/files/{fileId}/materialize` | `OWNER` / `ADMIN` / `MEMBER` | Materialize converged CRDT state to file storage. |
| `PATCH` | `/api/v1/workspaces/{workspaceId}/files/{fileId}` | `OWNER` / `ADMIN` / `MEMBER` | Rename file or folder. |
| `PATCH` | `/api/v1/workspaces/{workspaceId}/files/{fileId}/move` | `OWNER` / `ADMIN` / `MEMBER` | Move file or folder to a new parent folder. |
| `POST` | `/api/v1/workspaces/{workspaceId}/files/{fileId}/duplicate` | `OWNER` / `ADMIN` / `MEMBER` | Duplicate file or folder. |
| `POST` | `/api/v1/workspaces/{workspaceId}/files/import` | `OWNER` / `ADMIN` / `MEMBER` | Batch-import local files/folders preserving relative paths. |
| `DELETE` | `/api/v1/workspaces/{workspaceId}/files/{fileId}` | `OWNER` / `ADMIN` / `MEMBER` | Delete file or folder subtree. |
| `GET` | `/api/v1/workspaces/{workspaceId}/files/{fileId}/revisions` | Member | Paginated file revision history. |
| `GET` | `/api/v1/workspaces/{workspaceId}/files/{fileId}/revisions/compare` | Member | Line-by-line diff between two revision IDs. |
| `GET` | `/api/v1/workspaces/{workspaceId}/files/{fileId}/revisions/{revisionId}` | Member | Retrieve full revision snapshot content with SHA-256 verification. |
| `POST` | `/api/v1/workspaces/{workspaceId}/files/{fileId}/revisions` | `OWNER` / `ADMIN` / `MEMBER` | Create manual revision checkpoint. |
| `POST` | `/api/v1/workspaces/{workspaceId}/files/{fileId}/revisions/{revisionId}/restore` | `OWNER` / `ADMIN` / `MEMBER` | Restore historical revision and broadcast update to live session. |

#### Code Execution, Chat, Activity, Notifications, Search, Settings & System
| Method | Endpoint | Access | Description |
|---|---|---|---|
| `GET` | `/api/v1/executions/capabilities` | Authenticated | Report OnlineCompiler.io provider readiness, limits, `interactiveStdinSupported=false`, and supported runtimes. |
| `GET` | `/api/v1/executions/history` | Workspace Member | Recent execution runs for a workspace (`?workspaceId=...`). |
| `POST` | `/api/v1/executions` | Workspace Member (rate-limited) | Submit code execution job (supports `compileOnly`, batch `stdin`). |
| `GET` | `/api/v1/executions/{executionId}` / `/status` | Job Owner | Poll full execution output or lightweight status. |
| `POST` | `/api/v1/executions/{executionId}/stdin` | Job Owner | Returns `400` with explicit non-interactive notice on OnlineCompiler.io. |
| `POST` | `/api/v1/executions/{executionId}/cancel` | Job Owner | Cancel active/queued execution job. |
| `GET` / `POST` | `/api/v1/workspaces/{workspaceId}/chat/messages` | Workspace Member | Paginated chat history or create message (`TEXT` / `CODE_SNIPPET`). |
| `PATCH` / `DELETE` | `/api/v1/workspaces/{workspaceId}/chat/messages/{messageId}` | Author (`PATCH`) / Author,`OWNER`,`ADMIN` (`DELETE`) | Edit or soft-delete chat message. |
| `POST` / `GET` | `/api/v1/workspaces/{workspaceId}/chat/read` & `/unread` | Workspace Member | Mark chat read up to message ID or fetch unread count. |
| `GET` | `/api/v1/activity`, `/activity/summary`, `/activity/{id}`, `/workspaces/{id}/activity` | Authorized Member | Query chronological workspace activity feed and category summary counts. |
| `GET` / `PATCH` / `POST` | `/api/v1/notifications`, `/unread-count`, `/{id}/read`, `/read-all` | Authenticated | List notifications, count unread, mark one or all read. |
| `GET` | `/api/v1/search` | Authenticated | Global search across accessible workspaces, files, folders, and collaborators. |
| `GET` / `PATCH` / `POST` / `DELETE` | `/api/v1/settings/*`, `/profile-photos/{photoId}` | Authenticated (`GET /profile-photos/*` public) | Read/update profile, editor, workspace, notification, appearance, privacy settings, password, active sessions, and GridFS avatar photos. |
| `GET` | `/api/v1/system/status`, `/distributed-status`, `/sync-metrics` | `/status` Public; others Authenticated | Backend health, Redis multi-instance readiness, and CRDT sync/persistence telemetry. |

### WebSocket / STOMP Architecture

- **Handshake Endpoint:** `/ws` (native WebSocket with JWT verified on STOMP `CONNECT`).
- **Broker Prefixes:** `/topic` (room/document broadcasts), `/queue` & `/user` (user-targeted control & execution streams), `/app` (application message mappings).
- **Primary Client `SEND` Destinations:**
  - `/app/ws` — Unified room, chat, heartbeat, and presence envelopes (`WebSocketGatewayController`).
  - `/app/workspaces/{workspaceId}/crdt/{fileId}/{join|update|sync-response|snapshot|awareness}` — Yjs collaboration lifecycle (`CrdtSyncController`).
  - `/app/workspaces/{workspaceId}/presence/{join|leave}` & `/app/workspaces/{workspaceId}/sync` — Presence & workspace sync (`WorkspaceCollaborationController`).
  - `/app/executions/{executionId}/stdin` — Live STOMP stdin streaming (`CodeExecutionController`).
- **Primary Server Broadcast Topics & Queues:**
  - `/topic/workspaces/{workspaceId}/docs/{fileId}` — Authoritative Yjs sync responses, ACKs, deltas, snapshots, and awareness updates.
  - `/topic/workspaces/{workspaceId}/presence` — Collaborator join/leave/activity/viewers/cursor/selection updates.
  - `/topic/workspaces/{workspaceId}/events` — File tree mutations and execution completion events.
  - `/user/queue/ws` — Personal notifications, sharing updates, activity updates, and WebSocket ACKs/errors.
  - `/user/queue/executions` — Live `stdout`/`stderr` streaming and terminal status notifications for the owning user.

---

## 12. Installation and Setup

### Prerequisites

- **Java 21 LTS** (required by `backend/pom.xml`)
- **Node.js 22+** (or 20+) & **npm**
- **Maven** (optional — Maven Wrapper `backend/mvnw.cmd` / `backend/mvnw` is included)
- **MongoDB** (MongoDB Atlas URI or local MongoDB instance)
- **Redis** (optional for single-node local mode; required when `REDIS_ENABLED=true` for distributed coordination)
- **Docker** *(optional — only needed for local containerized builds via `docker-compose.yml`, never required for code execution)*

### 1. Clone the Repository

```powershell
git clone https://github.com/SandeepCodes31/Sync-Engine-IDE.git
cd "Sync Engine"
```

### 2. Configure OnlineCompiler.io API Key (for Code Execution)

Obtain an API key from [OnlineCompiler.io](https://onlinecompiler.io/) (Free tier includes `100,000` runs/month, `60 req/min`, `4` concurrent runs, `30s` max timeout, `512 MB` max memory) and set `ONLINE_COMPILER_API_KEY` in `backend/.env` or your runtime environment:

```powershell
$env:ONLINE_COMPILER_API_KEY = "<your-onlinecompiler-api-key>"
```

### 3. Configure Environment Variables

Copy the template environment file before running locally or via Compose:

```powershell
Copy-Item .env.example .env
```

If running the Spring Boot backend directly from `backend/` during development, also ensure `.env` or `backend/.env` provides your `MONGODB_URI` and `JWT_SECRET` (see [Environment Configuration](#13-environment-configuration)).

### 4. Install Dependencies

**Backend (PowerShell):**
```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21"   # Adjust to your JDK 21 installation path
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
cd backend
.\mvnw.cmd test-compile
```

**Frontend (PowerShell):**
```powershell
cd frontend
npm ci
```

---

## 13. Environment Configuration

Spring Boot loads environment variables and optional `.env` files (`optional:file:.env[.properties]`, `optional:file:backend/.env[.properties]`) in `backend/src/main/resources/application.yml`.

### Key Environment Variables

| Variable | Example / Default | Required | Purpose |
|---|---|---|---|
| `SPRING_PROFILES_ACTIVE` | `dev` / `local` / `prod` | Recommended | Selects active Spring Boot configuration profile. |
| `SERVER_PORT` | `8080` | No | Backend HTTP & WebSocket server port. |
| `MONGODB_URI` | `mongodb://localhost:27017` | **Yes** | MongoDB / MongoDB Atlas connection string. |
| `MONGODB_DATABASE` | `sync_engine` | No | Target MongoDB database name (`sync_engine_local` in `local` profile). |
| `JWT_SECRET` | `<32+ byte random string>` | **Yes (`prod`)** | HS256 signing secret (enforced >= 32 bytes in `prod`). |
| `JWT_ACCESS_TOKEN_EXPIRATION` | `900000` | No | Access token TTL in milliseconds (15 min default). |
| `JWT_REFRESH_TOKEN_EXPIRATION` | `604800000` | No | Refresh token TTL in milliseconds (7 days default). |
| `FRONTEND_ORIGIN` | `http://localhost:5173` | **Yes (`prod`)** | Allowed primary CORS / CSRF origin. |
| `FRONTEND_SECONDARY_ORIGIN` | `http://localhost:5174` | No | Optional secondary local origin for multi-origin testing. |
| `COOKIE_SECURE` | `false` (`true` in `prod`) | Recommended | Sets `Secure` attribute on `sync_refresh_token` cookie over HTTPS. |
| `COOKIE_SAME_SITE` | `Lax` | No | Refresh cookie `SameSite` policy. |
| `REDIS_ENABLED` | `true` (`false` in `local`) | No | Enables Redis Pub/Sub & distributed presence store. |
| `REDIS_HOST` / `REDIS_PORT` | `localhost` / `6379` | When Redis enabled | Redis server host and port. |
| `REDIS_USERNAME` / `REDIS_PASSWORD` | `default` / `""` | When Redis enabled | Redis ACL username and password. |
| `REDIS_SSL_ENABLED` | `false` | No | Enables TLS for Lettuce Redis connections (`REDIS_SSL_ENABLED=true` for TLS endpoints). |
| `SYNC_INSTANCE_ID` | `sync-backend-1` | No | Unique node identifier used to filter Redis self-echoes. |
| `EXECUTION_ENABLED` | `true` | No | Master toggle for remote code execution orchestration. |
| `ONLINE_COMPILER_ENABLED` | `true` | No | Enables `OnlineCompilerExecutionProvider`. |
| `ONLINE_COMPILER_BASE_URL` | `https://api.onlinecompiler.io` | No | OnlineCompiler.io HTTPS endpoint base URL. |
| `ONLINE_COMPILER_API_KEY` | `<private-api-key>` | **Yes (execution)** | Private API key passed in `Authorization` header (backend-only; never put in Vercel). |
| `ONLINE_COMPILER_TIME_LIMIT_SECONDS` | `10` | No | Execution timeout cap in seconds (`1..30`). |
| `ONLINE_COMPILER_MEMORY_LIMIT_MB` | `512` | No | Execution memory cap in MB (`16..512`). |
| `ONLINE_COMPILER_RATE_LIMIT` | `50` | No | Backend-side requests/min cap protecting OnlineCompiler Free tier (`60 req/min`). |
| `SYNC_PUBLIC_API_BASE_URL` | `/api/v1` (or `https://api.example.com/api/v1`) | Frontend build/Docker | Public REST base URL injected via `runtime-config.js` or `VITE_API_BASE_URL`. |
| `SYNC_PUBLIC_WS_URL` | `""` (derives from origin) | Frontend build/Docker | Explicit WebSocket `/ws` URL when frontend and backend are on separate hosts. |
| `METRICS_SCRAPE_TOKEN` | `<random-token>` | **Yes (`prod`)** | Bearer token protecting `/actuator/prometheus` and `/actuator/metrics`. |

> **Security Rules:**
> - **Never commit `.env`, `backend/.env`, or real credentials to Git.**
> - Never expose `JWT_SECRET`, `MONGODB_URI`, `REDIS_PASSWORD`, or `METRICS_SCRAPE_TOKEN` in `VITE_*` frontend variables — frontend bundles are public.

---

## 14. Running the Application

### Windows PowerShell (Local Development)

1. **Optional Redis (for multi-instance / distributed mode):**
   ```powershell
   docker compose -f docker-compose.redis.yml up -d
   ```

2. **Start Spring Boot Backend (`http://localhost:8080`):**
   ```powershell
   cd backend
   .\mvnw.cmd spring-boot:run
   ```

3. **Start React + Vite Frontend (`http://localhost:5173`):**
   ```powershell
   cd frontend
   npm run dev
   ```

4. **Open in Browser:** Navigate to `http://localhost:5173`. Vite proxies `/api` and `/ws` cleanly in local development or uses `VITE_API_BASE_URL` when configured.

### Linux / macOS

```bash
docker compose -f docker-compose.redis.yml up -d
cd backend && ./mvnw spring-boot:run
# In a second terminal:
cd frontend && npm run dev
```

---

## 15. Docker Setup

The repository includes multi-stage Dockerfiles (`backend/Dockerfile`, `frontend/Dockerfile`) and three Compose files:

| Compose File | Services | Purpose |
|---|---|---|
| `docker-compose.redis.yml` | `redis` (`redis:7-alpine`, port `6379`) | Lightweight standalone Redis for local multi-instance development. |
| `docker-compose.yml` | `backend`, `frontend`, `proxy` (`nginx-unprivileged` on port `80`), optional profile `monitoring` (`prometheus`, `grafana`) | Full local containerized stack (code execution uses HTTPS OnlineCompiler.io — no Docker socket mount required). |
| `docker-compose.prod.yml` | `backend` (`prod` profile), `frontend`, `proxy` (HTTP `80` / HTTPS `443` with TLS cert mounts), optional `monitoring` (`prometheus`, `grafana`, `cadvisor`) | Production Compose configuration where backend is internal-only on `sync-net` behind Nginx. |

### Launch & Verify Containers

```powershell
# Start core application containers (backend, frontend, nginx proxy)
docker compose up -d --build

# Optional: include Prometheus (127.0.0.1:9090) and Grafana (127.0.0.1:3000)
docker compose --profile monitoring up -d --build

# Inspect service health
docker compose ps
```

---

## 16. Testing

### Frontend Tests, Linting & Production Build

```powershell
cd frontend
npm run lint
npm run build
npx vitest run --fileParallelism=false
```

- Verified in the latest session: `oxlint` (`0` warnings, `0` errors across 185 files), `tsc -b && vite build` (`1.89s`), and full Vitest suite (`28` test files, `100` tests passed covering CRDT convergence, Yjs production sync, offline IndexedDB recovery, presence/cursors, chat, revision history, code execution UI, editor panels/toolbar/settings, IST greetings, global search, notifications, sharing, and security sanitization).

### Backend Tests

```powershell
cd backend
.\mvnw.cmd test
# Full lifecycle build + tests:
.\mvnw.cmd clean verify
```

- Targeted execution lifecycle verification in this workspace (`CodeExecutionIntegrationTest` and `CodeExecutionUnitAndSecurityTest`): `6` tests run, `0` failures, `0` errors.
- Additional backend suites cover authentication/JWT, workspace/file RBAC, Yjs & RGA MongoDB persistence, STOMP channel security, Redis distributed routing, chat, activity, notifications, settings/GridFS photos, Prometheus/health readiness, and Phase 18 security hardening (`48` test classes in `backend/src/test/java`). Live Docker smoke verification (`DockerLiveExecutionSmokeTest`) and Redis Cloud live tests require active Docker images / Redis credentials.

### Performance & Load Tests

`performance-tests/` contains `k6` load, stress, and endurance scripts across REST, WebSocket, CRDT, persistence, chat, and execution workloads (run only against controlled test instances — never production clusters).

### Manual End-to-End Verification Checklist

1. **Auth & Session:** Register two accounts, log in across two separate browser origins/profiles, and verify refresh across reload (`F5`).
2. **Real-Time Collaboration:** Open the same workspace file in both sessions; verify concurrent edits converge, collaborator presence/cursors/viewers update, and toolbar remains single-row without jumping.
3. **Offline Recovery:** Toggle browser offline, edit an open file, confirm single centralized `Offline` badge in the toolbar and IndexedDB recovery across refresh, then reconnect and verify changes sync cleanly.
4. **Code Execution:** Run Java, Python, C++, and JavaScript via both the toolbar `Run` button and terminal commands (`node`, `python`, `javac`/`java`, `g++`/`./out`), testing stdin, runtime/compile errors, and cancellation.
5. **Revisions & Chat:** Inspect revision diffs, restore an older version, and exchange `TEXT` / `CODE_SNIPPET` chat messages.

---

## 17. Deployment

Sync Engine separates its **static React SPA frontend** from its **stateful Spring Boot + STOMP WebSocket + OnlineCompiler.io execution backend**:

> **Important Architectural Rule:** Do **not** attempt to deploy the Spring Boot WebSocket/STOMP server as a Vercel serverless function, and **never** expose `ONLINE_COMPILER_API_KEY` in Vercel environment variables. Vercel hosts only the static React frontend (`frontend/dist`); the Spring Boot backend requires a long-lived container or Web Service runtime (such as Render).

### Recommended Deployment Architecture

1. **Frontend on Vercel (`https://sync-engine-ide.vercel.app`):**
   - Connect your GitHub repository to Vercel.
   - Set **Root Directory** to `frontend`.
   - Set **Build Command** to `npm run build` and **Output Directory** to `dist`.
   - Configure `VITE_API_BASE_URL` (e.g. `https://sync-engine-backend-498c.onrender.com/api/v1`) and `VITE_WS_URL` (e.g. `wss://sync-engine-backend-498c.onrender.com/ws`), or serve via Docker/Nginx using `SYNC_PUBLIC_API_BASE_URL` and `SYNC_PUBLIC_WS_URL`.
2. **Backend on Render (`https://sync-engine-backend-498c.onrender.com`) or Container Host:**
   - Deploy `backend/Dockerfile` on Render (Root Directory `backend`) or `docker-compose.prod.yml` behind Nginx TLS.
   - Set `SPRING_PROFILES_ACTIVE=prod`, `COOKIE_SECURE=true`, `COOKIE_SAME_SITE=None` (for cross-origin Vercel + Render), strong 256-bit `JWT_SECRET`, `ONLINE_COMPILER_API_KEY`, `EXECUTION_ENABLED=true`, `ONLINE_COMPILER_ENABLED=true`, and exact HTTPS `FRONTEND_ORIGIN`.
3. **Managed Databases:**
   - **MongoDB Atlas** for `MONGODB_URI` / `MONGODB_DATABASE` (durable application data & GridFS).
   - **Redis Cloud** (or private Redis) for `REDIS_ENABLED=true` across multiple backend replicas (`REDIS_SSL_ENABLED=true` when TLS is configured).

For TLS certificate setup, Nginx proxy rules, rollout, and rollback procedures, see [DEPLOYMENT.md](./DEPLOYMENT.md) and [OPERATIONS.md](./OPERATIONS.md).

*Note: This project is currently configured for local and self-hosted deployment; no public live URL is claimed.*

---

## 18. Screenshots

The `docs/screenshots/` directory has been created to store portfolio captures. Add real screenshots with the filenames below before publishing:

| Recommended File Path | View / Feature to Capture |
|---|---|
| `docs/screenshots/dashboard.png` | Dashboard with IST time greeting, workspace overview stats, and recent activity |
| `docs/screenshots/workspace-overview.png` | Workspace details, member roles, and sharing invitations |
| `docs/screenshots/collaborative-editor.png` | Single-row toolbar, File Explorer, Monaco Editor, and Collaborators panel |
| `docs/screenshots/multi-user-collaboration.png` | Two browser sessions editing simultaneously with live remote cursors and presence |
| `docs/screenshots/file-explorer.png` | Nested folder tree, file search filter, and drag-and-drop / import actions |
| `docs/screenshots/integrated-terminal.png` | Integrated xterm.js terminal and Output panel running sandboxed code |
| `docs/screenshots/collaborators-panel.png` | Live collaborators sidebar (`ACTIVE`/`IDLE`) and chat panel |
| `docs/screenshots/notifications.png` | Notification center and real-time workspace sharing / activity updates |
| `docs/screenshots/settings.png` | Settings dashboard (Account, Profile Photo, Editor, Appearance, Privacy & Security) |

---

## 19. Future Enhancements

- Native Git integration (repository status, commit staging, branch switching, and merge workflows).
- Inline collaborative code review threads and line-anchored PR comments.
- Language Server Protocol (LSP) backends and breakpoint debugging for Java, Python, and C++.
- Additional sandboxed language runtimes beyond Java, Python, C, C++, and JavaScript.
- Automated Playwright end-to-end CI suite exercising live Docker Compose containers across desktop and mobile viewports.
- Email-delivered workspace invitations and optional OAuth / two-factor authentication flows.

---

## 20. Contributing

Contributions are welcome once a repository license is finalized:

1. Fork the repository.
2. Create a focused feature branch (`git checkout -b feat/your-feature`).
3. Implement changes while preserving backend/frontend security boundaries and test coverage.
4. Run `cd frontend && npm run lint && npm run build && npx vitest run --fileParallelism=false` and `cd backend && .\mvnw.cmd test`.
5. Open a pull request describing the motivation, architectural changes, and verification performed.

---

## 21. License

No `LICENSE` file is currently present in this repository. Until the repository owner chooses and adds an explicit license (for example, MIT or Apache 2.0), standard copyright defaults apply and no implicit redistribution or reuse rights are granted.

---

## 22. Author

**Sandeep Pal**  
Project: **Sync Engine** — Distributed Real-Time Collaborative Development Environment
