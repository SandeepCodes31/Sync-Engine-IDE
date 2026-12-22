import { OperationProcessor } from '../core/OperationProcessor'
import { ReplicaManager } from '../core/ReplicaManager'
import { RgaDocument } from '../core/RgaDocument'
import { CrdtDocumentSession } from '../services/CrdtEngineService'
import type { SerializedCrdtDocument } from '../types/crdt'

export const CURRENT_SERIALIZED_CRDT_SCHEMA_VERSION = 1

export function toSerializedSnapshot(session: CrdtDocumentSession): SerializedCrdtDocument {
  return {
    schemaVersion: CURRENT_SERIALIZED_CRDT_SCHEMA_VERSION,
    documentId: session.document.documentId,
    replicaId: session.replicaManager.replicaId,
    localCounter: session.replicaManager.getLocalCounter(),
    versionVector: session.replicaManager.getVersionVectorSnapshot(),
    appliedOperationIds: session.replicaManager.getAppliedOperationIdsSnapshot(),
    elements: session.document.getElementsSnapshot(),
    pendingOperations: session.processor.getPendingOperationsSnapshot(),
  }
}

export function exportDocumentJson(session: CrdtDocumentSession): string {
  return JSON.stringify(toSerializedSnapshot(session))
}

export function importDocumentJson(serializedJson: string): CrdtDocumentSession {
  if (!serializedJson || serializedJson.trim().length === 0) {
    throw new Error('Serialized CRDT payload must not be blank')
  }

  let parsed: SerializedCrdtDocument
  try {
    parsed = JSON.parse(serializedJson) as SerializedCrdtDocument
  } catch {
    throw new Error('Invalid serialized CRDT document JSON')
  }

  if (!parsed || parsed.schemaVersion !== CURRENT_SERIALIZED_CRDT_SCHEMA_VERSION) {
    throw new Error(`Unsupported serialized CRDT schemaVersion: ${String(parsed?.schemaVersion)}`)
  }
  if (!parsed.documentId || parsed.documentId.trim().length === 0) {
    throw new Error('Serialized CRDT documentId must not be blank')
  }
  if (!parsed.replicaId || parsed.replicaId.trim().length === 0) {
    throw new Error('Serialized CRDT replicaId must not be blank')
  }

  const document = new RgaDocument(parsed.documentId)
  for (const element of parsed.elements ?? []) {
    document.appendSerializedElement(element)
  }
  document.validateRestoredStructure()

  const replicaManager = new ReplicaManager(
    parsed.documentId,
    parsed.replicaId,
    parsed.localCounter ?? 0,
    parsed.appliedOperationIds ?? [],
    parsed.versionVector ?? {},
  )
  const processor = new OperationProcessor(document, replicaManager)

  for (const pendingOp of parsed.pendingOperations ?? []) {
    processor.process(pendingOp)
  }

  return new CrdtDocumentSession(document, replicaManager, processor)
}
