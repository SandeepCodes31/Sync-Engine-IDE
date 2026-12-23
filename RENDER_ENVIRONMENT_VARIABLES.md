# Sync Engine — Production Environment Variables & Render Deployment Guide

## 1. Project Configuration Overview

This document is derived from a source-level audit of the Sync Engine Spring Boot 4.2 (`Java 21`, Maven) backend in `https://github.com/SandeepCodes31/Sync-Engine-IDE`:

- **Spring Boot configuration:** [`backend/src/main/resources/application.yml`](backend/src/main/resources/application.yml), [`backend/src/main/resources/application-prod.yml`](backend/src/main/resources/application-prod.yml), [`backend/src/main/resources/logback-spring.xml`](backend/src/main/resources/logback-spring.xml)
- **Container build & runtime:** [`backend/Dockerfile`](backend/Dockerfile), [`docker-compose.prod.yml`](docker-compose.prod.yml)
- **Java property & security classes:** `ApplicationConfig`, `AppProperties`, `JwtConfig`, `JwtProperties`, `CorsConfig`, `CorsProperties`, `CookieProperties`, `ProdConfigurationValidator`, `SecurityConfig`, `JwtService`, `MetricsScrapeAuthFilter`, `OriginCsrfProtectionFilter`, `TokenService`, `WebSocketConfig`, `WebSocketProperties`, `RedisConfiguration`, `RedisDistributedProperties`, `RedisRecoveryCoordinator`, `InstanceIdentityService`, `ExecutionProperties`, `DockerSandboxExecutor`, `ExecutionSandboxHealthIndicator`, `DistributedCommunicationHealthIndicator`, `ProfilePhotoService`

### Key Architecture Facts Verified in Code
- **Frontend deployment target:** Vercel (`frontend/vercel.json`, React + TypeScript + Vite) communicating over HTTPS REST + WSS STOMP (`/ws`) with the Render backend.
- **Database:** MongoDB Atlas (`MONGODB_URI`, `MONGODB_DATABASE`). `auto-index-creation: true` creates indexes without destructive drops; `ProfilePhotoService` stores user profile photos (max `2 MB` JPG/PNG/WebP) in **MongoDB GridFS** — no S3/Cloudinary/local disk storage is needed.
- **Distributed communication:** Redis Cloud via Lettuce (`REDIS_HOST`, `REDIS_PORT`, `REDIS_USERNAME`, `REDIS_PASSWORD`, `REDIS_SSL_ENABLED`) when `REDIS_ENABLED=true`. `RedisRecoveryCoordinator` uses bounded recovery and falls back gracefully if Redis is temporarily unreachable, without crashing startup.
- **Code execution sandbox:** `DockerSandboxExecutor` runs `docker-cli` against a mounted host `/var/run/docker.sock`. Render Web Services **do not provide a Docker daemon or socket**, so `EXECUTION_ENABLED=false` **must** be set on Render.

---

## 2. Complete Environment Variable Inventory

### A. Spring Boot Application Configuration

| Variable Name | Purpose | Required? | Default Value | Production (Render) Value | Secret? | Source | Notes |
|---|---|---|---|---|---|---|---|
| `SPRING_PROFILES_ACTIVE` | Activates Spring runtime profile (`dev`, `local`, `prod`, `test`) | Yes | `dev` | `prod` | No | `application.yml:11` | Enables `application-prod.yml`, `ProdConfigurationValidator`, disables `app.execution.dev-diagnostics`, enforces non-ephemeral `JWT_SECRET`. |
| `CONSOLE_LOG_PATTERN` | Logback console formatter pattern | No | `%d{yyyy-MM-dd'T'HH:mm:ss.SSSXXX} %-5level [req=%X{requestId:-none}] [%thread] %logger{36} : %msg%n` | Leave default | No | `logback-spring.xml:5,10` | Includes MDC `requestId` populated by `RequestCorrelationFilter`. |

### B. Server and Networking

| Variable Name | Purpose | Required? | Default Value | Production (Render) Value | Secret? | Source | Notes |
|---|---|---|---|---|---|---|---|
| `SERVER_PORT` | Embedded Tomcat HTTP server port (`server.port`) | Yes (on Render) | `8080` | `10000` | No | `application.yml:35`, `application-prod.yml:2`, `backend/Dockerfile:27` | **CRITICAL:** YAML does NOT read `$PORT`; set `SERVER_PORT=10000` to match Render's `PORT=10000`. |
| `PORT` | Platform-injected listening port on Render Web Services | Conditional (Render) | `10000` (Render default) | `10000` | No | Render Web Service runtime | Render routes ingress traffic to `$PORT`. Keep `PORT=10000` and `SERVER_PORT=10000` identical. |

### C. MongoDB Atlas

| Variable Name | Purpose | Required? | Default Value | Production (Render) Value | Secret? | Source | Notes |
|---|---|---|---|---|---|---|---|
| `MONGODB_URI` | MongoDB Atlas SRV connection string (`spring.mongodb.uri`) | **Yes** | None (`mongodb://localhost:27017` in `local` only) | `<YOUR_MONGODB_ATLAS_CONNECTION_STRING>` | **Yes** | `application.yml:17`, `application-prod.yml:15`, `ProdConfigurationValidator.java:22` | Must start with `mongodb+srv://`, contain credentials (not `<username>`/`<password>`), TLS enabled (`retryWrites=true&w=majority`). |
| `MONGODB_DATABASE` | MongoDB target database name (`spring.mongodb.database`) | No (Recommended Yes) | `sync_engine` | `sync_engine` | No | `application.yml:18`, `application-prod.yml:16` | Explicitly setting prevents accidental drift if URI omits path. |

### D. Redis Cloud & Distributed Coordination

