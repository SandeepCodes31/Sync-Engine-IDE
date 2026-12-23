# Sync Engine Security Documentation (`SECURITY.md`)

This document describes Sync Engine's security architecture, controls, operational configuration, known limitations, and vulnerability reporting process.

---

## 1. Security Architecture

Sync Engine enforces defense-in-depth at the backend API, WebSocket/STOMP, CRDT, container sandbox, database, and frontend layers:

- **Trust boundary:** Frontend validation is strictly advisory UX; all authentication, workspace role checks, input bounds, rate limits, CRDT invariants, and sandbox controls are enforced server-side.
- **Data plane separation:**
  - **MongoDB** stores durable application data (`users`, `refresh_tokens`, `workspaces`, `workspace_files`, RGA snapshots/ops, `document_revisions`, `chat_messages`, `chat_read_positions`).
  - **Redis** transports ephemeral Pub/Sub collaboration events, presence leases, and distributed rate-limit counters.
  - **Docker Sandbox** executes untrusted code in isolated, non-root, network-disabled containers with no backend credentials.

---

## 2. Authentication Model

- **Password hashing:** `BCryptPasswordEncoder` (`SecurityConfig.passwordEncoder()`). Plaintext passwords are never stored or logged. Registration requires 8–72 characters with at least one letter and one digit (`RegisterRequest`) and rejects passwords equal to the normalized username or email (`UserService`).
- **Uniform auth responses:** Login failures return a generic `"Invalid email or password"` (`401 Unauthorized`) regardless of whether the email exists.
- **Access tokens (JWT):** Short-lived HMAC-SHA256 JWTs (`app.jwt.access-token-expiration-ms`, default 15 minutes) generated and verified by `JwtService` (`jjwt 0.13.0`), embedding and enforcing `iss` (`app.jwt.issuer`), `aud` (`app.jwt.audience`), `jti`, `sub`, `exp`, and `"tokenUse": "access"`. Outside `dev`/`test` profiles, `JwtConfig` fails startup if `JWT_SECRET` is missing or shorter than 32 bytes (256 bits).
- **Refresh tokens:** Opaque 256-bit `SecureRandom` tokens hashed with SHA-256 (`TokenService`) stored in `refresh_tokens` and delivered strictly via `HttpOnly` cookies (`Path=/api/v1/auth`, configurable `SameSite` and `Secure`). Atomic MongoDB conditional rotation prevents race conditions and revokes all active tokens for the user on reuse detection.
- **Browser session storage:** Access tokens stay in Zustand in-memory state (`authStore.ts`), never in `localStorage` or `sessionStorage`.

---

## 3. Authorization & Access Control

- **Server-side membership:** Every workspace, file, revision, chat, and code execution resource validates workspace membership via `WorkspaceAuthorizationService`.
- **Object-level & RBAC enforcement:**
  - Role hierarchy (`OWNER`, `ADMIN`, `MEMBER`) restricts workspace deletion, role changes, member removal, and chat moderation.
  - Message edits (`PATCH .../chat/messages/{messageId}`) are restricted strictly to the original sender.
  - Execution status/results/cancellation are scoped to the submitting `ownerUserId`.
- **Protected routes & open-redirect defense:** `ProtectedRoute` gates authenticated frontend routes, and `LoginPage` validates `state.from.pathname` to allow only internal single-leading-slash paths.

---

## 4. CORS, CSRF & HTTP Security Headers

- **CORS (`CorsConfig`):** Restricts `/api/**` and `/ws` handshake origins strictly to `app.cors.allowed-origins` (`FRONTEND_ORIGIN`, `FRONTEND_SECONDARY_ORIGIN`), never wildcard `*`.
- **CSRF (`SecurityConfig` + `OriginCsrfProtectionFilter`):** Bearer JWT REST requests are stateless; cookie-authenticated POST endpoints (`/api/v1/auth/refresh`, `/api/v1/auth/logout`) require a validated allowed `Origin`/`Referer` and/or `X-Requested-With` header in addition to `SameSite` `HttpOnly` cookies.
- **HTTP Response Headers (`SecurityConfig`):**
  - `X-Content-Type-Options: nosniff`
  - `X-Frame-Options: DENY`
  - `Referrer-Policy: strict-origin-when-cross-origin`
  - `Content-Security-Policy: default-src 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'self'; form-action 'self'`
  - `Permissions-Policy: camera=(), microphone=(), geolocation=()`
  - `Strict-Transport-Security: max-age=31536000; includeSubDomains` (applied on HTTPS responses)
