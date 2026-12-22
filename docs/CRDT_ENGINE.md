# Sync Engine — Custom RGA CRDT Engine Architecture (Phase 8)

## 1. Overview of the CRDT Engine

Sync Engine's custom CRDT engine implements a deterministic, operation-based **Replicated Growable Array (RGA)** sequence CRDT in both **Java** (`com.syncengine.crdt.*`) and **TypeScript** (`frontend/src/crdt/*`). It enables multiple collaborative replicas to concurrently insert and delete text characters at arbitrary positions without centralized locks or last-write-wins overwrites, guaranteeing **Strong Eventual Consistency (SEC)**: any two replicas that have received the same set of causally valid operations reconstruct the exact same document text and internal element order regardless of message delivery order or duplicate deliveries.

---

## 2. Why CRDTs Are Used Instead of Last-Write-Wins

- **Last-Write-Wins (LWW):** Replaces whole-document text or overwrites conflicting offsets based on wall-clock timestamps. Concurrent edits by two developers at different lines silently drop one developer's changes, and clock skew produces non-deterministic overrides.
- **CRDTs (Conflict-Free Replicated Data Types):** Model edits as commutative/associative mathematical operations anchored to immutable unique element identifiers rather than mutable array indices. Every concurrent edit is preserved and merged deterministically without human merge prompts or lost keystrokes.

---

## 3. Why RGA Was Chosen

We selected **RGA (Replicated Growable Array)** over alternatives (such as LSEQ/Logoot fractional indexing or WOOT):

- **Non-interleaving sequential bursts:** Characters typed sequentially by one replica form a linked chain of predecessors (`c1 <- c2 <- c3`), keeping concurrent word/statement insertions contiguous rather than character-interleaved across replicas.
- **Bounded, predictable identifier growth:** Unlike fractional/path-tree identifiers (Logoot/LSEQ) that grow unboundedly in bit length when repeatedly inserting between the same two elements, an RGA `ElementId` stays fixed at `(counter, replicaId)`.
- **Explicit causal ordering:** Each `INSERT` explicitly anchors after a predecessor `ElementId` (or `HEAD`), making out-of-order dependency buffering straightforward and deterministic.
- **Seamless Java & TypeScript parity:** Identical data model (`counter`, UTF-16 lexicographic `replicaId` tie-breaker, single UTF-16 code-unit values aligned with Monaco offsets) guarantees identical results across backend and frontend implementations.

---

## 4. Core Data Structures

### Backend (`backend/src/main/java/com/syncengine/crdt/`)

| Component | Class / Record | Responsibility |
|---|---|---|
| Unique Identifier | `model.ElementId` | Immutable `(long counter, String replicaId)` total-order key |
| Element / Tombstone | `model.CrdtElement` | `(ElementId id, ElementId predecessorId, String value, boolean deleted)` |
| Operation Schema | `model.CrdtOperation`, `CrdtOperationType` | Immutable `INSERT` and `DELETE` operation descriptors |
| Ordered Sequence | `document.CrdtDocument` | Doubly-linked node list (`head`/`tail` sentinels) + `HashMap<ElementId, Node>` index |
| Logical Clock & Vector | `replica.ReplicaManager` | Lamport `localCounter`, applied op deduplication set, per-replica version vector |
| Execution Pipeline | `processor.OperationProcessor` | Input validation, deduplication, dependency buffering, cascading resolution |
| JSON Serialization | `serializer.DocumentSerializer`, `SerializedCrdtDocument` | Exports/imports document state + tombstones + clocks using Jackson JSON |
| Engine Facade | `service.CustomCrdtEngineService`, `CrdtDocumentSession` | Thread-safe per-document API managing isolated document sessions |

### Frontend (`frontend/src/crdt/`)

| Component | Module | Responsibility |
|---|---|---|
| Shared Types | `types/crdt.ts` | TypeScript interfaces matching Java JSON wire schema |
| Ordered Sequence | `core/RgaDocument.ts` | Doubly-linked RGA structure + UTF-16 `compareElementIds` parity |
| Logical Clock & Vector | `core/ReplicaManager.ts` | Lamport clock allocation, applied op set, version vector |
| Execution Pipeline | `core/OperationProcessor.ts` | Validation, duplicate filtering, dependency queue, visible text delta emission |
| JSON Serialization | `serializer/DocumentSerializer.ts` | `exportDocumentJson` / `importDocumentJson` (`schemaVersion: 1`) |
| Engine Facade | `services/CrdtEngineService.ts` | `CrdtDocumentSession` and multi-document `CrdtEngineService` |
| Editor Integration | `adapters/MonacoCrdtAdapter.ts` | Translates Monaco `onDidChangeContent` edits and applies incremental remote deltas |

---

## 5. Unique Identifier Format & Deterministic Ordering Rules

Every inserted element receives an `ElementId`:

```
ElementId = (counter: int64 > 0, replicaId: string <= 128 chars)
```

