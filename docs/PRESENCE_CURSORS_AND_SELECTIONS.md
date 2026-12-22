# Phase 11: Presence, Collaborative Cursors & Selections

## 1. Architecture Overview

Phase 11 layers real-time collaborator presence, CRDT-anchored remote cursors, and CRDT-anchored text selections directly on top of Sync Engine's existing **Phase 8 Custom RGA CRDT engine**, **Phase 9 STOMP `/ws` WebSocket protocol**, and **Phase 10 Collaborative Document pipeline**.

```text
+---------------------------------------------------------------------------------------------------+
| Frontend (React + TypeScript + Monaco Editor)                                                     |
|                                                                                                   |
|  WorkspaceEditorPage                                                                              |
|   ├── usePresence(workspaceId) -> PresenceManager                                                 |
|   │     ├── PRESENCE_JOIN / PRESENCE_LEAVE / PRESENCE_ACTIVITY (ACTIVE / IDLE, 60s timer)         |
|   │     └── DOCUMENT_VIEW_STARTED / DOCUMENT_VIEW_STOPPED -> CollaboratorPanel & EditorToolbar    |
|   └── useDocumentCollaboration(workspaceId) -> CollaborationManager                               |
|         └── bindMonacoModel(wsId, fileId, model, editor)                                          |
|               ├── MonacoCollaborationAdapter (Phase 8 RGA CRDT <-> Monaco)                        |
|               ├── CursorManager (45ms throttle) -> CursorAnchorMapper -> RgaDocument anchors      |
|               │     └── RemoteCursorRenderer (Monaco createDecorationsCollection + color CSS)     |
|               └── SelectionManager (45ms throttle) -> createSelectionAnchors -> RgaDocument       |
|                     └── RemoteSelectionRenderer (Monaco translucent selection highlight ranges)   |
+---------------------------------------------------------------------------------------------------+
                                       |  STOMP /app/ws  <-->  /user/queue/ws (WsEnvelope v1)
                                       v
+---------------------------------------------------------------------------------------------------+
| Backend (Java 21 + Spring Boot 4.2 + In-Memory Presence & Routing)                                |
|                                                                                                   |
|  WebSocketMessageRouter -> PresenceAndCursorHandler -> PresenceEventRouter                        |
|   ├── PresenceManager (RoomManager auth + connection-level & user-level aggregation + doc views)  |
|   ├── PresenceColorAssigner (deterministic FNV-1a 8-color high-contrast palette per userId)       |
|   ├── CursorService (viewer validation + 60/sec sliding rate limiter + active document cursors)   |
|   └── SelectionService (viewer validation + non-empty selection map + active document selections) |
|                                                                                                   |
|  Lifecycle Hooks (via ObjectProvider<PresenceEventRouter>):                                       |
|   ├── RoomMessageHandler (LEAVE_ROOM cleanup)                                                     |
|   ├── WebSocketLifecycleListener (disconnect cleanup)                                             |
|   └── WebSocketHeartbeatMonitor (heartbeat timeout cleanup)                                       |
+---------------------------------------------------------------------------------------------------+
```

## 2. Why CRDT Anchors Instead of Line/Column Offsets

Sending only `{ lineNumber, column }` fails under concurrent editing:
1. If User A places their cursor after index `5` (`"Hello|"`) and User B concurrently inserts `"Hey "` at index `0`, raw line/column `(1, 6)` points inside `"Hey H|ello"` instead of after `"Hello"`.
2. If User B sends an edit before a remote cursor update arrives, or vice versa, fixed coordinates drift out of sync across replicas.

Sync Engine encodes every cursor and selection endpoint as a **`CrdtAnchor`** bound to immutable Phase 8 RGA **`ElementId(counter, replicaId)`** nodes:
- `leftElementId`: `ElementId | null` (`null` represents `HEAD` / start of document).
- `rightElementId`: `ElementId | null` (`null` represents end of document).
- `bias`: `'AFTER_LEFT'` or `'BEFORE_RIGHT'`.

## 3. Anchor Creation & Resolution Rules (`RgaDocument`)

