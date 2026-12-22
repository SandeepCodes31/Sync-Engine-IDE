# Sync Engine — Application Demonstration Checklist (5–10 Minutes)

Verify before demo: Backend running (`http://localhost:8080` or Docker proxy `http://localhost`), Frontend running (`http://localhost:5173` or `http://localhost`), MongoDB reachable, and Docker Engine running (with `eclipse-temurin:21-jdk-alpine`, `python:3.12-alpine`, `gcc:14-bookworm`, `node:22-alpine` pulled for live code runs).

---

1. **Open the Application**
   - **Action:** Visit the application URL (`http://localhost:5173` or `http://localhost`).
   - **Expected:** Unauthenticated visitors redirect cleanly to `/login`.
   - **Concept:** Protected SPA routing and zero-leak in-memory auth gating.

2. **Register / Log In**
   - **Action:** Register two test accounts (or sign in using Session A in normal browser window and Session B in an Incognito window).
   - **Expected:** Validation feedback on bad input; successful login redirects to `/dashboard` displaying `@username`.
   - **Concept:** BCrypt password hashing, HMAC-SHA256 JWT access token + `HttpOnly` rotating refresh cookie.

3. **Explore Dashboard & Create Workspace**
   - **Action:** Click **Create workspace**, create a project (e.g., `Distributed Lab`), then navigate to **Workspace Details** and add Session B's email as `MEMBER`.
   - **Expected:** Workspace appears immediately with role badge (`OWNER`) and member count (`2 members`).
   - **Concept:** Server-enforced workspace RBAC (`OWNER`, `ADMIN`, `MEMBER`) and indexed MongoDB listing (`idx_ws_members_user_updated`).

4. **Join Collaborative Editor Room (Both Sessions)**
   - **Action:** Click **Open Collaborative Editor** in Session A, create `Main.java` and `script.py`, then open the same workspace & file in Session B.
   - **Expected:** Top bar displays `Connected` and `Synchronized`; right sidebar shows `Collaborators (2)` and `2 viewing`.
   - **Concept:** Authenticated STOMP `/ws` handshake, membership check, and presence registration.

5. **Simultaneous Real-Time Editing, Cursors & Selections**
   - **Action:** Type concurrently in `Main.java` across Session A and Session B, paste a block of code, and move/select lines.
   - **Expected:** Edits converge instantaneously with distinct colored remote cursor/selection markers and `Saved` status after durable MongoDB confirmation.
   - **Concept:** Custom RGA CRDT engine, 100-op wire batching, anchor-based remote cursors, and write-behind `RgaAsyncPersistenceCoordinator` ACKs.

6. **Offline Editing & Automatic Recovery (Optional Quick Check)**
   - **Action:** Toggle browser **Offline** in DevTools on Session B, type several lines, then go back **Online**.
   - **Expected:** Toolbar switches to `Offline` (edits saved locally in IndexedDB), then reconciles cleanly on reconnect without duplicates.
   - **Concept:** Scoped IndexedDB queue (`OfflinePersistenceCoordinator`) + idempotent `(documentId, operationId)` persistence.

7. **Collaborative Chat**
   - **Action:** Click **Chat** in the toolbar, send a text message from Session A, share a **Code Snippet** from Session B, reply to a message, and edit/soft-delete your own message.
   - **Expected:** Real-time `CHAT_MESSAGE_CREATED`, unread notification badge when panel is closed, persistent history on page refresh; editor file stays untouched.
   - **Concept:** Independent WebSocket + MongoDB chat pipeline decoupled from CRDT document state.

8. **Revision History & Restoration**
   - **Action:** Open **History**, create a manual checkpoint, make another edit, select two revisions to view the line-level diff, and click **Restore** on the earlier version.
   - **Expected:** Both Session A and Session B converge to the restored content, and a new `Restored` revision appears without erasing history.
   - **Concept:** Immutable MongoDB snapshots (`document_revisions`), Myers/line diffing, and CRDT-safe restoration.

9. **Four-Language Sandboxed Code Execution (Java, Python, Error & Timeout)**
   - **Action:** Open `Main.java`, select **Java**, provide custom input in **Input (`stdin`)**, and click **Run**. Repeat with `script.py` (**Python**), and test a syntax/infinite-loop snippet (`while True: pass`).
   - **Expected:** Live `Queued -> Compiling -> Running -> Completed` lifecycle displays `stdout` + execution ms; syntax error reports `Compilation error`; infinite loop triggers `Time limit exceeded (TIMEOUT)` cleanly without hanging the server.
   - **Concept:** Ephemeral non-root Docker sandbox containers (`--network none`, `--cap-drop=ALL`, `--read-only`, CPU/RAM/PID/timeout limits) scrubbed of host secrets.

10. **Explain Infrastructure & Monitoring**
    - **Action:** Briefly summarize `GET /api/v1/system/distributed-status`, `GET /api/v1/system/sync-metrics`, `/actuator/health/readiness`, and `MONITORING.md` / `docker-compose.prod.yml`.
    - **Expected:** Clear story connecting Redis Pub/Sub (cross-instance routing + presence), MongoDB Atlas (durable truth), Prometheus/Grafana dashboards, and multi-stage Docker deployment.
