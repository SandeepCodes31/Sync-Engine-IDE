# Phase 7 — CRDT Synchronization Engine Architecture (Yjs)

## Overview

Sync Engine Phase 7 replaces Phase 6's full-document snapshot broadcast (`last-accepted-revision-wins`) with a conflict-free replicated data type (**CRDT**) synchronization engine powered by **Yjs** on the client and a binary-safe **MongoDB + STOMP/WebSocket** persistence and relay pipeline on the Spring Boot backend.

## End-to-End Synchronization Flow

```text
Monaco Editor (model per file path)
    ↓
y-monaco (MonacoBinding: Y.Text <-> ITextModel, no cursor awareness in Phase 7)
    ↓
Y.Text('content') inside Y.Doc (one Y.Doc per open workspaceId:fileId)
    ↓
YjsDocumentManager (80ms update batching via Y.mergeUpdates, Base64 encoding, retry buffer)
    ↓
WorkspaceCollaborationClient (@stomp/stompjs over /ws, bounded exponential backoff)
    ↓
Spring WebSocket + STOMP (WebSocketConfig + StompAuthChannelInterceptor)
    ├── JwtService Bearer authentication (CONNECT)
    └── WorkspaceAuthorizationService membership enforcement (SUBSCRIBE & SEND)
    ↓
CrdtSyncController -> CrdtSyncService -> WorkspaceFileService.requireAuthorizedFile
    ↓
CrdtPersistenceService (MongoDB BSON BinData)
    ├── crdt_documents (sequence, snapshot version, initialized & materialized sequence)
    ├── crdt_updates   (idempotent append-only binary deltas, unique {documentId, updateId})
    └── crdt_snapshots (compacted full Yjs binary state + state vector)
    ↓
Persist-then-ack / relay over /topic/workspaces/{workspaceId}/docs/{fileId}
    ├── Target sender -> DOCUMENT_SYNC_COMPLETE (persisted: true) OR ERROR (persisted: false)
    └── Other participants -> DOCUMENT_UPDATE (Y.applyUpdate with origin='remote')
```

## Transport Decision

Phase 7 **reuses Phase 6's STOMP-over-WebSocket endpoint (`/ws`)** instead of introducing a separate raw WebSocket server so that:
1. Both workspace presence/file-tree events and CRDT synchronization share a single authenticated WebSocket connection, origin policy (`app.cors.allowed-origins`), and bounded reconnection loop.
2. STOMP's `StompAuthChannelInterceptor` enforces JWT authentication on `CONNECT` and workspace membership authorization on every `SUBSCRIBE` and `SEND` frame.
3. Yjs binary `Uint8Array` payloads (`Y.encodeStateAsUpdate`, `Y.encodeStateVector`) are Base64-encoded inside structured STOMP JSON messages on the wire (`<= 256 KB` per incremental update, `<= 2 MB` per snapshot) and decoded into native `byte[]` (MongoDB BSON `BinData`) before storage—avoiding unsafe UTF-8 plain-text conversion of binary CRDT structures.

## Document Identity & Lifecycle

- Every collaboratively edited file maps to a unique `documentId = "{workspaceId}:{fileId}"`.
- `YjsDocumentManager` maintains one `Y.Doc` (`Y.Text('content')`) per open `fileId`. Different workspaces and files never share CRDT state or STOMP channels.
- `MonacoEditorPanel` binds `MonacoBinding(ytext, model, new Set([editor]), null)` directly to the active model without passing controlled React `value`/`onChange` props, preserving undo boundaries and cursor relative positions across remote updates.
- Closing a tab or unmounting `WorkspaceEditorPage` unsubscribes `/topic/workspaces/{workspaceId}/docs/{fileId}` and calls `ydoc.destroy()`.

## Synchronization Protocol (`/topic/workspaces/{workspaceId}/docs/{fileId}`)

