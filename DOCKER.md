# Sync Engine — Docker Architecture & Local Container Guide

## 1. Docker Services Overview

Defined in [`docker-compose.yml`](./docker-compose.yml) (local testing) and [`docker-compose.prod.yml`](./docker-compose.prod.yml) (production):

| Service | Image / Dockerfile | Exposed Ports | Non-Root User | Health Check |
|---|---|---|---|---|
| `backend` | [`backend/Dockerfile`](./backend/Dockerfile) (`eclipse-temurin:21-jre-alpine`) | `8080` (prod: internal only) | UID `10001` (`syncuser`) | `GET /actuator/health/readiness` |
| `frontend` | [`frontend/Dockerfile`](./frontend/Dockerfile) (`nginxinc/nginx-unprivileged:1.27-alpine`) | `8080` (internal only) | UID `101` (`nginx`) | `GET /healthz` |
| `proxy` | `nginxinc/nginx-unprivileged:1.27-alpine` (`nginx/nginx.conf`) | `80:8080` (`443:8443` in prod) | UID `101` (`nginx`) | `GET /nginx-health` |
| `prometheus` *(optional `--profile monitoring`)* | `prom/prometheus:v3.2.1` | `127.0.0.1:9090` | non-root default | Scrape UI |
| `grafana` *(optional `--profile monitoring`)* | `grafana/grafana:11.5.2` | `127.0.0.1:3000` | UID `472` | Web UI |
| `cadvisor` *(prod `--profile monitoring`)* | `gcr.io/cadvisor/cadvisor:v0.49.1` | internal `8080` | host read-only cgroups | Scrape endpoint |

---

## 2. Multi-Stage Builds & Security Choices

- **Backend Multi-Stage Build:** Stage 1 (`maven:3.9.9-eclipse-temurin-21-alpine`) compiles `app.jar`; Stage 2 (`eclipse-temurin:21-jre-alpine`) runs as unprivileged `syncuser` (UID `10001`), never copies `.env` or source files, and enables container-aware G1GC heap flags (`-XX:InitialRAMPercentage=35.0 -XX:MaxRAMPercentage=70.0`).
- **Frontend Multi-Stage Build:** Stage 1 (`node:22-alpine`) runs `npm ci`, `npm run lint`, and `npm run build`; Stage 2 copies static `dist/` into `nginxinc/nginx-unprivileged:1.27-alpine` with immutable asset caching, `no-store` HTML/runtime config caching, and `40-runtime-config.sh` injecting ONLY public endpoint URLs (`SYNC_PUBLIC_API_BASE_URL`, `SYNC_PUBLIC_WS_URL`).

---

## 3. Code Execution Architecture (External Provider)

- Code execution no longer requires mounting `/var/run/docker.sock`, `docker-cli`, or sibling containers inside the backend host.
- `CodeExecutionService` delegates execution over HTTPS via `OnlineCompilerExecutionProvider` (`ONLINE_COMPILER_API_KEY` stays strictly in backend environment variables; never forwarded to the frontend or Vercel).
- Containerized Render, Railway, VPS, and Docker Compose deployments all execute supported code (`java`, `python`, `c`, `cpp`, `javascript`, `typescript`, `go`, `csharp`, `php`, `ruby`, `rust`) without Docker-in-Docker privileges.

---

## 4. Container Resource Limits (Sized from Phase 19 Baselines)

Measured Phase 19 JVM heap grew up to `~1.8 GB` under `100` concurrent WebSocket test clients in a single JVM (`~437 MB` during `60s` soak):
- `backend`: `1536m` limit (`local`) / `2048m` limit + `2.0` CPUs (`prod`), JVM `MaxRAMPercentage=70.0` (~1.4 GB max heap in prod).
- `frontend`: `256m` limit, `0.5` CPUs.
- `proxy`: `256m` limit, `0.5` CPUs.
- OnlineCompiler execution caps: up to `30s` (`10s` default) execution timeout, up to `512 MB` memory limit, `100 KB` max source, `32 KB` max stdin, `50` req/min backend provider ceiling.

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