| Variable Name | Purpose | Required? | Default Value | Production (Render) Value | Secret? | Source | Notes |
|---|---|---|---|---|---|---|---|
| `REDIS_ENABLED` | Enables Redis Pub/Sub, distributed presence & `RedisRecoveryCoordinator` | Conditional | `true` (`application.yml`, `prod`) | `true` (with Redis Cloud) or `false` (single-instance fallback) | No | `application.yml:80`, `application-prod.yml:35`, `RedisConfiguration.java:28`, `RedisRecoveryCoordinator.java:44` | Set `true` when providing Redis Cloud credentials; set `false` only if running intentionally single-instance without Redis. |
| `REDIS_HOST` | Redis Cloud hostname (`spring.data.redis.host`) | Conditional (`REDIS_ENABLED=true`) | `localhost` (base) / `""` (`prod`) | `<YOUR_REDIS_CLOUD_HOST>` | No | `application.yml:23`, `application-prod.yml:19` | Must NOT be `localhost` in Render production. |
| `REDIS_PORT` | Redis Cloud endpoint port (`spring.data.redis.port`) | Conditional | `6379` | `<YOUR_REDIS_CLOUD_PORT>` (e.g., `15939`) | No | `application.yml:24`, `application-prod.yml:20` | Match exact port from Redis Cloud dashboard. |
| `REDIS_USERNAME` | Redis ACL username (`spring.data.redis.username`) | Conditional | `""` | `default` (or Redis Cloud ACL user) | No | `application.yml:25`, `application-prod.yml:21` | Redis Cloud standard default username is `default`. |
| `REDIS_PASSWORD` | Redis authentication password (`spring.data.redis.password`) | Conditional (`REDIS_ENABLED=true`) | `""` | `<YOUR_REDIS_PASSWORD>` | **Yes** | `application.yml:26`, `application-prod.yml:22` | Enter securely in Render Dashboard. |
| `REDIS_SSL_ENABLED` | Enables Lettuce TLS (`spring.data.redis.ssl.enabled`) | No | `false` | `false` (verified non-TLS on port `15939`) or `true` if TLS port used | No | `application.yml:30`, `application-prod.yml:24` | Must match whether your Redis Cloud endpoint uses TLS or non-TLS; mismatch causes `SSL_connect failed`. |
| `REDIS_CONNECT_TIMEOUT` | Lettuce TCP connect timeout (`spring.data.redis.connect-timeout`) | No | `3000ms` | `3000ms` (or `5000ms`) | No | `application.yml:27` | Spring Duration syntax (e.g. `3000ms`). |
| `REDIS_TIMEOUT` | Redis command execution timeout (`spring.data.redis.timeout`) | No | `3000ms` | `3000ms` (or `5000ms`) | No | `application.yml:28` | Spring Duration syntax. |
| `SYNC_INSTANCE_ID` | Unique backend node ID for Pub/Sub self-filtering (`app.redis.instance-id`) | No | `""` (auto-generates `inst-<hostname>-<8hex>`) | Leave unset/empty for auto-scaling, or `sync-render-1` for single instance | No | `application.yml:81`, `InstanceIdentityService.java:19-24` | Leave empty if running >1 Render replica so each container gets a distinct UUID suffix. |
| `REDIS_CHANNEL_PREFIX` | Redis Pub/Sub channel prefix | No | `sync-engine:v1` | `sync-engine:v1` | No | `application.yml:82` | Non-blank required by `@NotBlank`. |
| `REDIS_KEY_PREFIX` | Redis key prefix for presence/cursors/rate limits | No | `sync-engine:v1` | `sync-engine:v1` | No | `application.yml:83` | Non-blank required by `@NotBlank`. |
| `REDIS_PRESENCE_TTL_SECONDS` | Ephemeral instance/connection lease TTL (`10–300`) | No | `45` | `45` | No | `application.yml:84`, `RedisDistributedProperties.java:20` | Bounds stale presence cleanup. |
| `REDIS_HEARTBEAT_REFRESH_MS` | Scheduled Redis ping/reconciliation interval (`2000–60000`) | No | `15000` | `15000` | No | `application.yml:85`, `RedisRecoveryCoordinator.java:102` | Renews leases every 15s. |
| `REDIS_MAX_EVENT_BYTES` | Max serialized Pub/Sub event payload bytes (`1024–1048576`) | No | `131072` | `131072` | No | `application.yml:86`, `RedisDistributedProperties.java:22` | 128 KB default. |
| `REDIS_PUBLISH_TIMEOUT_MS` | Redis publish timeout ms (`200–10000`) | No | `2000` | `2000` | No | `application.yml:87`, `RedisDistributedProperties.java:23` | Prevents slow Redis blocking WS threads. |

### E. JWT and Authentication