- **Actuator & metrics isolation:** Public unauthenticated requests only access `/actuator/health`, `/actuator/health/**` (`/liveness` and `/readiness`), and `/actuator/info` with health component details hidden (`show-details: when-authorized`); `/actuator/env` and `/actuator/configprops` remain unexposed; `/actuator/info` suppresses environment properties in `prod`; and `/actuator/prometheus` / `/actuator/metrics/**` require either authenticated JWT access or the internal `METRICS_SCRAPE_TOKEN` (`MetricsScrapeAuthFilter`) and are blocked at the Nginx reverse proxy (`403`).

---

## 5. WebSocket, STOMP & CRDT Security

- **Handshake & CONNECT auth:** `WebSocketConfig` enforces `allowedOrigins`; `StompAuthChannelInterceptor` requires a valid active `Bearer <JWT>` on `CONNECT` and attaches `UserPrincipal`.
- **Subscription & destination allowlist:** Arbitrary `/topic/*` or `/app/*` destinations are rejected; workspace topics verify live workspace membership via `WorkspaceAuthorizationService`, and active STOMP subscriptions per session are capped (`MAX_SUBSCRIPTIONS_PER_SESSION = 32`).
- **Identity & payload hardening (`WebSocketMessageRouter`, `DocumentCollaborationHandler`, `CollaborativeDocumentSession`):**
  - Sender identity (`userId`, display name) is always derived from `UserPrincipal`, never client JSON payloads.
  - CRDT operations enforce `ElementId` positive Lamport counters, bounded `replicaId` (`<= 128` chars) matching the connection's bound replica (or user offline prefix `u-<userId>-`), bounded operation batches (`MAX_OPERATIONS_PER_BATCH = 500`), bounded pending queues (`MAX_PENDING_OPERATIONS = 10_000`), and per-connection sliding-window traffic limits (`app.websocket.*`).

---

## 6. Remote Code Execution Security (OnlineCompiler.io Provider)

`OnlineCompilerExecutionProvider` and `CodeExecutionService` delegate program compilation and execution over HTTPS (`https://api.onlinecompiler.io/api/run-code-sync/`) without running user code on the Spring Boot host or requiring Docker-in-Docker access:

- API credentials (`ONLINE_COMPILER_API_KEY`) live strictly in backend environment variables — never sent to Vercel, frontend bundles, logs, or API error responses
- Every execution request enforces JWT authentication, workspace membership verification (`WorkspaceAuthorizationService`), optional file-workspace ownership validation, and job-owner isolation
- Explicit allowlist of verified `ExecutionLanguage` values mapped cleanly to pinned OnlineCompiler.io compiler IDs
- Bounded request sizes (`100 KB` source, `32 KB` stdin, `128 KB` serialized payload), bounded output (`1 MB`), bounded execution time (`10s` default, max `30s`), per-user concurrency/rate limits, and a provider-wide sliding-window rate guard (`50 req/min`)
- Blind HTTP retries are disabled on execution calls to avoid duplicate runs/quota exhaustion
- Strict non-`http://` enforcement in `prod` (`OnlineCompilerExecutionProvider.isValidEndpointUrl`)

> **Third-Party Provider Scope Note:** User source code and pre-run `stdin` are transmitted to OnlineCompiler.io's cloud execution API; never submit environment secrets, credentials, or private tokens as user code/input.

---

## 7. Rate Limiting & Abuse Prevention