- **Cursors:** Created with `AFTER_LEFT` on the left neighbor element (`offset = visibleCount <= offset`). Concurrent insertions before that element push the element and its anchor right seamlessly.
- **Selections:**
  - **Forward selection (`start < end`):** `anchor` uses `BEFORE_RIGHT` at `start` (stays pinned to the start of the selected text when peers insert just before the selection) and `head` uses `AFTER_LEFT` at `end` (grows/shrinks cleanly when characters are appended inside or deleted from the selected range).
  - **Backward selection (`start > end`):** `anchor` uses `AFTER_LEFT` and `head` uses `BEFORE_RIGHT`, preserving anchor/head direction while normalized to a sorted Monaco range `{ startLineNumber, startColumn, endLineNumber, endColumn }` for rendering.
  - **Collapsed selection (`start === end`):** Marked `empty: true`; backend and peers remove active selection highlights.
- **Tombstoned Neighbors:** Because RGA keeps deleted elements as tombstones in sequence order, `resolveAnchorToOffset` scans past tombstoned nodes (`deleted === true`) to the nearest surviving boundary without throwing or resetting the cursor to `(1, 1)`.
- **Out-of-Order Element Arrival:** If `leftElementId` or `rightElementId` has not yet arrived locally (waiting on network operations), `resolveAnchorToOffset` returns `{ status: 'PENDING_ELEMENT' }`, and `CursorManager` / `SelectionManager` skip rendering that transient state until `refreshAfterDocumentMutation()` runs immediately after the CRDT operation arrives.

## 4. Three-Level Presence Model

| Scope | Tracked By | Multi-Tab Behavior |
| :--- | :--- | :--- |
| **Workspace / Room** | `PresenceManager.connectionsByRoom` | Deduplicated per `userId` (`connectionCount` tracks open tabs); user remains online until their last connection in the room disconnects or leaves. |
| **Document / File** | `PresenceManager.viewersByDocument` (`workspaceId:documentId`) | Tracks active file viewers separately per tab (`activeDocumentIds` aggregated in `CollaboratorPresenceView`). Cursor and selection updates are routed strictly to other connections viewing the same `documentId`. |
| **Activity Status** | `PresenceConnectionRecord.status` (`ACTIVE` / `IDLE`) | Frontend marks user `IDLE` after `60,000ms` without keyboard/pointer activity and switches back to `ACTIVE` (throttled `>= 5,000ms` between `ACTIVE` refreshes). User-level status aggregates `ACTIVE` if any open tab is active. |

## 5. WebSocket Protocol Additions (`protocolVersion = 1`)

### Client → Server (`/app/ws`)
- `PRESENCE_JOIN`: `{ roomId, activeDocumentId? }`
- `PRESENCE_LEAVE`: `{ roomId }`
- `PRESENCE_ACTIVITY`: `{ status: "ACTIVE" | "IDLE", activeDocumentId? }`
- `DOCUMENT_VIEW_STARTED`: `{ documentId }`
- `DOCUMENT_VIEW_STOPPED`: `{ documentId }`
- `CURSOR_UPDATE`: `{ documentId, anchor, lineNumber, column }`
- `SELECTION_UPDATE`: `{ documentId, anchor, head, empty }`

### Server → Client (`/user/queue/ws`)
- `PRESENCE_SNAPSHOT`: `{ workspaceId, collaborators }` (sent to joining connection only)
- `USER_JOINED`: `{ workspaceId, collaborator, collaborators }` (broadcast to existing room connections when user newly enters room)
- `USER_STATUS_CHANGED`: `{ workspaceId, collaborator, collaborators }` (broadcast on multi-tab count change, status toggle, or active document change)
- `USER_LEFT`: `{ workspaceId, userId, connectionId, userFullyOfflineInRoom, collaborators }`
- `DOCUMENT_VIEWERS_UPDATED`: `{ workspaceId, documentId, viewers }`
- `CURSOR_BROADCAST`: `{ workspaceId, documentId, connectionId, userId, displayName, cursorColor, anchor, lineNumber, column, active, updatedAt }` (also hydrated to late-joining document viewers)
- `SELECTION_BROADCAST`: `{ workspaceId, documentId, connectionId, userId, displayName, cursorColor, anchor, head, empty, active, updatedAt }`
- `PRESENCE_ERROR`: `{ code, message, relatedMessageId, timestamp, recoverable }`

## 6. Deterministic Color Assignment

`PresenceColorAssigner` computes an unsigned FNV-1a 32-bit hash over `userId` and selects from an 8-color accessible high-contrast dark-theme palette:
`#38BDF8` (Sky), `#34D399` (Emerald), `#FBBF24` (Amber), `#A78BFA` (Violet), `#FB7185` (Rose), `#2DD4BF` (Teal), `#FB923C` (Orange), `#818CF8` (Indigo).

All tabs and clients render the exact same badge and caret color for a given collaborator without race conditions. Note: with an 8-color palette, more than 8 simultaneous collaborators wrap modulo 8.