1. **Uniqueness:** Guaranteed by monotonically incrementing `localCounter` per `replicaId`. No two operations from the same replica share a `counter`, and distinct replicas have distinct `replicaId` values.
2. **Lamport Clock Rule:** On local insert after `predecessorId` (or `HEAD` counter `0`), the new counter is:
   `counter = max(localCounter, predecessorCounter) + 1`.
   On receiving any remote operation with clock `c`, `localCounter = max(localCounter, c)`.
3. **Total Order (`compareTo`):**
   - Primary key: `counter` ascending (`a.counter < b.counter => a < b`).
   - Tie-breaker: UTF-16 code unit lexicographical comparison of `replicaId` (`a.replicaId < b.replicaId => a < b`).

---

## 6. Insertion Algorithm & Conflict Resolution Rule

Given `INSERT(elementId, predecessorId, content)`:

1. Locate `anchor`: the sentinel `head` if `predecessorId == null`, otherwise `indexById.get(predecessorId)`.
2. Begin scanning at `scan = anchor.next`.
3. While `scan != tail` and `compareElementIds(scan.id, elementId) > 0`:
   - Advance `scan = scan.next`.
4. Splice the new node immediately before `scan` and index `indexById.put(elementId, node)`.

**Conflict resolution guarantee:** When two replicas concurrently insert immediately after the same `predecessorId`:
- Both siblings share the same anchor.
- Because `scan.id > elementId` skips higher-ID concurrent siblings **and all of their causal descendants** (whose Lamport counters strictly exceed their parent's counter), the sibling with the **greater `ElementId`** lands cleanly to the left, while sequential bursts under each sibling remain intact and non-interleaved.

---

## 7. Deletion Algorithm & Tombstone Behavior

RGA deletions use **tombstones** rather than physical node eviction:

1. Local delete converts visible character range `[visibleIndex, visibleIndex + length)` into an ordered list of visible `ElementId` targets via `findVisibleElementIds`.
2. Each target emits `DELETE(operationId, documentId, clockId, targetElementId)`.
3. Applying `DELETE` marks `node.deleted = true` and decrements `visibleLength` (only on transition from `false -> true`).
4. **Why tombstones stay:** A concurrent replica might concurrently insert a character with `predecessorId = targetElementId`, or a delete might arrive out-of-order relative to an anchored insert. Keeping the tombstone preserves the structural anchor so late/concurrent inserts still land at the exact right position.
5. Re-deleting an already tombstoned element is a safe idempotent no-op.

---

## 8. Out-of-Order & Missing Dependency Handling

- When `INSERT` arrives before its `predecessorId` exists locally, or `DELETE` arrives before its `targetElementId` exists locally, `OperationProcessor` returns `PENDING_DEPENDENCY` and stores the operation in a bounded `pendingOperations` map (`MAX_PENDING_OPERATIONS = 10,000`).
- Every time an `INSERT` succeeds, `OperationProcessor.drainPendingOperations()` iteratively scans `pendingOperations` until no further operations become causally ready, emitting ordered `VisibleTextDelta` entries and reporting `cascadedPendingApplied`.

---

## 9. Duplicate Operation Handling

- `ReplicaManager` records every applied `operationId` (`${replicaId}:${counter}`).
- Re-submitting an already-applied `operationId` returns `DUPLICATE_IGNORED` immediately without mutating `CrdtDocument`, `visibleLength`, or `localCounter`.
- Re-submitting an already-buffered pending `operationId` returns `PENDING_DEPENDENCY` without creating duplicate queue entries.

---

## 10. Serialization & Restoration Format

`DocumentSerializer` serializes a document into JSON (`schemaVersion = 1`):

```json
{
  "schemaVersion": 1,
  "documentId": "file-123",
  "replicaId": "replica-a",
  "localCounter": 12,
  "versionVector": { "replica-a": 12, "replica-b": 9 },
  "appliedOperationIds": ["replica-a:1", "..."],
  "elements": [
    {
      "id": { "counter": 1, "replicaId": "replica-a" },
      "predecessorId": null,
      "value": "c",
      "deleted": false
    }
  ],
  "pendingOperations": []
}
```

- `elements` are serialized in exact sequence order (`head.next .. tail.prev`), preserving all `ElementId`, `predecessorId`, `value`, and `deleted` tombstone fields.
- On import (`importJson` / `importDocumentJson`), structure integrity (`validateRestoredStructure`) verifies zero duplicate IDs and valid predecessor references, restores `ReplicaManager` counters/version vector/applied log, and re-runs any pending operations so the restored replica can resume live collaboration immediately.

---

## 11. Time & Space Complexity Considerations

Let $N$ be total stored elements (visible + tombstones), $V$ visible characters, and $C$ concurrent siblings sharing the same predecessor:

- **Remote `INSERT` (`insertElement`):** $O(1)$ predecessor hash lookup + $O(C)$ sibling walk + $O(1)$ doubly-linked splice. Zero array shifting.
- **Remote `DELETE` (`tombstoneElement`):** $O(1)$ target lookup and flag flip.
- **Index-based local lookup (`findPredecessorIdAtVisibleIndex` / `findVisibleElementIds`):** $O(N)$ sequential walk from sentinel `head` (sub-millisecond for typical source files up to tens of thousands of elements).
- **`getVisibleText()`:** $O(N)$ single linear pass.
- **Memory footprint:** $O(N)$ nodes retained in doubly-linked structure + `HashMap` index + $O(|ops|)$ applied operation ID log (bounded pending queue `<= 10,000`).

---

## 12. Tombstone & Log Compaction Notes (Future Phases)

During Phase 8, tombstones and `appliedOperationIds` are retained indefinitely for safety under arbitrary delayed or late-joining peers. In **Phase 13 / Phase 15** (persistence & snapshot compaction), safe garbage collection can compact tombstones once all registered replicas report version vectors exceeding the tombstone causal frontier (causal stability) and compact `appliedOperationIds` into contiguous version-vector intervals `(replicaId -> maxContiguousCounter)`.

---

## 13. Frontend Monaco Integration Design (`MonacoCrdtAdapter`)

- `MonacoCrdtAdapter` wraps `CrdtDocumentSession` and any Monaco-compatible `ITextModel` (`MonacoTextModelLike`).
- **Local edits (`handleLocalModelChange`):** Sorts `event.changes` descending by `rangeOffset` so multi-cursor/range replacements translate accurately to `session.delete(rangeOffset, rangeLength)` followed by `session.insert(rangeOffset, text)`.
- **Remote edits (`applyRemoteOperation`):** Applies remote operations through `OperationProcessor`, converts emitted `VisibleTextDelta` entries via `model.getPositionAt(...)`, and calls `model.applyEdits(...)` inside an `isApplyingRemote` re-entrancy guard (`try / finally`) so cursor positions stay intact and local listeners never echo remote mutations back as new operations.

---

## 14. Existing Phase 7 Yjs Coexistence & Migration Strategy

Phase 7 already integrated **Yjs** (`YjsDocumentManager`, `MonacoBinding`, `CrdtSyncController`, `CrdtSyncService`, `CrdtPersistenceService`) into the live STOMP WebSocket collaboration loop (`WorkspaceEditorPage.tsx`). In accordance with the rule not to introduce two competing sources of truth inside the live editor during Phase 8:

- **Active Runtime Transport (Unchanged):** Live multi-user editing continues using Phase 7's Yjs + STOMP + MongoDB BSON pipeline cleanly and without regression.
- **Custom RGA Engine Isolation:** Phase 8's custom RGA engine (`com.syncengine.crdt.*`, `frontend/src/crdt/*`, and `MonacoCrdtAdapter`) runs independently without hijacking `WorkspaceEditorPage` or replacing `CrdtSyncController`.
- **Safe Migration Path (Phase 9+):**
  1. **Phase 9 (Transport):** Introduce versioned STOMP CRDT message envelopes (`engine: "rga-v1" | "yjs-v1"`) on document channels and wire `MonacoCrdtAdapter.onLocalOperations` -> STOMP publish -> `CustomCrdtEngineService` / peer `applyRemoteOperations`.
  2. **Feature Flag / Dual-Mode Switch:** Route selected workspaces or feature-flagged sessions to `MonacoCrdtAdapter` while converting initial plain-text `WorkspaceFile.content` into initial RGA elements upon first document load.
  3. **Phase 13 (Persistence):** Persist `SerializedCrdtDocument` snapshots and batched RGA operation deltas into MongoDB alongside causal compaction before deprecating Yjs BSON storage.

---

## 15. Known Limits & Constraints

- **In-memory only in Phase 8:** No WebSocket broadcast, Redis pub/sub, or MongoDB collection persistence is attached to `CustomCrdtEngineService` yet.
- **No remote cursors/awareness:** Presence cursor ranges (`Phase 11`) are outside Phase 8 scope.
- **Applied-op set growth:** Long-running un-compacted sessions retain all applied `operationId` strings in memory until compacted in persistence phases.
- **Monotonic replica identity assumption:** Each client/tab must use a unique `replicaId` per document session; importing an identical snapshot onto a second active peer requires assigning a fresh `replicaId` before divergent editing (or distinct per-session IDs when initializing peers).
- **Index scan cost on huge files:** Linear index lookup (`O(N)`) is fast for normal source files; multi-megabyte documents (>100k elements) should adopt a chunked/fenwick or piece-tree visible-offset index in a later optimization pass.

---

## 16. How to Run Custom CRDT Tests

### Backend (JUnit 5 + Spring Boot Test)

```bash
cd backend
./mvnw test -Dtest=CustomRgaCrdtEngineTest,CrdtConvergencePropertyTest
# Or full backend test suite:
./mvnw test
```

### Frontend (Vitest + TypeScript + oxlint)

```bash
cd frontend
npm run lint
npm run test
npm run build
```