| Variable Name | Purpose | Required? | Default Value | Production (Render) Value | Secret? | Source | Notes |
|---|---|---|---|---|---|---|---|
| `JWT_SECRET` | HS256 signing key (`app.jwt.secret`) | **Yes** | `""` | `<GENERATE_SECURE_SECRET>` (`>= 32` UTF-8 bytes) | **Yes** | `application.yml:44`, `JwtConfig.java:28,34-39` | App refuses startup in `prod` if missing or `< 32` bytes. |
| `JWT_ISSUER` | JWT `iss` claim (`app.jwt.issuer`) | No | `sync-engine` | `sync-engine` | No | `application.yml:45`, `JwtService.java:41` | Should stay consistent across restarts/deploys. |
| `JWT_AUDIENCE` | JWT `aud` claim (`app.jwt.audience`) | No | `sync-engine-client` | `sync-engine-client` | No | `application.yml:46`, `JwtService.java:42` | Verified on access token parsing (`JwtService`). |
| `JWT_ACCESS_TOKEN_EXPIRATION` | Access token TTL in ms | No | `900000` (15 min) | `900000` | No | `application.yml:47`, `JwtProperties.java:11` | Must be `> 0`. |
| `JWT_REFRESH_TOKEN_EXPIRATION` | Refresh token TTL in ms | No | `604800000` (7 days) | `604800000` | No | `application.yml:48`, `JwtProperties.java:12` | Stored hashed in MongoDB `refresh_tokens`; also sets cookie `Max-Age`. |
| `AUTH_LOGIN_MAX_ATTEMPTS` | Login rate-limit max attempts | No | `25` | `25` | No | `application.yml:50`, `SecurityRateLimitService.java:61` | Per-window threshold. |
| `AUTH_LOGIN_WINDOW_SECONDS` | Login rate-limit window (s) | No | `60` | `60` | No | `application.yml:51`, `SecurityRateLimitService.java:62` | Uses Redis when available, in-memory fallback otherwise. |
| `AUTH_REGISTER_MAX_ATTEMPTS` | Registration rate-limit max attempts | No | `25` | `25` | No | `application.yml:52`, `SecurityRateLimitService.java:63` | — |
| `AUTH_REGISTER_WINDOW_SECONDS` | Registration rate-limit window (s) | No | `60` | `60` | No | `application.yml:53`, `SecurityRateLimitService.java:64` | — |
| `AUTH_REFRESH_MAX_ATTEMPTS` | Refresh token rate-limit max attempts | No | `40` | `40` | No | `application.yml:54`, `SecurityRateLimitService.java:65` | — |
| `AUTH_REFRESH_WINDOW_SECONDS` | Refresh rate-limit window (s) | No | `60` | `60` | No | `application.yml:55`, `SecurityRateLimitService.java:66` | — |
| `WORKSPACE_CREATE_MAX_REQUESTS` | Workspace creation rate-limit max requests | No | `30` | `30` | No | `application.yml:56`, `SecurityRateLimitService.java:67` | — |
| `WORKSPACE_CREATE_WINDOW_SECONDS` | Workspace creation rate-limit window (s) | No | `60` | `60` | No | `application.yml:57`, `SecurityRateLimitService.java:68` | — |

### F. CORS and Frontend Configuration

| Variable Name | Purpose | Required? | Default Value | Production (Render) Value | Secret? | Source | Notes |
|---|---|---|---|---|---|---|---|
| `FRONTEND_ORIGIN` | Allowed browser Origin for CORS, STOMP `/ws` handshake, and `OriginCsrfProtectionFilter` | **Yes** | `http://localhost:5173` (base YAML) / **None (`prod`)** | `https://<your-vercel-app>.vercel.app` | No | `application.yml:65`, `application-prod.yml:33`, `CorsConfig.java:16`, `WebSocketConfig.java:98`, `ProdConfigurationValidator.java:39` | Exact HTTPS origin **without trailing slash**. Startup fails in `prod` if blank/unset. |
| `FRONTEND_SECONDARY_ORIGIN` | Secondary CORS origin (`application.yml:66` only) | No | `http://localhost:5174` | N/A in `prod` profile | No | `application.yml:66` | **CONFLICT:** Ignored in `SPRING_PROFILES_ACTIVE=prod` because `application-prod.yml:32-33` overwrites `allowed-origins` with only `[${FRONTEND_ORIGIN}]`. |

### G. Cookie and Refresh-Token Security

| Variable Name | Purpose | Required? | Default Value | Production (Render) Value | Secret? | Source | Notes |
|---|---|---|---|---|---|---|---|
| `COOKIE_SECURE` | Sets `Secure` attribute on `sync_refresh_token` HttpOnly cookie | **Yes** | `false` (base) / `true` (`prod`) | `true` | No | `application.yml:60`, `application-prod.yml:29`, `ProdConfigurationValidator.java:41` | `ProdConfigurationValidator` blocks startup if `false` with an `https://` origin. |
| `COOKIE_SAME_SITE` | Sets `SameSite` attribute on `sync_refresh_token` cookie | Conditional (Yes for Vercel + Render) | `Lax` | **`None`** | No | `application.yml:61`, `application-prod.yml:30`, `TokenService.java:341,351` | **CRITICAL:** Vercel (`*.vercel.app`) and Render (`*.onrender.com`) are cross-site. Default `Lax` prevents refresh cookies on cross-site `fetch`; set `COOKIE_SAME_SITE=None` (with `COOKIE_SECURE=true`). Use `Lax` only if frontend & backend share the same custom root domain. |

### H. WebSocket / STOMP

| Variable Name | Purpose | Required? | Default Value | Production (Render) Value | Secret? | Source | Notes |
|---|---|---|---|---|---|---|---|
| `WS_MAX_CONNECTIONS_PER_USER` | Max active WS sessions per user | No | `10` | `10` | No | `application.yml:68`, `WebSocketProperties.java:17` | Must be `> 0`. |
| `WS_MAX_ROOMS_PER_CONNECTION` | Max joined rooms per WS session | No | `20` | `20` | No | `application.yml:69`, `WebSocketProperties.java:18` | Must be `> 0`. |
| `WS_MAX_MESSAGE_LENGTH` | Max STOMP application message length | No | `65536` | `65536` | No | `application.yml:70`, `WebSocketProperties.java:19` | Server binary buffer is `3 MB` in `WebSocketConfig`. |
| `WS_HEARTBEAT_INTERVAL_MS` | Heartbeat check & STOMP broker heartbeat (ms) | No | `15000` | `15000` | No | `application.yml:71`, `WebSocketHeartbeatMonitor.java:76` | — |
| `WS_HEARTBEAT_TIMEOUT_MS` | Stale connection termination threshold (ms) | No | `45000` | `45000` | No | `application.yml:72`, `WebSocketProperties.java:21` | `3x` heartbeat interval tolerates throttled browser tabs. |
| `WS_RATE_LIMIT_WINDOW_SECONDS` | Per-connection WS rate-limit window (s) | No | `10` | `10` | No | `application.yml:73`, `WebSocketProperties.java:22` | — |
| `WS_MAX_MESSAGES_PER_WINDOW` | Max WS messages per window | No | `2000` | `2000` | No | `application.yml:74`, `WebSocketProperties.java:23` | Sized for burst collaborative typing/awareness. |
| `WS_SEEN_MESSAGE_CACHE_SIZE` | Dedup cache size per session | No | `2000` | `2000` | No | `application.yml:75`, `WebSocketProperties.java:24` | — |