## 7. Frontend Rendering & Performance Safeguards

- **Leading + Trailing Throttle (`45ms`):** Both `CursorManager` and `SelectionManager` coalesce rapid arrow-key sweeps or mouse drags cleanly and suppress duplicate emissions when the serialized `CrdtAnchor` pair has not changed.
- **Monaco Official Decorations (`createDecorationsCollection`):** `RemoteCursorRenderer` and `RemoteSelectionRenderer` inject scoped CSS classes keyed by sanitized `connectionId` and validated `#RRGGBB` hex colors (avoiding raw HTML injection and direct internal Monaco DOM manipulation). Labels (`content: "<displayName>"`) are sanitized and escaped via character-code filtering.
- **Dynamic Live Session Access:** `CursorManager` and `SelectionManager` accept a `getDocument` callback pointing at the active `session.crdtSession.document` so cursor/selection resolution always reads the post-hydration RGA structure even if initial `DOCUMENT_SYNC_RESPONSE` replaces a pending pre-ACK session.
- **Cleanup:** Switching files, collapsing selections (`empty: true`), closing a tab (`unbindMonacoModel`), leaving a workspace, or receiving `USER_LEFT` / `DOCUMENT_VIEWERS_UPDATED` clears decorations cleanly with zero leaks.

## 8. Security & Rate-Limiting Guarantees

- Presence registration verifies room membership (`RoomManager.isConnectionInRoom`) and rejects unauthorized callers with `NOT_IN_ROOM` routed as `PRESENCE_ERROR`.
- Opening a document view validates workspace file existence and rejects folders cleanly.
- Publishing `CURSOR_UPDATE` or `SELECTION_UPDATE` requires both room presence (`NOT_IN_ROOM_PRESENCE`) and active viewer registration for that `documentId` (`NOT_VIEWING_DOCUMENT`).
- Identity (`userId`, `displayName`, `cursorColor`) is always derived server-side from the authenticated `WebSocketConnectionMetadata`, never trusted from client payloads. No emails or internal tokens are exposed in broadcasts.
- Per-connection cursor/selection burst limiter (`MAX_CURSOR_UPDATES_PER_SECOND = 60`) silently drops abusive sub-second bursts while `app.websocket.max-messages-per-window` (`600` per `10s`) accommodates smooth `30–60ms` cursor/selection streams alongside CRDT operations.

## 9. Testing & Verification

- **Frontend:**
  - `frontend/src/crdt/tests/CrdtAnchorMapper.test.ts` — CRDT anchor stability across concurrent prefix/suffix inserts, deletions, tombstones, delayed elements, and forward/backward/multi-line selections.
  - `frontend/src/collaboration/tests/PresenceCursorSelection.test.ts` — `PresenceManager` room/doc lifecycle, multi-tab updates, idle/active transitions, reconnect rejoin, `CursorManager` & `SelectionManager` 45ms throttling, duplicate suppression, CRDT mutation cursor/selection tracking, and `CollaborationManager.bindMonacoModel` disposal.
  - Full regression suite (`AuthFlow`, `WorkspaceFlow`, `EditorFlow`, `CollaborationFlow`, `WebSocketClient`, `RgaCrdtEngine`, `MonacoCrdtAdapter`, `YjsCrdtConvergence`).
- **Backend:**
  - `backend/src/test/java/com/syncengine/presence/PresenceManagerAndCursorUnitTest.java` — multi-tab aggregation, deterministic color assignment, file/folder validation, activity updates, cursor/selection validation, 60/s burst throttling, handler coverage.
  - `backend/src/test/java/com/syncengine/presence/PresenceCursorSelectionIntegrationTest.java` — full multi-client STOMP WebSocket tests verifying unauthorized rejection, snapshots, broadcasts, document isolation, late-joiner cursor hydration, multi-tab partial cleanup, idle status updates, and disconnect/reconnect recovery.

## 10. Known Limitations & Phase 12 Readiness

- Presence, active viewers, cursors, and selections are stored **in-memory** on a single backend instance. Multi-instance horizontal scaling requires cross-instance pub/sub fan-out (**Phase 12 — Redis Distributed Communication**).
- Presence and cursor coordinates are transient ephemeral state (not persisted to MongoDB).
- No UI toggle is currently included to follow/jump-to another collaborator's viewport automatically on click (can be added straightforwardly on top of `CollaboratorPanel` + `CursorManager.getRemoteCursorSnapshot()`).
