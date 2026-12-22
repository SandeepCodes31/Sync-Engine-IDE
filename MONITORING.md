# Sync Engine — Monitoring, Health & Alerting Guide

## 1. Health Endpoints

| Endpoint | Purpose | Auth Required | Notes |
|---|---|---|---|
| `GET /actuator/health/liveness` | Container process liveness | No (public OK/DOWN only) | Used by orchestrators |
| `GET /actuator/health/readiness` | Traffic acceptance readiness | No (public OK/DOWN only) | Checks MongoDB + Spring availability |
| `GET /actuator/health` | Aggregate health + dependency breakdown | Details visible **only when authenticated** (`when-authorized`) | Components: `mongo`, `distributedCommunication`, `executionSandbox`, `livenessState`, `readinessState` |
| `GET /actuator/info` | Non-sensitive app version & metadata | No (env hidden in prod) | Never leaks credentials |
| `GET /api/v1/system/distributed-status` | Redis Pub/Sub & single-node/cluster state | JWT Authenticated | Exposes `UP`, `DEGRADED`, or `DISABLED` |
| `GET /nginx-health` (proxy) & `GET /healthz` (frontend) | Static web server liveness | Internal / Local | Used by Compose `HEALTHCHECK` |

**Non-Fatal Optional Dependencies:** Disabled Redis (`REDIS_ENABLED=false`) reports `UP` (`DISABLED`); unavailable Docker daemon or degraded Redis reports `DEGRADED` component status below `up` in Actuator status order (`down, out-of-service, unknown, up, degraded`) so collaborative editing continues without restarting the backend container. `DockerSandboxHealthIndicator` reads `CodeExecutionService`'s cached probe (`capabilityCacheMs: 10000`) and never spawns test containers per healthcheck.

---

## 2. Metrics Architecture (`SyncPerformanceMetrics` + Micrometer / Prometheus)

- **JSON Summary Endpoint:** `GET /api/v1/system/sync-metrics` (JWT authenticated) exposes rolling p50/p95/max latencies and counters across CRDT apply, MongoDB write-behind batches, ACKs, Redis publish, compactions, WebSocket connections/frames, chat persistence, code execution queue/duration, and rate-limit events.
- **Prometheus Scrape Endpoint:** `GET /actuator/prometheus` exposed via `io.micrometer:micrometer-registry-prometheus` + `SyncMicrometerBinder`.
  - **Security:** Blocked at the Nginx proxy (`403 Forbidden` externally) and protected in `SecurityConfig` by `MetricsScrapeAuthFilter` (`METRICS_SCRAPE_TOKEN` via `Bearer` or `X-Metrics-Token`).
  - **Cardinality:** Strictly aggregate gauges/counters; zero user IDs, workspace IDs, file IDs, or user content in metric tags.

---

## 3. Starting Prometheus & Grafana Dashboard

```powershell
docker compose --profile monitoring up -d
```
- **Prometheus:** `http://127.0.0.1:9090` (15s scrape interval, 15–30 day retention)
- **Grafana:** `http://127.0.0.1:3000` (auto-provisioned **Sync Engine — Production Overview** dashboard in folder `Sync Engine`, containing 11 panels: Backend Health, Active WS Connections, Persistence Queue Depth, Execution Queue Depth, 5xx Error Ratio, JVM Heap Used/Max, CPU Usage, HTTP p95 Latency, CRDT & Chat Throughput, Mongo/ACK/Redis p95 Latencies, Code Execution & Container Memory).

---

## 4. Alert Rules & Thresholds ([`alerts.yml`](./monitoring/prometheus/alerts.yml))

Thresholds are grounded in measured Phase 19 local baselines (with external Atlas/Redis network margin):

| Alert Name | Severity | Condition | Phase 19 Baseline / Rationale |
|---|---|---|---|
| `SyncEngineBackendDown` | **critical** | `up{job="sync-engine-backend"} == 0` for `1m` | Target unreachable / process down |
| `SyncEngineHighApiErrorRate` | **critical** | 5xx ratio `> 5%` for `2m` | Baseline: `0%` errors |
| `SyncEngineMongoPersistFailures` | **critical** | `increase(sync_engine_persistence_failures_total[5m]) > 0` | Baseline: `0` durable failures |
| `SyncEngineHighApiLatencyP95` | **warning** | REST p95 `> 500 ms` for `5m` | Baseline: `4–90 ms` |
| `SyncEngineHighJvmHeapUsage` | **warning** | Heap `> 85%` of `-Xmx` for `5m` | Baseline: `337–437 MB` in 60s soak |
| `SyncEnginePersistenceQueueGrowing` | **warning** | `sync_engine_persistence_queue_depth > 250` for `2m` | Steady-state baseline: `0` |
| `SyncEngineMongoPersistLatencyHigh` | **warning** | `sync_engine_mongo_persist_p95_ms > 2000` for `3m` | Target SLO `< 2s` |
| `SyncEngineRedisPublishLatencyHigh` | **warning** | `sync_engine_redis_publish_p95_ms > 250` for `3m` | Multi-instance baseline: `~5.8 ms` |
| `SyncEngineContainerMemoryHigh` | **warning** | Container working set `> 85%` of limit for `5m` | Prevent OOM kill |
| `SyncEngineRateLimitSpike` | **info** | `> 50` rate-limit hits in `5m` | Detect retry storms / abuse |

> **Notification Note:** Alert rules evaluate inside Prometheus and appear in Prometheus `/alerts` UI and Grafana dashboards; no external PagerDuty/Slack/SMTP webhook credentials are configured by default.

---

## 5. Structured Logs & Rotation

- Log pattern (`logback-spring.xml`): `timestamp level [req=<requestId>] [thread] logger : message` (`RequestCorrelationFilter` propagates safe `X-Request-Id` headers).
- Passwords, JWTs, `MONGODB_URI`, and `REDIS_PASSWORD` are never logged.
- Docker `json-file` driver caps logs (`max-size: 10m–20m`, `max-file: 3–10`) so container disks cannot fill unboundedly.