- **`SecurityRateLimitService`:** Protects `/api/v1/auth/login`, `/api/v1/auth/register`, `/api/v1/auth/refresh`, and `POST /api/v1/workspaces` using Redis atomic `INCR`/`EXPIRE` counters when distributed Redis is enabled and connected, falling back to a bounded (`10,000`-bucket) sliding/fixed-window in-memory limiter when standalone/degraded. Client IP is read from `request.getRemoteAddr()` rather than trusting spoofable client headers.
- **Domain limits:** Bounded rate limits also apply to chat messages (`ChatService`), cursor/selection events (`CursorService`/`SelectionService`), execution jobs (`CodeExecutionService`), and STOMP inbound frames (`WebSocketConnectionMetadata`).

---

## 8. MongoDB, Redis & Chat Security

- **MongoDB:** Credentials live strictly in environment variables (`MONGODB_URI`, excluded from Git via `.gitignore`). Spring Data repositories and parameterized `Criteria` queries prevent operator injection; API error handlers strip internal stack traces.
- **Redis:** Supports TLS (`REDIS_SSL_ENABLED`), username/password authentication, and `DistributedEventValidator` (which rejects oversized events, invalid workspace scopes, or forbidden fields such as `password`, `jwt`, `accessToken`, `refreshToken`, `secret`, `email`).
- **Collaborative Chat:** Server-assigned sender attribution, cursor pagination bounds, sender-only edit, sender/`OWNER`/`ADMIN` soft deletion, and pure React JSX rendering in `WorkspaceChatPanel` and `CodeSnippetBlock` (no `dangerouslySetInnerHTML`, no auto-execution).

---

## 9. Security Logging

- Sensitive fields (passwords, complete JWTs, `MONGODB_URI`, `REDIS_PASSWORD`) are never logged.
- `StompAuthChannelInterceptor`, `SecurityRateLimitService`, `TokenService`, `WebSocketMessageRouter`, `CodeExecutionService`, `OnlineCompilerExecutionProvider`, and `GlobalExceptionHandler` log security warnings for rejected tokens, refresh reuse, unauthorized workspace/execution access, rate-limit violations, and provider failures without logging API keys.

---

## 10. Secret Management & Local vs. Production Setup

- **Local dev:** Copy `backend/.env.example` to `backend/.env` (ignored by Git) and `frontend/.env.example` to `frontend/.env`. Generate a strong `>= 32`-byte `JWT_SECRET`. Never put server secrets in `VITE_*` variables.
- **Production recommendations:**
  1. Terminate TLS at a reverse proxy/load balancer (`HTTPS` / `WSS`), set `COOKIE_SECURE=true`, `COOKIE_SAME_SITE=None` (if cross-site) or `Lax`/`Strict` (same-site), and configure `FRONTEND_ORIGIN` to the exact HTTPS origin.
  2. Use a KMS/secret manager for `MONGODB_URI`, `JWT_SECRET`, and `REDIS_PASSWORD` with `REDIS_SSL_ENABLED=true`.
  3. Restrict MongoDB Atlas IP access lists and use a least-privilege database user.
  4. Configure Spring Boot forwarded-header handling explicitly only for trusted reverse proxies before relying on `RemoteAddr` rate limiting behind a load balancer.

---

## 11. Known Limitations

- Refresh token reuse detection and JWT validation cover issued access/refresh tokens; immediate mid-window access-token revocation on password change/logout relies on short access-token TTL (15m) plus connection re-checks on new/reconnecting sessions.
- Rate limits in single-node mode (`app.redis.enabled=false`) are local to that backend instance; multi-instance deployments require healthy Redis for shared counters.
- Code execution delegates to the third-party OnlineCompiler.io API over HTTPS (`ONLINE_COMPILER_ENABLED=true`, `ONLINE_COMPILER_API_KEY`) and supports batch pre-run `stdin` (`input`), not interactive mid-run stdin streaming or persistent shell state.
- `SecurityConfig` sets `X-Frame-Options: DENY` and strict API `Content-Security-Policy`; ensure your static frontend host/CDN serves matching CSP headers tuned for Monaco Editor assets (`worker-src 'self' blob:; script-src 'self'; style-src 'self' 'unsafe-inline'`).

---

## 12. Reporting a Vulnerability

Please do not open public GitHub issues for sensitive security vulnerabilities. Report suspected issues privately to the repository maintainers with steps to reproduce, affected components, and potential impact. Do not test against production deployments or exfiltrate user data.
