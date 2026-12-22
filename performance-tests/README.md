# Sync Engine Load & Performance Tests (`performance-tests/`)

This directory contains **k6** load-testing scripts organized by subsystem, paired with safe default configuration in `config/workloads.json`, plus instructions for the automated Maven & Vitest benchmark suites.

> **Important Safety Rule:** Run load tests ONLY against a local or disposable staging backend (`http://localhost:8080`, `ws://localhost:8080/ws`) connected to local MongoDB / Redis test databases—never against production MongoDB Atlas or Redis Cloud clusters.

---

## Primary Load-Testing Tool: k6

- **Why k6:** Single unified JavaScript-based engine supporting both HTTP REST APIs and WebSocket (`k6/ws`) scenarios with built-in p50/p90/p95/p99 latency distributions and threshold gates.
- **Prerequisites (for live server load runs):**
  - Start local MongoDB & Redis (`docker compose -f docker-compose.redis.yml up -d`).
  - Start backend with test/local rate limits sized appropriately for the selected profile:
    ```powershell
    cd backend
    .\mvnw.cmd spring-boot:run
    ```
  - Install k6 (`winget install k6.k6` on Windows or `brew install k6` on macOS).

---

## Directory Layout

- `config/workloads.json`: Safe default VU counts, stages, and thresholds for baseline/light/moderate/heavy/stress/endurance profiles.
- `rest/rest-api-load.js`: Authentication, workspace CRUD, files, revision history, chat REST, and execution capabilities.
- `websocket/ws-stomp-load.js`: STOMP WebSocket connection establishment, JWT auth, `JOIN_ROOM`, `PING`/`PONG`, and disconnect/reconnect.
- `crdt/crdt-collab-load.js`: Multi-user concurrent CRDT operation & batch synchronization over STOMP.
- `persistence/persistence-batch-load.js`: Single-op vs batched CRDT persistence latency & durable ACK throughput.
- `chat/chat-load.js`: Real-time STOMP chat burst & paginated REST history.
- `execution/execution-load.js`: Controlled concurrency (1, 2, 5 simultaneous) Docker execution load test.
- `stress/stress-ramp.js`: Controlled ramp stages to identify saturation limits.
- `endurance/endurance-soak.js`: 5m/15m steady-state soak test for memory, thread, and queue stability.

---

## Example k6 Invocations

```powershell
# REST API baseline
k6 run -e BASE_URL=http://localhost:8080/api/v1 performance-tests/rest/rest-api-load.js

# WebSocket STOMP ramp (adjust WS_CONNECTIONS=5|10|25|50|100)
k6 run -e WS_URL=ws://localhost:8080/ws -e WS_CONNECTIONS=25 -e JWT_TOKEN=<token> -e WORKSPACE_ID=<id> performance-tests/websocket/ws-stomp-load.js

# Controlled 5-minute endurance soak
k6 run -e DURATION=5m -e BASE_URL=http://localhost:8080/api/v1 -e WS_URL=ws://localhost:8080/ws performance-tests/endurance/endurance-soak.js
```

---

## Reproducible In-Repo Benchmarks (Zero External Tools Required)

For automated baseline/regression benchmarking against real Spring Boot + MongoDB + embedded Redis + Vitest runtimes, run:

```powershell
# Backend Phase 19 Benchmarks (REST, WS, CRDT, MongoDB, Redis, Chat, Execution, Failure Recovery)
cd backend
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21.0.12"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\mvnw.cmd test "-Dtest=Phase19PerformanceBenchmarkTest"

# Backend Stress & Endurance Soak (default 20s quick smoke; set -Dsyncengine.perf.enduranceSeconds=300 for 5m soak)
.\mvnw.cmd test "-Dtest=Phase19StressAndEnduranceTest" "-Dsyncengine.perf.enduranceSeconds=60"

# Frontend Performance Benchmarks (CRDT 10k-char paste/delete, IndexedDB batching, Chat 200-msg render)
cd ..\frontend
npx vitest run src/test/PerformanceBenchmark.test.tsx --testTimeout=60000
```