### I. CRDT, Revisions, Chat & Activity Tuning

| Variable Name | Purpose | Required? | Default Value | Production (Render) Value | Secret? | Source | Notes |
|---|---|---|---|---|---|---|---|
| `RGA_SNAPSHOT_COMPACTION_THRESHOLD` | Ops threshold before RGA compaction | No | `100` (YAML; `25` in Java `@Value` fallback) | `100` | No | `application.yml:77`, `RgaPersistenceService.java:77` | YAML takes precedence (`100`). |
| `RGA_PERSISTENCE_WORKERS` | Async persistence worker threads (`app.rga.persistence-workers`) | No | `8` | `4` or `8` | No | `application.yml:78`, `RgaAsyncPersistenceCoordinator.java:56`, `YjsAsyncPersistenceCoordinator.java:62` | `4` recommended on low-vCPU starter Render instances. |
| `APP_ACTIVITY_EDIT_DEBOUNCE_MS` | Activity edit debounce (Spring relaxed binding) | No | `2500` | Leave default | No | `WorkspaceActivityService.java:133` | Optional `@Value` override (`app.activity.edit-debounce-ms`). |
| `APP_ACTIVITY_EDIT_MAX_DELAY_MS` | Activity edit max delay (Spring relaxed binding) | No | `5000` | Leave default | No | `WorkspaceActivityService.java:134` | Optional `@Value` override. |
| `APP_ACTIVITY_EDIT_AGGREGATION_WINDOW_MS` | Activity aggregation window (Spring relaxed binding) | No | `45000` | Leave default | No | `WorkspaceActivityService.java:135` | Optional `@Value` override. |
| `APP_ACTIVITY_LEAVE_GRACE_MS` | Room-leave grace period (Spring relaxed binding) | No | `4000` | Leave default | No | `WorkspaceActivityService.java:136` | Optional `@Value` override. |
| `APP_ACTIVITY_FLUSH_INTERVAL_MS` | Activity batch flush delay (Spring relaxed binding) | No | `1500` | Leave default | No | `WorkspaceActivityService.java:869` | Optional `@Value` override. |
| `APP_CHAT_RATE_LIMIT_MAX_MESSAGES` | Chat rate limit messages/window | No | `30` | Leave default | No | `ChatService.java:88` | Optional `@Value` override. |
| `APP_CHAT_RATE_LIMIT_WINDOW_SECONDS` | Chat rate limit window (s) | No | `10` | Leave default | No | `ChatService.java:89` | Optional `@Value` override. |
| `APP_REVISIONS_AUTO_OP_THRESHOLD` | Revision auto-checkpoint op count | No | `15` | Leave default | No | `DocumentRevisionService.java:99` | Optional `@Value` override. |
| `APP_REVISIONS_INACTIVITY_MS` | Revision inactivity checkpoint delay (ms) | No | `12000` | Leave default | No | `DocumentRevisionService.java:100` | Optional `@Value` override. |
| `APP_REVISIONS_MAX_INTERVAL_MS` | Revision forced checkpoint interval (ms) | No | `45000` | Leave default | No | `DocumentRevisionService.java:101` | Optional `@Value` override. |
| `APP_REVISIONS_FLUSH_INTERVAL_MS` | Revision flush scheduler interval (ms) | No | `3000` | Leave default | No | `DocumentRevisionService.java:304` | Optional `@Value` override. |

### J. Code Execution and Sandbox

