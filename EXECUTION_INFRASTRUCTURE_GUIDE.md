# Sync Engine — Production Code Execution & Docker Sandbox Deployment Guide

## 1. Why Render Web Services Cannot Run User Containers Directly

Sync Engine's `DockerSandboxExecutor` executes user code inside hardened ephemeral containers (`--network=none`, `--cap-drop=ALL`, `--security-opt=no-new-privileges:true`, `--read-only`, `--user 65534:65534`, `--pids-limit`, `--memory`, `--cpus`).

Render Web Services (Free & standard tiers):
- Can **build and run** a Docker image for the Spring Boot backend itself (`backend/Dockerfile`).
- **Cannot** expose `/var/run/docker.sock`, run a nested Docker daemon, or allow `--privileged` container-in-container isolation.

Consequently, flipping `EXECUTION_ENABLED=true` on Render in `local` mode always fails with `Docker execution sandbox is unavailable`.

---

## 2. Production Architecture (`remote` Mode + Dedicated `sandbox-runner`)

```text
Vercel Frontend (React / Monaco)
        │ HTTPS REST + WSS STOMP
        ▼
Render Backend (Spring Boot API, EXECUTION_ENABLED=true, EXECUTION_MODE=remote)
        │ Authenticated HTTPS (Bearer SANDBOX_AUTH_TOKEN, NDJSON streaming)
        ▼
Dedicated Sandbox Host (Linux VM / VPS / EC2 / Droplet / Fly Machine)
 ├── Caddy TLS Reverse Proxy (:443 -> sandbox-runner:8090)
 └── sandbox-runner (non-root container -> /var/run/docker.sock or TLS DOCKER_HOST)
       ├── eclipse-temurin:21-jdk-alpine (Java)
       ├── python:3.12-alpine (Python)
       ├── gcc:14-bookworm (C / C++)
       └── node:22-alpine (JavaScript)
```

---

## 3. Environment Variables Reference

### A. Render Backend (`sync-engine-backend`) Variables

| Variable | Purpose | Example Non-Secret Value | Required on Render? | Secret? | Redeploy Required? |
|---|---|---|---|---|---|
| `EXECUTION_ENABLED` | Master switch for execution engine (`false` until runner is live) | `true` (after deploying `sandbox-runner`), else `false` | Conditional | No | Yes |
| `EXECUTION_MODE` | Execution transport (`local` = local Docker socket, `remote` = HTTPS `sandbox-runner`) | `remote` | Yes for Render execution | No | Yes |
| `EXECUTION_REMOTE_URL` | HTTPS base URL of the dedicated `sandbox-runner` service | `https://sandbox.yourdomain.com` | Yes when `EXECUTION_MODE=remote` | No | Yes |
| `EXECUTION_REMOTE_AUTH_TOKEN` | Bearer shared secret sent to `sandbox-runner` (`>= 24` chars; must match `SANDBOX_AUTH_TOKEN`) | `<GENERATE_RANDOM_TOKEN>` | Yes when `EXECUTION_MODE=remote` | **Yes** | Yes |
| `EXECUTION_REMOTE_CONNECT_TIMEOUT_MS` | HTTP connect & probe timeout to `sandbox-runner` | `5000` | No | No | Yes |
| `EXECUTION_REMOTE_REQUEST_TIMEOUT_MS` | Streaming execution HTTP timeout | `75000` | No | No | Yes |
| `EXECUTION_HEALTH_MONITOR_INTERVAL_MS` | Scheduled background recovery poll cadence | `15000` | No | No | Yes |

### B. Dedicated Execution Service (`sandbox-runner`) Variables

