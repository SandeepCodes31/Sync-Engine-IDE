# Sync Engine — Real-Time Collaborative Editing Architecture (Phase 10)

## 1. Overview & Connected Pipeline

Phase 10 wires Sync Engine's **Phase 8 Custom RGA CRDT Engine** onto the **Phase 9 STOMP WebSocket Communication Protocol** and integrates it directly with the **Monaco Code Editor** (`WorkspaceEditorPage` + `MonacoEditorPanel`). Multiple authenticated users inside the same workspace room can open shared files, edit concurrently, exchange CRDT operations (`INSERT` / `DELETE`), and converge to identical visible text without overwriting one another's changes.

```text
Monaco Editor (ITextModel)
        |
        v  (local edits / incremental applyEdits under echo guard)
MonacoCollaborationAdapter  -->  MonacoCrdtAdapter (Phase 8)
        |
        v
CollaborativeClientDocumentSession (RGA + OperationTracker)
        |
        v
DocumentSyncService  <-->  WebSocketClient (/app/ws & /user/queue/ws) (Phase 9)
        |
        v
WebSocketMessageRouter -> DocumentCollaborationHandler -> DocumentCollaborationManager
                                                               |
                                                               v
                                              CollaborativeDocumentSession (Server RGA)
```

---

## 2. Document Identity Strategy

Every collaborative document is uniquely keyed by `(workspaceId, fileId)`:

- **`DocumentKey` (`workspaceId + ":" + fileId`)**: Both `workspaceId` and `fileId` are validated 24-character hex MongoDB `ObjectId` strings (`DocumentKey.java`).
- **Why not filenames or paths:** Multiple workspaces can share paths such as `/src/Main.java`, and renaming a file updates its `name`/`path` without mutating `fileId`. Using immutable IDs keeps open collaborative sessions stable across renames and isolates unrelated workspaces/files.

---

## 3. Initial Document Synchronization & Late-Joining Clients

1. User connects via authenticated STOMP `/ws` (JWT Bearer header) and joins the workspace room (`JOIN_ROOM`).
2. Opening a file tab calls `WorkspaceFile` REST fetch + sends `DOCUMENT_SYNC_REQUEST` (`documentId: fileId`, `replicaId`, `versionVector`).
3. Backend `DocumentCollaborationManager.subscribeAndSync(...)`:
   - Verifies active room membership via `RoomManager`.
   - Verifies the file exists inside `workspaceId` and is a `FILE` (not a `FOLDER`).
   - Lazily initializes `CollaborativeDocumentSession` from `WorkspaceFile.getContent()` if not yet active in memory, generating deterministic RGA elements (`server-${fileId}`).
   - Binds the client's `replicaId` cleanly to its `connectionId` and returns `DOCUMENT_SYNC_RESPONSE` containing the serialized RGA JSON snapshot (`elements` + tombstones + `versionVector` + `serverSequence` + `fileRevision`).
4. On initial join or **late join**, `CollaborativeClientDocumentSession.reconcileServerSnapshot(...)` reconstructs the full RGA element sequence (including tombstones), advances the client's Lamport clock floor strictly beyond the snapshot's highest counter, and syncs Monaco cleanly.

---

## 4. Local Edit & Remote Update Processing

### Local Edit Capture
- `MonacoCrdtAdapter` subscribes to `model.onDidChangeContent(event)`.
- Changes are sorted descending by `rangeOffset` so multi-cursor/range replacements emit accurate `DELETE` and `INSERT` `CrdtOperation`s via Phase 8 `CrdtDocumentSession`.
- Operations are recorded in `OperationTracker` (`LOCAL_APPLIED` -> `SENT`) and dispatched over WebSocket as `DOCUMENT_OPERATION`.

### Remote Update Application & Feedback-Loop Prevention
- When `DOCUMENT_OPERATION` arrives for `fileId`, `CollaborationManager` applies the operation to `CollaborativeClientDocumentSession.applyRemoteOperation(...)`.
- Resulting `VisibleTextDelta[]` updates are applied incrementally to Monaco via `model.applyEdits(...)` inside an explicit `isApplyingRemote = true` try/finally guard (`MonacoCrdtAdapter.runSuppressedRemoteEdit`), preventing infinite echo loops while preserving local cursors and selections.

---

## 5. Concurrent Editing, Out-of-Order & Duplicate Handling

- **Concurrent Edits:** Same-position inserts are ordered deterministically by RGA `(counter, replicaId)` precedence; delete-vs-insert concurrency anchors safely using retained tombstones.
- **Duplicates:** Backend `OperationProcessor` detects repeated `operationId`s idempotently, replies `DOCUMENT_OPERATION_ACK(status: "DUPLICATE_IGNORED")` to the sender, and suppresses re-broadcasting.
- **Out-of-Order Operations:** `OperationProcessor.processWithAppliedOperations(...)` buffers missing causal dependencies in a bounded pending map and returns all newly cascaded operations cleanly when prerequisites arrive so peers stay consistent.

---

## 6. Operation Acknowledgements Semantics

`OperationTracker` distinguishes explicit delivery states:

1. `LOCAL_APPLIED` — Applied immediately to local RGA state.
2. `SENT` — Dispatched on STOMP `/app/ws`.
3. `ACCEPTED_AND_ROUTED` — Backend validated access, applied the operation in-memory, and routed it to active peer connections (`serverSequence` returned). **Note:** In Phase 10, this acknowledges in-memory server acceptance, *not* durable CRDT operation log persistence (scheduled for Phase 13).
4. `DUPLICATE_IGNORED` / `PENDING_DEPENDENCY` / `FAILED`.

---

## 7. File Switching, Closing & Reconnection Catch-Up

- Switching tabs updates `activeDocumentKey` and rebinds `MonacoCollaborationAdapter` exclusively to the selected file's `CollaborativeClientDocumentSession`. Incoming remote operations for background open tabs update their respective `DocumentSession` silently without modifying the active file's Monaco model.
- Closing a tab sends `DOCUMENT_LEAVE` and disposes the Monaco adapter binding cleanly.
- On temporary disconnect, `CollaborationManager` detects Phase 9 `RECONNECTING` -> `CONNECTED` transitions, rejoins the workspace room, re-requests `DOCUMENT_SYNC_REQUEST` for all open documents, reconciles missed server elements/deltas incrementally, and retries any unacknowledged local operations still pending in `OperationTracker`.

---

## 8. File Saving & Security

- Saving (`Save` button / `Ctrl+S` / debounced auto-save after `pendingAckCount === 0`) writes the converged RGA visible text to `WorkspaceFile` via `PUT /api/v1/workspaces/{workspaceId}/files/{fileId}/save`.
- Backend enforces: JWT handshake auth, room membership (`RoomManager`), per-file workspace ownership, non-folder validation, and server-bound `replicaId` checking (`REPLICA_IDENTITY_MISMATCH` prevents one client from injecting forged `ElementId` streams under another peer's replica ID).

---

## 9. Known Limitations & Deferred Scope

- **In-memory CRDT state only:** Collaborative RGA operation history lives in JVM memory until Phase 13 adds durable MongoDB snapshot + op-log persistence.
- **No full offline queue:** Operations generated while completely offline are retained in memory within an open tab session, not persisted to IndexedDB across page reloads (Phase 14).
- **Cursor/Selection Mapping Limitations (Phase 11):** Local cursors are preserved during incremental `applyEdits`; remote collaborator cursor/selection coordinates and presence indicators are deferred to Phase 11.
- **Single-instance scaling:** Redis Pub/Sub multi-node operation fan-out is deferred to Phase 12.