| Variable Name | Purpose | Required? | Default Value | Production (Render) Value | Secret? | Source | Notes |
|---|---|---|---|---|---|---|---|
| `EXECUTION_ENABLED` | Enables/disables Docker sandbox execution (`app.execution.enabled`) | Conditional (Yes on Render) | `true` | **`false`** | No | `application.yml:89`, `application-prod.yml:37`, `ExecutionSandboxHealthIndicator.java:31` | **CRITICAL:** Render Web Services lack `/var/run/docker.sock`. Setting `false` cleanly reports execution unavailable without `docker info` errors. |
| `EXECUTION_DEV_DIAGNOSTICS` | Execution debug container logging | No | `true` (base) / `false` (`prod`) | `false` | No | `application.yml:90`, `application-prod.yml:38`, `DockerSandboxExecutor.java:59-64` | Forced `false` in Java whenever `prod` profile is active. |
| `EXECUTION_DOCKER_BINARY` | Docker CLI executable name/path | No | `docker` | `docker` (unused when disabled) | No | `application.yml:91`, `ExecutionProperties.java:17` | `@NotBlank` required even when disabled. |
| `EXECUTION_TEMP_DIR` | Staging directory for execution temp files | No | `""` (base) / `/tmp/sync-engine-exec` (`prod` & `Dockerfile`) | `/tmp/sync-engine-exec` | No | `application.yml:92`, `application-prod.yml:39`, `backend/Dockerfile:29` | Exists inside image with mode `0711`. |
| `EXECUTION_MAX_CONCURRENT` | Execution threadpool worker count | No | `4` | Leave default | No | `application.yml:93`, `ExecutionProperties.java:19` | Min `1`. |
| `EXECUTION_MAX_QUEUED` | Execution queue capacity | No | `12` | Leave default | No | `application.yml:94`, `ExecutionProperties.java:20` | Min `1`. |
| `EXECUTION_MAX_PENDING_PER_USER` | Max pending jobs per user | No | `2` | Leave default | No | `application.yml:95`, `ExecutionProperties.java:21` | Min `1`. |
| `EXECUTION_RATE_LIMIT_WINDOW_SECONDS` | Execution submission rate window (s) | No | `60` | Leave default | No | `application.yml:96`, `ExecutionProperties.java:22` | Min `1`. |
| `EXECUTION_MAX_SUBMISSIONS_PER_WINDOW` | Max execution submissions/window | No | `20` | Leave default | No | `application.yml:97`, `ExecutionProperties.java:23` | Min `1`. |
| `EXECUTION_TIMEOUT_MS` | Default execution timeout (ms) | No | `5000` | Leave default | No | `application.yml:98`, `ExecutionProperties.java:24` | Min `500`. |
| `EXECUTION_COMPILE_TIMEOUT_MS` | Compilation timeout (ms) | No | `10000` | Leave default | No | `application.yml:99`, `ExecutionProperties.java:25` | Min `1000`. |
| `EXECUTION_INTERACTIVE_TIMEOUT_MS` | Interactive stdin timeout (ms) | No | `60000` | Leave default | No | `application.yml:100`, `ExecutionProperties.java:26` | Min `1000`. |
| `EXECUTION_MAX_SOURCE_BYTES` | Max source payload bytes | No | `102400` | Leave default | No | `application.yml:101`, `ExecutionProperties.java:27` | Min `1024`. |
| `EXECUTION_MAX_STDIN_BYTES` | Max stdin payload bytes | No | `32768` | Leave default | No | `application.yml:102`, `ExecutionProperties.java:28` | Min `1024`. |
| `EXECUTION_MAX_OUTPUT_BYTES` | Max output capture bytes | No | `1048576` | Leave default | No | `application.yml:103`, `ExecutionProperties.java:29` | Min `4096`. |
| `EXECUTION_CPUS` | Container `--cpus` quota | No | `1.0` | Leave default | No | `application.yml:104`, `ExecutionProperties.java:30` | Min `0.1`. |
| `EXECUTION_PIDS_LIMIT` | Container `--pids-limit` | No | `32` | Leave default | No | `application.yml:105`, `ExecutionProperties.java:31` | Min `4`. |
| `EXECUTION_CAPABILITY_CACHE_MS` | Sandbox probe cache duration (ms) | No | `10000` | Leave default | No | `application.yml:106`, `ExecutionProperties.java:32` | Min `1000`. |
| `EXECUTION_JAVA_IMAGE` | Java container image tag | No | `eclipse-temurin:21-jdk-alpine` | Leave default | No | `application.yml:107`, `ExecutionProperties.java:33` | `@NotBlank` required. |
| `EXECUTION_JAVA_MEMORY_MB` | Java container RAM limit (MB) | No | `256` | Leave default | No | `application.yml:108`, `ExecutionProperties.java:34` | Min `64`. |
| `EXECUTION_PYTHON_IMAGE` | Python container image tag | No | `python:3.12-alpine` | Leave default | No | `application.yml:109`, `ExecutionProperties.java:35` | `@NotBlank` required. |
| `EXECUTION_PYTHON_MEMORY_MB` | Python container RAM limit (MB) | No | `128` | Leave default | No | `application.yml:110`, `ExecutionProperties.java:36` | Min `32`. |
| `EXECUTION_CPP_IMAGE` | C/C++ container image tag | No | `gcc:14-bookworm` | Leave default | No | `application.yml:111`, `ExecutionProperties.java:37` | `@NotBlank` required. |
| `EXECUTION_CPP_MEMORY_MB` | C/C++ container RAM limit (MB) | No | `256` | Leave default | No | `application.yml:112`, `ExecutionProperties.java:38` | Min `64`. |
| `EXECUTION_JAVASCRIPT_IMAGE` | Node.js container image tag | No | `node:22-alpine` | Leave default | No | `application.yml:113`, `ExecutionProperties.java:39` | `@NotBlank` required. |
| `EXECUTION_JAVASCRIPT_MEMORY_MB` | Node.js container RAM limit (MB) | No | `128` | Leave default | No | `application.yml:114`, `ExecutionProperties.java:40` | Min `32`. |

### K. Email and Notifications
- **None.** `spring-boot-starter-mail` and SMTP properties are not present in `backend/pom.xml` or Java configuration. Notifications are delivered in-app via MongoDB (`notifications`), WebSocket/STOMP, and Redis Pub/Sub.

### L. Cloud Storage and File Uploads
- **None.** User profile photos are stored directly in **MongoDB GridFS** (`ProfilePhotoService` / `GridFsTemplate`, max `2 MB`; Spring servlet multipart limits are fixed at `5MB` / `6MB` in `application.yml:14-15`). Workspace files are stored in MongoDB (`workspace_files`, `rga_*`, `crdt_*`). No S3 or Cloudinary credentials exist.

### M. Payment Integration
- **None.** No Stripe or payment gateway dependencies or properties exist.

### N. Monitoring and Observability

