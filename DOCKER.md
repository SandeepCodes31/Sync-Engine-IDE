# Sync Engine — Docker Architecture & Local Container Guide

## 1. Docker Services Overview

Defined in [`docker-compose.yml`](./docker-compose.yml) (local testing) and [`docker-compose.prod.yml`](./docker-compose.prod.yml) (production):

| Service | Image / Dockerfile | Exposed Ports | Non-Root User | Health Check |
|---|---|---|---|---|
| `backend` | [`backend/Dockerfile`](./backend/Dockerfile) (`eclipse-temurin:21-jre-alpine` + `docker-cli`) | `8080` (prod: internal only) | UID `10001` (`syncuser`) | `GET /actuator/health/readiness` |
| `frontend` | [`frontend/Dockerfile`](./frontend/Dockerfile) (`nginxinc/nginx-unprivileged:1.27-alpine`) | `8080` (internal only) | UID `101` (`nginx`) | `GET /healthz` |
| `proxy` | `nginxinc/nginx-unprivileged:1.27-alpine` (`nginx/nginx.conf`) | `80:8080` (`443:8443` in prod) | UID `101` (`nginx`) | `GET /nginx-health` |
| `prometheus` *(optional `--profile monitoring`)* | `prom/prometheus:v3.2.1` | `127.0.0.1:9090` | non-root default | Scrape UI |
| `grafana` *(optional `--profile monitoring`)* | `grafana/grafana:11.5.2` | `127.0.0.1:3000` | UID `472` | Web UI |
| `cadvisor` *(prod `--profile monitoring`)* | `gcr.io/cadvisor/cadvisor:v0.49.1` | internal `8080` | host read-only cgroups | Scrape endpoint |

---

## 2. Multi-Stage Builds & Security Choices

- **Backend Multi-Stage Build:** Stage 1 (`maven:3.9.9-eclipse-temurin-21-alpine`) compiles `app.jar`; Stage 2 (`eclipse-temurin:21-jre-alpine`) runs as unprivileged `syncuser` (UID `10001`), installs only `docker-cli`, never copies `.env` or source files, and enables container-aware G1GC heap flags (`-XX:InitialRAMPercentage=35.0 -XX:MaxRAMPercentage=70.0`).
- **Frontend Multi-Stage Build:** Stage 1 (`node:22-alpine`) runs `npm ci`, `npm run lint`, and `npm run build`; Stage 2 copies static `dist/` into `nginxinc/nginx-unprivileged:1.27-alpine` with immutable asset caching, `no-store` HTML/runtime config caching, and `40-runtime-config.sh` injecting ONLY public endpoint URLs (`SYNC_PUBLIC_API_BASE_URL`, `SYNC_PUBLIC_WS_URL`).

---

## 3. Code Execution Sandbox Trust Boundary (CRITICAL)

- The backend container runs `docker` CLI against `/var/run/docker.sock` (`group_add: ${DOCKER_GID:-0}`) and writes temporary execution directories under `/tmp/sync-engine-exec` (bind-mounted identically `/tmp/sync-engine-exec:/tmp/sync-engine-exec` so host/WSL2 Docker daemon locates `/work` inside sibling containers cleanly).
- Every user execution container spawned by `DockerSandboxExecutor` enforces:
  - `--network none` and `--ipc none`
  - `--user 65534:65534` (nobody)
  - `--cap-drop=ALL` and `--security-opt=no-new-privileges:true`
  - `--read-only` root filesystem + `--tmpfs /tmp:rw,noexec,nosuid,size=32m`
  - `--pids-limit`, `--ulimit nofile=64:64`, `--cpus`, `--memory`, `--memory-swap`
  - Host environment secret scrubbing (`MONGODB_URI`, `JWT_SECRET`, `REDIS_PASSWORD` are NEVER forwarded)
  - Zero access to `/var/run/docker.sock` or backend files.
- To disable Docker socket mounting in locked-down PaaS hosts, remove the socket volume and set `EXECUTION_ENABLED=false`.

### Language Images Required for Code Execution
Pre-pull verified images on the host Docker engine:
```powershell
docker pull eclipse-temurin:21-jdk-alpine
docker pull python:3.12-alpine
docker pull gcc:14-bookworm
docker pull node:22-alpine
```

---

## 4. Container Resource Limits (Sized from Phase 19 Baselines)

Measured Phase 19 JVM heap grew up to `~1.8 GB` under `100` concurrent WebSocket test clients in a single JVM (`~437 MB` during `60s` soak):
- `backend`: `1536m` limit (`local`) / `2048m` limit + `2.0` CPUs (`prod`), JVM `MaxRAMPercentage=70.0` (~1.4 GB max heap in prod).
- `frontend`: `256m` limit, `0.5` CPUs.
- `proxy`: `256m` limit, `0.5` CPUs.
- Per execution sandbox container: Java/C++ `256 MB`, Python/JS `128 MB`, `1.0` CPU, `32` PIDs, `5s` timeout.

---

## 5. Common Docker Troubleshooting

```powershell
# Inspect Compose resolved config
docker compose config

# Verify daemon & containers
docker compose ps

# Inspect logs
docker compose logs -f backend
docker compose logs -f frontend
docker compose logs -f proxy

# Verify internal readiness from inside backend container
docker compose exec backend wget -qO- http://127.0.0.1:8080/actuator/health/readiness
```
