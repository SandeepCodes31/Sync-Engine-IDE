# Sync Engine — Operations, Backup & Incident Runbook

## 1. Day-2 Service Management

```powershell
# Start core stack (build + background start)
docker compose up -d --build

# Start with Prometheus + Grafana monitoring profile
docker compose --profile monitoring up -d

# Check status and container health states
docker compose ps

# Restart a single service gracefully (backend triggers 20-25s drain & persistence flush)
docker compose restart backend

# Stop everything cleanly
docker compose down
```

### Log Inspection Commands
```powershell
docker compose logs -f --tail=100 backend
docker compose logs -f --tail=100 frontend
docker compose logs -f --tail=100 proxy
docker compose ps
```

---

## 2. Failure Diagnosis Playbook

### A. Backend Unhealthy / Failing Readiness
1. Check `docker compose logs --tail=200 backend` for startup validators (`JWT_SECRET`, `MONGODB_URI`, `FRONTEND_ORIGIN`).
2. Test readiness breakdown using a valid JWT:
   ```powershell
   curl -H "Authorization: Bearer <ACCESS_JWT>" http://localhost:8080/actuator/health
   ```
3. Verify `components.mongo.status == UP`. If MongoDB Atlas fails TLS or IP access list checks, backend returns `503 SERVICE_UNAVAILABLE` safely without losing already-acknowledged operations.

### B. Redis Distributed Degraded Mode
- Check `GET /api/v1/system/distributed-status`.
- If `DEGRADED`, `RedisRecoveryCoordinator` automatically retries health every scheduled interval while preserving single-node collaboration and MongoDB persistence. Verify `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`, and `REDIS_SSL_ENABLED=true` for Redis Cloud TLS.

### C. WebSocket / STOMP Failures Through Reverse Proxy
1. Confirm `proxy` config preserves `Upgrade: websocket` and `Connection: upgrade` with `proxy_read_timeout 3600s`.
2. Verify `FRONTEND_ORIGIN` matches browser origin (`OriginCsrfProtectionFilter` & `CorsConfig` reject mismatched origins).

### D. Code Execution Unavailable
1. Inspect `GET /api/v1/executions/capabilities`.
2. Confirm `ONLINE_COMPILER_ENABLED=true`, `ONLINE_COMPILER_BASE_URL=https://api.onlinecompiler.io`, and `ONLINE_COMPILER_API_KEY` is configured cleanly in the backend environment (never in Vercel/frontend).
3. If OnlineCompiler.io returns `429`, check workspace rate-limit / provider monthly quota status (`100,000 runs/month`, `60 req/min`, `4` concurrent runs on Free tier).

---

## 3. Backup & Disaster Recovery (MongoDB Atlas + Config)

### Database Backup Strategy (MongoDB Atlas)
- **Atlas Continuous Cloud Backup / Daily Snapshots:** Enable daily scheduled snapshots + Point-In-Time Recovery (PITR) on MongoDB Atlas (M10+ clusters) or automated `mongodump` exports to encrypted object storage (`S3`/`GCS` KMS-encrypted) on M0/Flex tiers.
- **Logical Export (Isolated Test / Staging Verification):**
  ```bash
  mongodump --uri="$MONGODB_URI" --db=sync_engine --archive=sync-engine-backup-$(date +%F).gz --gzip
  ```
- **Isolated Restore Drill (Never run directly on live prod DB without staging validation):**
  ```bash
  mongorestore --uri="$MONGODB_STAGING_URI" --nsFrom="sync_engine.*" --nsTo="sync_engine_restore_check.*" --archive=sync-engine-backup-YYYY-MM-DD.gz --gzip
  ```
- **Post-Restore Verification:**
  1. Check document counts across `users`, `workspaces`, `workspace_files`, `rga_documents`, `rga_snapshots`, `rga_operations`, `document_revisions`, and `chat_messages`.
  2. Run `RgaPersistenceService` recovery by opening collaborative files in a staging instance and confirming visible text & revision history match.

### Configuration & Secret Backup
- Version-control `.env.example`, Compose files, `nginx/`, and `monitoring/` in Git.
- Store production `.env` secrets exclusively in your cloud secret manager or encrypted password vault (1Password / AWS Secrets Manager / Bitwarden) — **never store plaintext passwords or keys in repository backups**.