| Variable Name | Purpose | Required? | Default Value | Production (Render) Value | Secret? | Source | Notes |
|---|---|---|---|---|---|---|---|
| `APP_MONITORING_SCRAPE_TOKEN` | Authenticates external Prometheus scrapers via `X-Metrics-Token` or Bearer token against `/actuator/prometheus` & `/actuator/metrics/**` | No | `""` (empty disables header filter; JWT required instead) | Omit or set `<GENERATE_SECURE_TOKEN>` only if using Prometheus | **Yes** | `MetricsScrapeAuthFilter.java:29` (`@Value("${app.monitoring.scrape-token:}")`) | **CONFLICT:** `application.yml`/`application-prod.yml` do not map `METRICS_SCRAPE_TOKEN` to `app.monitoring.scrape-token`; Spring Boot relaxed binding reads `APP_MONITORING_SCRAPE_TOKEN`! |
| `METRICS_SCRAPE_TOKEN` | Prometheus template variable in `docker-compose.prod.yml` / `.env.example` | No | None in backend | Not read by backend Java code directly | **Yes** | `.env.example:67`, `docker-compose.prod.yml:31,125` | Unused by Spring Boot backend directly unless mapped in YAML or set via `APP_MONITORING_SCRAPE_TOKEN`. |

### O. Other / JVM Runtime

| Variable Name | Purpose | Required? | Default Value | Production (Render) Value | Secret? | Source | Notes |
|---|---|---|---|---|---|---|---|
| `JAVA_TOOL_OPTIONS` | Container-aware G1GC & heap sizing for Java 21 | No | `-XX:InitialRAMPercentage=35.0 -XX:MaxRAMPercentage=70.0 -XX:+UseG1GC -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/urandom` | Keep Dockerfile default | No | `backend/Dockerfile:28` | Keeps JVM memory within Render container cgroup limits. |

---

## 3. Exact Render Environment Variables (Copy-Ready)

Enter the following in **Render Dashboard -> Your Web Service -> Environment**:

### Required & Strongly Recommended Variables

```env
SPRING_PROFILES_ACTIVE=prod
PORT=10000
SERVER_PORT=10000

MONGODB_URI=<YOUR_MONGODB_ATLAS_CONNECTION_STRING>
MONGODB_DATABASE=sync_engine

JWT_SECRET=<GENERATE_SECURE_SECRET>

FRONTEND_ORIGIN=https://<YOUR_VERCEL_APP>.vercel.app
COOKIE_SECURE=true
COOKIE_SAME_SITE=None

REDIS_ENABLED=true
REDIS_HOST=<YOUR_REDIS_CLOUD_HOST>
REDIS_PORT=<YOUR_REDIS_CLOUD_PORT>
REDIS_USERNAME=default
REDIS_PASSWORD=<YOUR_REDIS_PASSWORD>
REDIS_SSL_ENABLED=false

EXECUTION_ENABLED=false
```

### Variable-by-Variable Guidance for Render

1. **`SPRING_PROFILES_ACTIVE=prod`** *(Mandatory)*
   - Value: `prod` | Secret: No | Source: Activates `application-prod.yml` and `ProdConfigurationValidator`.
2. **`PORT=10000`** & **`SERVER_PORT=10000`** *(Mandatory on Render)*
   - Value: `10000` for both | Secret: No | Why: Render assigns `PORT=10000`, whereas Spring Boot reads `SERVER_PORT` (`application-prod.yml:2`). Setting both guarantees Tomcat listens on the exact port Render probes.
3. **`MONGODB_URI`** *(Mandatory)*
   - Value: `mongodb+srv://<username>:<password>@<cluster-host>/?retryWrites=true&w=majority` | Obtain from: **MongoDB Atlas -> Database -> Connect -> Drivers (Java)** (or your local secret store — **never print or commit it**). | Secret: **YES**.
   - Make sure Atlas Network Access allows Render's egress IPs (or `0.0.0.0/0` if dynamic egress IPs are used on Render standard plans, protected by strong Atlas DB credentials & TLS).
4. **`MONGODB_DATABASE=sync_engine`** *(Recommended)*
   - Value: `sync_engine` (match the database name already holding your users/workspaces/documents). | Secret: No.
5. **`JWT_SECRET`** *(Mandatory)*
   - Value: `<GENERATE_SECURE_SECRET>` (`>= 32` characters / 256+ bits) | Generate yourself (do NOT reuse dev strings). | Secret: **YES**.
6. **`FRONTEND_ORIGIN`** *(Mandatory)*
   - Value: Exact deployed Vercel HTTPS URL with **no trailing slash**, e.g. `https://sync-engine-ide.vercel.app`. | Obtain from: Vercel project deployment URL / custom domain. | Secret: No.
7. **`COOKIE_SECURE=true`** *(Mandatory)*
   - Value: `true` | Secret: No | Enforced by `ProdConfigurationValidator` whenever `FRONTEND_ORIGIN` uses `https://`.
8. **`COOKIE_SAME_SITE=None`** *(Mandatory for Vercel + Render)*
   - Value: `None` | Secret: No | Required so `sync_refresh_token` HttpOnly cookies work across `*.vercel.app` and `*.onrender.com` (`SameSite=Lax` breaks refresh/logout across different domains).
9. **`REDIS_ENABLED=true`** *(Required unless running single-instance without Redis)*
   - Value: `true` (or `false` to disable Redis Pub/Sub & distributed presence cleanly). | Secret: No.
10. **`REDIS_HOST`**, **`REDIS_PORT`**, **`REDIS_USERNAME`**, **`REDIS_PASSWORD`**, **`REDIS_SSL_ENABLED`** *(Mandatory when `REDIS_ENABLED=true`)*
    - Obtain from: **Redis Cloud Console -> Database -> Configuration / Public endpoint**.
    - Note for this project's tested Redis Cloud DB: `REDIS_PORT=15939`, `REDIS_USERNAME=default`, `REDIS_SSL_ENABLED=false` (non-TLS endpoint verified with `PONG`). Use `true` only if your Redis Cloud subscription enforces TLS on a TLS port. | `REDIS_PASSWORD` is **SECRET**.
