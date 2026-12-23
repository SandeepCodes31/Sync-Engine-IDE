# Sync Engine — Production Deployment Guide

## 1. Architecture Overview

Sync Engine runs as a stateless-application Tier + managed external state Tier behind an Nginx reverse proxy:

```text
Browser (HTTPS / WSS)
   └─► Reverse Proxy (`proxy`: nginxinc/nginx-unprivileged)
         ├── /api/*, /ws, /actuator/health  ──► Backend (`backend`: Java 21 Spring Boot 4.2)
         │                                        ├── MongoDB Atlas (durable documents, revisions, chat, users)
         │                                        ├── Redis Cloud (optional/multi-instance Pub/Sub & presence)
         │                                        └── OnlineCompiler.io HTTPS API (remote code execution)
         └── /* (SPA + /assets/* + /runtime-config.js) ──► Frontend (`frontend`: Nginx serving React/Monaco Vite bundle)
```

- **External Managed Services:** MongoDB Atlas (`MONGODB_URI`) and Redis Cloud (`REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`, `REDIS_SSL_ENABLED=true`) remain external managed services outside Docker Compose.
- **No Cloud Spend / Manual Approval:** Configuration files are ready for deployment, without automatically provisioning any paid cloud resources.

---

## 2. Deployment Platform Evaluation (Phase M)

| Platform | Docker Compose / Dockerfile | Sticky WebSockets | Secrets & Env Mgmt | Code Execution Support | Pricing & Portfolio Fit |
|---|---|---|---|---|---|
| **Ubuntu VPS / AWS EC2 / GCP GCE / Azure VM** | Full Compose + custom `nginx.prod.conf` | Native (`Upgrade` + 3600s timeouts) | `.env` protected (`chmod 600`) | **Yes** — HTTPS OnlineCompiler.io provider (no Docker socket required) | Predictable (~$5–$12/mo VM) |
| **AWS ECS (EC2 launch type)** | Full container control | ALB native WebSockets | AWS Secrets Manager / SSM | **Yes** — works on EC2 & Fargate | Higher ops complexity |
| **Render / Railway / Fly.io** | Dockerfile deploy | Supported | Dashboard secret injection | **Yes** — HTTPS OnlineCompiler.io provider (`ONLINE_COMPILER_API_KEY`) | Recommended PaaS deploy with Vercel frontend |

### Primary Recommendation (Student Portfolio + Production Security)
Deploy **frontend (`sync-engine-frontend`) on Vercel** and **backend (`sync-engine-backend`) on Render** (or deploy both behind Nginx via `docker-compose.prod.yml` on a Linux VM) backed by **MongoDB Atlas (M0/Flex)**, **Redis Cloud (Free/Essentials)**, and **OnlineCompiler.io** (`ONLINE_COMPILER_API_KEY` set exclusively in Render/backend env).

---

## 3. Production Environment Variables

Copy `.env.example` to `.env` (never commit `.env` to Git; `chmod 600 .env`):

Required under `SPRING_PROFILES_ACTIVE=prod` (enforced by `JwtConfig` and `ProdConfigurationValidator`):
- `MONGODB_URI`: MongoDB Atlas connection string (`mongodb+srv://...`)
- `MONGODB_DATABASE`: e.g. `sync_engine`
- `JWT_SECRET`: cryptographically random string **>= 32 bytes** (`openssl rand -base64 48`)
- `FRONTEND_ORIGIN`: exact HTTPS origin (e.g. `https://sync.example.com`)
- `COOKIE_SECURE=true` (required whenever `FRONTEND_ORIGIN` uses `https://`)
- `REDIS_ENABLED=true|false`, `REDIS_HOST`, `REDIS_PORT`, `REDIS_USERNAME`, `REDIS_PASSWORD`, `REDIS_SSL_ENABLED=true`
- `METRICS_SCRAPE_TOKEN`: random secret token shared between `backend` and `prometheus`
- `GRAFANA_ADMIN_PASSWORD`: strong password for Grafana

Frontend public runtime config (zero secrets):
- `SYNC_PUBLIC_API_BASE_URL=/api/v1` (same-origin behind Nginx proxy)
- `SYNC_PUBLIC_WS_URL=` (optional; auto-derives `wss://<host>/ws`)

---

## 4. Domain, DNS & HTTPS Setup (Let's Encrypt / Certbot)

1. Point your DNS `A` record (`sync.example.com`) to the server's public IPv4 address.
2. Replace `server_name _;` in `nginx/nginx.prod.conf` with your domain or mount TLS certs from `/etc/letsencrypt/live/<domain>/` into `/etc/nginx/certs/` (`fullchain.pem` & `privkey.pem` — never baked into images).
3. Provision certificate on host via Certbot webroot or standalone challenge:
   ```bash
   sudo certbot certonly --standalone -d sync.example.com --agree-tos -m admin@example.com
   ```
4. `nginx/nginx.prod.conf` automatically redirects HTTP (`80`) to HTTPS (`443`), enables `TLSv1.2`/`TLSv1.3`, sets HSTS (`max-age=31536000; includeSubDomains`), and proxies WebSockets (`wss://`) with `3600s` read/send timeouts.
5. Schedule automated renewal (`certbot renew --deploy-hook "docker compose -f docker-compose.prod.yml exec proxy nginx -s reload"`).

---

## 5. Initial Deployment, Updates & Rollback

### Initial Deployment
```powershell
cp .env.example .env
# Edit .env with real Atlas URI, JWT_SECRET, FRONTEND_ORIGIN, Redis Cloud, METRICS_SCRAPE_TOKEN
docker compose -f docker-compose.prod.yml config
docker compose -f docker-compose.prod.yml --profile monitoring build
docker compose -f docker-compose.prod.yml --profile monitoring up -d
docker compose -f docker-compose.prod.yml ps
```

Verify health:
```powershell
curl -s https://sync.example.com/actuator/health/liveness
curl -s https://sync.example.com/actuator/health/readiness
```

### Application Update & Rollback
Tag builds by Git SHA (`$env:IMAGE_TAG="v1.0.1"`) before running `build`:
```powershell
# Update
docker compose -f docker-compose.prod.yml build backend frontend
docker compose -f docker-compose.prod.yml up -d backend frontend

# Rollback to prior tag
$env:IMAGE_TAG="v1.0.0"
docker compose -f docker-compose.prod.yml up -d backend frontend
```
> **Note:** Single-VM Compose updates recreate containers sequentially with ~10–25s graceful shutdown + readiness warmup; **zero-downtime rolling updates require at least 2 backend replicas behind an external load balancer + Redis Cloud enabled**.