| Variable | Purpose | Example Non-Secret Value | Required? | Secret? | Redeploy Required? |
|---|---|---|---|---|---|
| `SANDBOX_AUTH_TOKEN` | Constant-time verified Bearer token required on all `/v1/sandbox/**` calls (`>= 24` chars) | `<GENERATE_RANDOM_TOKEN>` | **Yes** | **Yes** | Yes |
| `SANDBOX_DOMAIN` | Public HTTPS domain managed by Caddy TLS in `docker-compose.sandbox.yml` | `sandbox.yourdomain.com` | Yes (Compose proxy) | No | Yes |
| `DOCKER_GID` | Host `/var/run/docker.sock` group ID (`stat -c '%g' /var/run/docker.sock`) | `999` (or `0` root group) | Yes on Linux Compose | No | Yes |
| `DOCKER_HOST` | Optional explicit Docker daemon endpoint (Unix socket, `npipe://`, or `tcp://...:2376` with TLS) | *(blank for mounted `/var/run/docker.sock`)* | No | No | Yes |
| `DOCKER_TLS_VERIFY` | Enforces TLS client verification on remote `tcp://` Docker endpoints (`1` required for TCP) | `1` (only if TCP) | Conditional | No | Yes |
| `DOCKER_CERT_PATH` | Directory containing `ca.pem`, `cert.pem`, `key.pem` for remote TLS Docker | `/etc/docker/certs` | Conditional | No | Yes |
| `DOCKER_CONNECT_TIMEOUT` | Docker daemon connection probe timeout (ms) | `5000` | No | No | Yes |
| `DOCKER_OPERATION_TIMEOUT` | Docker image/smoke check operation timeout (ms) | `30000` | No | No | Yes |
| `EXECUTION_DOCKER_RUNTIME` | Optional container runtime (set `runsc` if gVisor is installed on host Linux VM) | *(blank = default `runc`, or `runsc`)* | No | No | Yes |
| `EXECUTION_MAX_CONCURRENT` | Max simultaneous user execution containers on the sandbox VM | `4` | No | No | Yes |
| `EXECUTION_TIMEOUT_MS` | Default program runtime timeout (ms) | `5000` | No | No | Yes |
| `EXECUTION_MAX_TIMEOUT_MS` | Hard ceiling for remote timeout requests (ms) | `65000` | No | No | Yes |
| `EXECUTION_MAX_MEMORY_MB` | Hard memory cap per execution container (MB) | `512` | No | No | Yes |
| `EXECUTION_CPUS` | Hard CPU quota per container | `1.0` | No | No | Yes |
| `EXECUTION_PIDS_LIMIT` | Fork-bomb protection (`--pids-limit`) | `32` | No | No | Yes |
| `EXECUTION_MAX_OUTPUT_BYTES` | Combined stdout/stderr cap (bytes) | `1048576` | No | No | Yes |

> **Security Rule:** NEVER set `EXECUTION_REMOTE_AUTH_TOKEN`, `SANDBOX_AUTH_TOKEN`, or `DOCKER_*` variables in **Vercel** frontend environment variables. Frontend talks only to Render (`VITE_API_BASE_URL`), never directly to `sandbox-runner`.

---

## 4. Recommended Infrastructure & Exact Deployment Steps

- **Recommended Infrastructure:** Single **2 vCPU / 2–4 GB RAM Linux VM** (AWS EC2 `t3.small`, DigitalOcean Droplet ~$12/mo, Hetzner CX22 ~€4/mo, or Oracle Cloud Free Tier ARM/AMD Ubuntu VM) running Docker Engine + `docker-compose.sandbox.yml` (with optional gVisor `runsc` for VM-grade kernel isolation).
- **Cost & Approval Note:** No paid cloud infrastructure is provisioned automatically; keep `EXECUTION_ENABLED=false` on Render until you deploy the VM below.

### Step 1: Provision Linux Docker VM & Point DNS
1. Provision an Ubuntu 24.04 VM with Docker Engine + Docker Compose plugin installed.
2. Open inbound firewall ports **80** and **443** (for Caddy Let's Encrypt HTTPS); keep port `8090` private inside the Docker bridge network (`expose: "8090"`).
3. Point DNS `A` record `sandbox.yourdomain.com` -> VM public IPv4.

### Step 2: Configure & Start `sandbox-runner`
```bash
git clone https://github.com/SandeepCodes31/Sync-Engine-IDE.git
cd Sync-Engine-IDE
cp sandbox-runner/.env.example .env

# Generate shared secret (save for Render EXECUTION_REMOTE_AUTH_TOKEN)
openssl rand -base64 48
# Set SANDBOX_AUTH_TOKEN, SANDBOX_DOMAIN=sandbox.yourdomain.com, DOCKER_GID=$(stat -c '%g' /var/run/docker.sock) in .env

docker compose -f docker-compose.sandbox.yml --env-file .env up -d --build
```

### Step 3: Verify `sandbox-runner` Health Before Enabling on Render
```bash
curl -sS -H "Authorization: Bearer <SANDBOX_AUTH_TOKEN>" \
  https://sandbox.yourdomain.com/v1/sandbox/health
```
Confirm the JSON response includes `"daemonAvailable": true`, `"state": "READY"`, and all 4 images (`eclipse-temurin:21-jdk-alpine`, `python:3.12-alpine`, `gcc:14-bookworm`, `node:22-alpine`).

### Step 4: Enable on Render
In **Render Dashboard -> `sync-engine-backend` -> Environment**, set:
```env
EXECUTION_ENABLED=true
EXECUTION_MODE=remote
EXECUTION_REMOTE_URL=https://sandbox.yourdomain.com
EXECUTION_REMOTE_AUTH_TOKEN=<SAME_SANDBOX_AUTH_TOKEN>
```
Save and wait for Render to redeploy, then verify `/actuator/health` (authenticated) shows `executionSandbox.status = UP` and test **Run** in `https://sync-engine-ide.vercel.app`.