| Message Type | Direction | Purpose |
| :--- | :--- | :--- |
| `JOIN_DOCUMENT` (`/app/.../join`) | Client → Server | Sends `clientSessionId` + `Y.encodeStateVector(ydoc)` on open or reconnect. |
| `DOCUMENT_SYNC_RESPONSE` | Server → Joining Client | Delivers latest MongoDB snapshot (`snapshotBase64`), trailing `crdt_updates`, `latestSequence`, and single-owner `requiresSeedFromContent` (only for pre-Phase-7 uninitialized non-empty files). |
| `DOCUMENT_SYNC_REQUEST` | Server → Peers | Broadcasts joining peer's state vector so online peers immediately send missing diffs. |
| `DOCUMENT_UPDATE` (`/app/.../update`) | Client ↔ Server ↔ Peers | Sends batched binary Yjs update (`updateId`, `updatePayloadBase64`); persisted to MongoDB before broadcast. |
| `DOCUMENT_SYNC_COMPLETE` | Server → Sender | Confirms `persisted: true`, assigned `sequence`, `snapshotVersion`, and `snapshotRecommended` hint. |
| `CrdtSyncReplyRequest` (`/app/.../sync-response`) | Peer → Server → Joining Peer | Routes peer-computed `Y.encodeStateAsUpdate(peerDoc, targetStateVector)` diff cleanly. |
| `CrdtSnapshotSaveRequest` (`/app/.../snapshot`) | Client → Server | Persists compacted full Yjs state at `baseSequence` and safely deletes compacted updates `<= baseSequence`. |
| `ERROR` | Server → Sender | Emitted with `persisted: false` when persistence fails (`PERSISTENCE_FAILED` / `SNAPSHOT_FAILED`); client keeps updates in `pendingAckUpdates` for retry. |

## Persistence, Snapshots & Materialized Content

1. **Source of Truth:** `crdt_snapshots` + `crdt_updates` in MongoDB (`BSON BinData`).
2. **Idempotent Deduplication & Ordering:** `CrdtDocumentMetadata` allocates monotonic `sequence` numbers atomically via `MongoTemplate.findAndModify`. `crdt_updates` enforces a unique index on `{documentId, updateId}` so duplicate deliveries return idempotent `DOCUMENT_SYNC_COMPLETE` acks without corrupting state.
3. **Snapshot Compaction:** Once `uncompactedUpdateCount >= 25`, `DOCUMENT_SYNC_COMPLETE` sets `snapshotRecommended: true`. When persisted via `/snapshot`, `CrdtPersistenceService` records the snapshot version atomically (`latestSnapshotSequence < baseSequence`) and deletes only updates with `sequence <= baseSequence`, keeping concurrent updates (`> baseSequence`) intact.
4. **Materialized File Content (`PUT /files/{fileId}/materialize`):** Debounced (`1400 ms` after acknowledged updates) and `Ctrl/Cmd+S` manual saves materialize `ytext.toString()` into `WorkspaceFile.content` with a `crdtSequence >= materializedSequence` guard so stale plain-text writes never overwrite newer collaborative state.

## Reconnection & Recovery

- On disconnect, `YjsDocumentManager` retains open `Y.Doc` state and any unacknowledged updates inside `pendingAckUpdates` (displaying `Persistence pending` rather than `Saved`).
- `WorkspaceCollaborationClient` reconnects with bounded exponential backoff (`1s → 2s → 4s → 8s → 15s → 30s`, max 6 attempts).
- On reconnect, it re-authenticates via STOMP `CONNECT`, re-subscribes active document channels, sends `JOIN_DOCUMENT` with the client's current `stateVector`, replays missing updates from MongoDB/peers, and retransmits any `pendingAckUpdates`.

## Current Limitations (Phase 7)

- No remote collaborator cursor/selection positions (`MonacoBinding` initialized with `awareness = null`; presence shows connected workspace users only).
- Single-instance STOMP simple broker (`Redis Pub/Sub` multi-instance scaling deferred).
- Offline browser IndexedDB persistence across full browser reloads is deferred (`Y.Doc` survives transient network drops in-tab, while closed tabs recover from MongoDB on reopen).
- No line-by-line revision history timeline or code execution runner yet.