11. **`EXECUTION_ENABLED=false`** *(Mandatory on Render Web Service)*
    - Value: `false` | Secret: No | Disables Docker sandbox execution gracefully on Render without false daemon timeout failures or weakening sandbox security.

### Optional Variables (Add Only If Overriding Defaults)

```env
JWT_ISSUER=sync-engine
JWT_AUDIENCE=sync-engine-client
JWT_ACCESS_TOKEN_EXPIRATION=900000
JWT_REFRESH_TOKEN_EXPIRATION=604800000
RGA_PERSISTENCE_WORKERS=4
APP_MONITORING_SCRAPE_TOKEN=<OPTIONAL_GENERATED_METRICS_TOKEN>
```

---

## 4. Secret-Generation Instructions

Generate strong cryptographic secrets locally in PowerShell, Linux/macOS, or OpenSSL (never commit or paste into chat/Git):

### PowerShell (Windows)
```powershell
[Convert]::ToBase64String((1..48 | ForEach-Object { Get-Random -Maximum 256 }) -as [byte[]])
```
*(Or using .NET `RandomNumberGenerator` for cryptographic strength:)*
```powershell
$bytes = New-Object byte[] 48; [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes); [Convert]::ToBase64String($bytes)
```

### OpenSSL (Linux/macOS/Git Bash)
```bash
openssl rand -base64 48
```
Use one unique 48-byte (`64`-char Base64) value for **`JWT_SECRET`**, and a different value if configuring **`APP_MONITORING_SCRAPE_TOKEN`**.

---

## 5. Production Verification Findings (Phases 4–6)

### A. Docker & Render Port / Build Context
- `backend/Dockerfile` builds multi-stage `maven:3.9.9-eclipse-temurin:21-alpine` -> `eclipse-temurin:21-jre-alpine`, runs as non-root `syncuser (10001:10001)`, binds HTTP without TLS inside container (Render terminates TLS externally and sets `X-Forwarded-*`; `server.forward-headers-strategy: native` handles this cleanly).
- **Render Build Settings Required:**
  - **Language / Runtime:** `Docker`
  - **Root Directory:** `backend` *(CRITICAL: `Dockerfile` runs `COPY pom.xml ./` and `COPY src ./src` — it will fail if Render uses repo root as Docker context!)*
  - **Dockerfile Path:** `Dockerfile` (relative to `backend`, OR `backend/Dockerfile` if build context is `backend`).
- **Port Behavior:** `application.yml` & `application-prod.yml` use `server.port: ${SERVER_PORT:8080}`. Spring Boot listens on `0.0.0.0` by default. Setting both `PORT=10000` and `SERVER_PORT=10000` ensures Render proxy and Tomcat align. *(Safe future code improvement if desired: `port: ${PORT:${SERVER_PORT:8080}}`.)*

### B. MongoDB Atlas
- `spring.mongodb.uri` + `spring.mongodb.database` + `spring.data.mongodb.auto-index-creation: true` preserve existing collections and data cleanly without destructive migrations.
- `ProdConfigurationValidator` ensures `MONGODB_URI` is non-blank and does not retain template placeholders.

### C. Redis Cloud
- Spring Data Redis (`Lettuce`) binds `REDIS_HOST`, `REDIS_PORT`, `REDIS_USERNAME`, `REDIS_PASSWORD`, `REDIS_SSL_ENABLED`, `REDIS_CONNECT_TIMEOUT`, `REDIS_TIMEOUT`.
- `RedisConfiguration` configures `autoReconnect(true)`, `pingBeforeActivateConnection(true)`, `3s` socket connect timeout, and non-blocking `RedisMessageListenerContainer` recovery.
- `management.health.redis.enabled: false` prevents transient Redis outages from flipping `/actuator/health/readiness` to `503 DOWN`. If Redis becomes unreachable, `RedisRecoveryCoordinator` switches cleanly to local-only collaboration and notifies connected clients (`DISTRIBUTED_STATUS: DEGRADED`), then restores presence/cursors/Pub-Sub on reconnect.

### D. CORS, Cookies & Security
- **CORS (`CorsConfig.java`):** Exact origin list `corsProperties.allowedOrigins()`, `allowCredentials(true)`, headers `Authorization, Content-Type, X-Requested-With`.
- **CSRF (`OriginCsrfProtectionFilter.java`):** Enforces allowed `Origin`/`Referer` + `X-Requested-With` on `POST /api/v1/auth/refresh` and `POST /api/v1/auth/logout`. **No trailing slash** allowed in `FRONTEND_ORIGIN`.
- **Cross-site Vercel <-> Render Cookies:** Because `*.vercel.app` and `*.onrender.com` are different registrable domains, `COOKIE_SECURE=true` AND `COOKIE_SAME_SITE=None` must be set.
- **WebSocket (`WebSocketConfig.java`):** Endpoint `/ws` uses `setAllowedOrigins(corsProperties.allowedOrigins())`; frontend `apiConfig.ts` automatically resolves `wss://<backend-host>/ws` from `VITE_API_BASE_URL` or `VITE_WS_URL`.

### E. Code Execution on Render
- Render Web Services **cannot mount `/var/run/docker.sock`** and do not allow privileged container-in-container execution.
- `ExecutionSandboxHealthIndicator` explicitly checks `!properties.enabled()` (`EXECUTION_ENABLED=false`) and returns `Health.up()` with `"available": false, "statusMessage": "Execution engine disabled by configuration"`.
- Keep `EXECUTION_ENABLED=false` on Render Web Service; for full Docker code execution (`Java`, `Python`, `C++`, `JavaScript`), host the backend (or a dedicated sandbox worker) on a Linux VPS / EC2 / GCE VM with Docker Engine installed (`docker-compose.prod.yml`).

