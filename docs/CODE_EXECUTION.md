# Sync Engine — Phase 16 Code Execution Engine

## Architecture Overview

Sync Engine's Code Execution Engine enables authenticated workspace members to compile and run code directly from the collaborative Monaco Editor inside ephemeral, isolated Docker containers without mutating collaborative CRDT state or generating spurious revision history entries.

Execution lifecycle:

1. Frontend reads live document content from the active CRDT document session and user-entered `stdin`.
2. `POST /api/v1/executions` validates JWT identity, workspace membership, document ownership, language support, byte size limits, per-user concurrency/rate quotas, and live Docker sandbox availability.
3. Backend writes the submitted source snapshot into an isolated per-execution temporary host folder (`exec-<executionId>`), schedules execution asynchronously on a bounded `ThreadPoolExecutor`, and executes inside hardened ephemeral containers via `DockerSandboxExecutor`.
4. Frontend polls `GET /api/v1/executions/{executionId}` until terminal state (`COMPLETED`, `COMPILATION_ERROR`, `RUNTIME_ERROR`, `TIMEOUT`, `CANCELLED`, or `FAILED`).
5. User can cancel active executions (`POST /api/v1/executions/{executionId}/cancel`); only the execution owner can view or cancel a job.

## Supported Programming Languages

Capabilities are queried dynamically via `GET /api/v1/executions/capabilities`. Languages are only marked executable after:

1. Docker daemon connectivity succeeds (`docker info`).
2. Each configured container image is inspected and verified locally (`docker image inspect`).
3. A harmless hardened smoke container runs cleanly under non-root UID (`65534`), `--read-only` rootfs, dropped capabilities (`--cap-drop=ALL`, `NoNewPrivs`), and `--network none`.

If any check fails, readiness returns `sandboxAvailable: false` and `POST /api/v1/executions` rejects requests safely (`503`).

| Language ID | Compiler / Runtime | Container Image (Default) | Compiles | Stdin | Memory Limit |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `java` | `javac` + `java` (Java 21) | `eclipse-temurin:21-jdk-alpine` | Yes | Yes | `256 MB` |
| `python` | `python3 -I -u` | `python:3.12-alpine` | No | Yes | `128 MB` |
| `cpp` | `g++ -std=c++17 -O2` | `gcc:14-bookworm` | Yes | Yes | `256 MB` |
| `javascript` | `node` | `node:22-alpine` | No | Yes | `128 MB` |

## Docker Prerequisites

Install and start Docker Desktop (Windows/macOS) or Docker Engine (Linux), then pull the language container images:

```powershell
docker pull eclipse-temurin:21-jdk-alpine
docker pull python:3.12-alpine
docker pull gcc:14-bookworm
docker pull node:22-alpine
```

Verify Docker daemon connectivity:

```powershell
docker info
```

> **Fail-Closed Guarantee:** Sync Engine **never** falls back to executing untrusted user code directly on the host OS or inside the Spring Boot JVM. If Docker is stopped or an image is missing, `POST /api/v1/executions` fails cleanly with HTTP `503 Service Unavailable`.

## Sandbox Security Controls

Every container launched by `DockerSandboxExecutor` enforces:

- **Non-root UID/GID:** `--user 65534:65534`
- **Network disabled:** `--network none`
- **Read-only root filesystem:** `--read-only` with bounded `--tmpfs /tmp:rw,noexec,nosuid,size=32m`
- **Capability & privilege drop:** `--cap-drop=ALL`, `--security-opt=no-new-privileges:true`, never `--privileged`
- **Zero host secrets or socket:** No Docker socket mounted; only `-e HOME=/tmp` and `-e LANG=C.UTF-8`
- **Resource & fork-bomb caps:** `--cpus=1.0`, `--memory=<limit>m`, `--memory-swap=<limit>m`, `--pids-limit=32`
- **Output ceiling & timeout:** Combined stdout/stderr bounded at `1 MB`; timeout triggers `docker rm -f <container>`
- **Ephemeral filesystem cleanup:** `-v <isolatedExecDir>:/work:ro` (writable only during compilation), temp directory deleted in `finally`, and active containers force-killed on server shutdown (`@PreDestroy`).

## Configurable Environment Variables

See `backend/.env.example` (never commit real database/Redis/JWT secrets):

- `EXECUTION_ENABLED` (default `true`)
- `EXECUTION_DOCKER_BINARY` (default `docker`)
- `EXECUTION_TIMEOUT_MS` (default `5000`)
- `EXECUTION_COMPILE_TIMEOUT_MS` (default `10000`)
- `EXECUTION_MAX_SOURCE_BYTES` (default `102400` / 100 KB)
- `EXECUTION_MAX_STDIN_BYTES` (default `32768` / 32 KB)
- `EXECUTION_MAX_OUTPUT_BYTES` (default `1048576` / 1 MB)
- `EXECUTION_CPUS` (default `1.0`)
- `EXECUTION_PIDS_LIMIT` (default `32`)
- `EXECUTION_MAX_CONCURRENT`, `EXECUTION_MAX_QUEUED`, `EXECUTION_MAX_PENDING_PER_USER`, `EXECUTION_MAX_SUBMISSIONS_PER_WINDOW`
- `EXECUTION_JAVA_IMAGE`, `EXECUTION_PYTHON_IMAGE`, `EXECUTION_CPP_IMAGE`, `EXECUTION_JAVASCRIPT_IMAGE`

## Starting Backend & Frontend (Windows PowerShell)

```powershell
# Terminal 1 — Backend
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21.0.12'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
cd "C:\Users\SANDEEP PAL\OneDrive\Desktop\Full Stack Projects\Sync Engine\backend"
.\mvnw.cmd spring-boot:run

# Terminal 2 — Frontend
cd "C:\Users\SANDEEP PAL\OneDrive\Desktop\Full Stack Projects\Sync Engine\frontend"
npm run dev
```

## Common Execution Errors

- `503 Service Unavailable`: Docker daemon is not running or the language image has not been pulled locally.
- `400 Bad Request`: Empty source code, unsupported language, or source/stdin exceeds size limits.
- `403 Forbidden`: User is not a member of the workspace or attempted to view/cancel another user's execution ID.
- `429 Too Many Requests`: User pending job quota or rate limit exceeded, or execution queue is full.
- `COMPILATION_ERROR` / `RUNTIME_ERROR` / `TIMEOUT`: Displayed cleanly inside the editor's **Errors** console tab with compiler stderr, runtime stacktrace, exit code, and timing metadata.
