# Sync Engine — Local Development Guide

## 1. Prerequisites

| Tool | Required Version / Notes |
|---|---|
| **Java JDK** | Java 21 LTS (`JAVA_HOME` pointing to JDK 21) |
| **Node.js & npm** | Node 20+ (verified on v22.16.0) |
| **MongoDB** | Local MongoDB (`localhost:27017`) or MongoDB Atlas URI |
| **Redis** *(optional for single-node)* | Redis 7+ or Redis Cloud (`REDIS_ENABLED=false` works out of the box locally) |
| **Docker Engine** *(for Code Execution)* | Docker Desktop / Docker Engine with pre-pulled `eclipse-temurin:21-jdk-alpine`, `python:3.12-alpine`, `gcc:14-bookworm`, `node:22-alpine` |

---

## 2. Environment Configuration

### Backend (`backend/.env`)
```powershell
Copy-Item backend\.env.example backend\.env
```
Edit `backend/.env` with your MongoDB connection (`MONGODB_URI`, e.g. `mongodb://localhost:27017` or MongoDB Atlas SRV string) and `JWT_SECRET`. Set `REDIS_ENABLED=false` for local single-node development unless running Redis (`docker compose -f docker-compose.redis.yml up -d`).

### Frontend (`frontend/.env`)
```powershell
Copy-Item frontend\.env.example frontend\.env
```
Defaults point cleanly to `VITE_API_BASE_URL=http://localhost:8080/api/v1` and `VITE_WS_URL=ws://localhost:8080/ws`.

> Never commit `.env` files or place server credentials in `frontend/.env` (`VITE_*` variables are bundled into client JavaScript).

---

## 3. Running Backend & Frontend Locally

### Start Backend (Spring Boot)
```powershell
Set-Location backend
# On Windows if multiple JDKs are installed:
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21.0.12'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\mvnw.cmd spring-boot:run
```
Backend listens on `http://localhost:8080`.

### Start Frontend (Vite Dev Server)
```powershell
Set-Location frontend
npm install
npm run dev
```
Frontend listens on `http://localhost:5173`.

### Pull Code Execution Images (Optional, Required to Run Code)
```powershell
docker pull eclipse-temurin:21-jdk-alpine
docker pull python:3.12-alpine
docker pull gcc:14-bookworm
docker pull node:22-alpine
```

---

## 4. Running Tests

### Backend Tests
```powershell
Set-Location backend
.\mvnw.cmd clean test
```
*Note: `Phase19PerformanceBenchmarkTest` & `Phase19RedisAndEnduranceTest` execute automatically inside `mvnw test` (embedded Redis + local MongoDB `sync_engine_test`); `DockerLiveExecutionSmokeTest` and `RedisCloudLiveConnectivityTest` require explicit opt-in environment variables.*

### Frontend Lint, Tests & Production Build
```powershell
Set-Location frontend
npm run lint
npm test
npm run build
```

---

## 5. Common Troubleshooting

- **Java compilation fails with wrong JDK:** Ensure `JAVA_HOME` points to **JDK 21** before invoking `.\mvnw.cmd`.
- **`Code Execution Unavailable` in toolbar:** Start Docker Desktop / Docker daemon and verify the 4 language images exist via `docker images`; refresh capabilities in the Execution Console.
- **`Single-node sync` banner in editor:** Displayed intentionally when `REDIS_ENABLED=false` or Redis is temporarily unreachable; real-time WebSocket editing and MongoDB saves remain operational on that backend node.
- **`VITE_*` CORS/CSRF 403 on login/refresh:** Ensure `FRONTEND_ORIGIN` in `backend/.env` matches the exact origin serving the frontend (`http://localhost:5173` for Vite dev, `http://localhost` for Docker Nginx proxy).