### F. Render Health Check Path (Phase 5)
- `SecurityConfig.java:112-115` permits unauthenticated GET requests to `/actuator/health`, `/actuator/health/**`, `/actuator/info`, and `/api/v1/system/status`.
- `application-prod.yml:42-51` sets `show-details: when-authorized` and `probes.enabled: true` — unauthenticated requests receive only `{"status":"UP"}` with zero sensitive details.
- **Exact Render Health Check Path:**
  ```text
  /actuator/health/readiness
  ```
  *(Alternately `/actuator/health`, which also returns HTTP `200` `{"status":"UP"}` when `EXECUTION_ENABLED=false` and `REDIS_ENABLED=false` or `UP`, and `{"status":"DEGRADED"}` with HTTP `200` when `status.order` puts `degraded` after `up`.)* `/actuator/health/readiness` is best for Render ingress readiness probes.

---

## 6. Configuration Conflicts Detected (Phase 6)

1. **Render `PORT` vs `SERVER_PORT`:** `application.yml:35` & `application-prod.yml:2` read `${SERVER_PORT:8080}`, NOT `${PORT}`. Setting `PORT=10000` + `SERVER_PORT=10000` in Render fixes this without code changes.
2. **`COOKIE_SAME_SITE` default `Lax` in `application-prod.yml:30`:** Works when frontend + backend share one origin behind Nginx (`docker-compose.prod.yml`), **fails cross-origin Vercel -> Render refresh cookies** unless `COOKIE_SAME_SITE=None` is set in Render.
3. **`FRONTEND_SECONDARY_ORIGIN` ignored in `prod`:** Base `application.yml:66` reads `${FRONTEND_SECONDARY_ORIGIN}`, while `application-prod.yml:32-33` replaces `allowed-origins` with only `[${FRONTEND_ORIGIN}]`. Multi-origin deployments (e.g. preview + production domains) would require extending `application-prod.yml` or sharing one origin.
4. **`METRICS_SCRAPE_TOKEN` vs `APP_MONITORING_SCRAPE_TOKEN`:** `.env.example:67`, `docker-compose.prod.yml:31`, and `MetricsScrapeAuthFilter.java:20` Javadoc mention `METRICS_SCRAPE_TOKEN`, but `MetricsScrapeAuthFilter.java:29` injects `@Value("${app.monitoring.scrape-token:}")` and neither YAML file maps `${METRICS_SCRAPE_TOKEN:}`. Spring Boot only binds `APP_MONITORING_SCRAPE_TOKEN` unless YAML maps `METRICS_SCRAPE_TOKEN`.
5. **Localhost Redis fallback in `application.yml`:** `REDIS_HOST` defaults to `localhost` in base `application.yml:23`, overridden to `""` in `application-prod.yml:19`. Ensure `REDIS_HOST` is explicitly provided when `REDIS_ENABLED=true`.
6. **RGA compaction threshold mismatch:** `RgaPersistenceService.java:77` defaults `@Value` to `25`, whereas `application.yml:77` sets `100` (`${RGA_SNAPSHOT_COMPACTION_THRESHOLD:100}`). YAML wins at runtime (`100`).
7. **Render Docker build context mismatch risk:** [`backend/Dockerfile`](backend/Dockerfile) copies `pom.xml` and `src` from `./`, so Render **Root Directory must be `backend`**.

---

## 7. Deployment Troubleshooting & Post-Deployment Checklist

### Troubleshooting Quick Reference
- **Deployment times out waiting for port bind:** Verify BOTH `PORT=10000` and `SERVER_PORT=10000` are set in Render Environment.
- **Startup fails with `IllegalStateException` (`JWT_SECRET` / `MONGODB_URI` / `FRONTEND_ORIGIN` / `COOKIE_SECURE`):** One of those required `prod` variables is missing, `< 32` bytes (`JWT_SECRET`), or `COOKIE_SECURE=false` with `https://` `FRONTEND_ORIGIN`.
- **Login succeeds but page reload logs user out (401 on `/api/v1/auth/refresh`):** Verify `COOKIE_SECURE=true`, `COOKIE_SAME_SITE=None`, and exact `FRONTEND_ORIGIN` (no trailing `/`).
- **WebSocket fails (`403` during `/ws` handshake):** Verify `FRONTEND_ORIGIN` matches the exact Vercel URL scheme + host and Vercel uses `VITE_WS_URL=wss://<render-service>.onrender.com/ws`.
- **Dockerfile build fails (`COPY pom.xml ./`: file not found):** Set Render service **Root Directory = `backend`** and **Dockerfile Path = `Dockerfile`**.

### Post-Deployment Verification Checklist
1. `GET https://<render-backend>.onrender.com/actuator/health/readiness` -> HTTP `200`, `{"status":"UP"}` (zero internal component/secret leakage).
2. `GET https://<render-backend>.onrender.com/api/v1/system/status` -> HTTP `200`, `"success": true`.
3. Register / Login from Vercel frontend (`https://<your-app>.vercel.app`), verify `POST /api/v1/auth/refresh` succeeds after browser refresh (`200 OK`, `Set-Cookie: sync_refresh_token=...; Secure; HttpOnly; SameSite=None`).
4. Open Workspace Editor in two browsers, verify STOMP `wss://.../ws` connects, edits converge in real time, and refresh persists changes in MongoDB Atlas.
5. Verify code execution panel shows sandbox disabled cleanly (`EXECUTION_ENABLED=false`) without server errors.
