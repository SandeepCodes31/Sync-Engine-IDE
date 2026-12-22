export type {
  AnchorBias,
  CrdtAnchor,
  CrdtElement,
  CrdtOperation,
  CrdtOperationType,
  ElementId,
  OperationApplyResult,
  OperationStatus,
  ReplicaStateSnapshot,
  ResolvedAnchorResult,
  SerializedCrdtDocument,
  VisibleTextDelta,
} from './types/crdt'

export {
  compareElementIds,
  elementIdKey,
  MAX_REPLICA_ID_LENGTH,
  RgaDocument,
} from './core/RgaDocument'
export { ReplicaManager } from './core/ReplicaManager'
export {
  MAX_OPERATION_ID_LENGTH,
  MAX_PENDING_OPERATIONS,
  OperationProcessor,
} from './core/OperationProcessor'
export {
  CURRENT_SERIALIZED_CRDT_SCHEMA_VERSION,
  exportDocumentJson,
  importDocumentJson,
  toSerializedSnapshot,
} from './serializer/DocumentSerializer'
export { CrdtDocumentSession, CrdtEngineService } from './services/CrdtEngineService'
export { MonacoCrdtAdapter } from './adapters/MonacoCrdtAdapter'
export type {
  MonacoContentChangeLike,
  MonacoContentChangedEventLike,
  MonacoCrdtAdapterOptions,
  MonacoDisposableLike,
  MonacoPositionLike,
  MonacoRangeLike,
  MonacoTextModelLike,
} from './adapters/MonacoCrdtAdapter'
