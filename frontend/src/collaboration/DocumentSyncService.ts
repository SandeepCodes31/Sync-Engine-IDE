import type { CrdtOperation } from '../crdt'
import type {
  DocumentOperationAckPayload,
  DocumentOperationBatchAckPayload,
  DocumentOperationBatchPayload,
  DocumentOperationPayload,
  DocumentSyncResponsePayload,
  WebSocketClient,
  WsEnvelope,
  WsErrorPayload,
} from '../websocket'

export interface DocumentSyncProtocolCallbacks {
  onSyncResponse: (payload: DocumentSyncResponsePayload) => void
  onRemoteOperation: (payload: DocumentOperationPayload) => void
  onRemoteOperationBatch?: (payload: DocumentOperationBatchPayload) => void
  onOperationAck: (payload: DocumentOperationAckPayload) => void
  onOperationBatchAck?: (payload: DocumentOperationBatchAckPayload) => void
  onDocumentError: (roomId: string | null, error: WsErrorPayload) => void
}

/**
 * Translates Phase 10 collaborative document requests/responses over the
 * Phase 9 {@link WebSocketClient} STOMP protocol without coupling to Monaco or React.
 */
export class DocumentSyncService {
  private readonly wsClient: WebSocketClient
  private readonly unsubscribers: Array<() => void> = []

  constructor(wsClient: WebSocketClient, callbacks: DocumentSyncProtocolCallbacks) {
    this.wsClient = wsClient

    this.unsubscribers.push(
      wsClient.subscribeMessageType('DOCUMENT_SYNC_RESPONSE', (env: WsEnvelope) => {
        callbacks.onSyncResponse(env.payload as unknown as DocumentSyncResponsePayload)
      }),
      wsClient.subscribeMessageType('DOCUMENT_OPERATION', (env: WsEnvelope) => {
        callbacks.onRemoteOperation(env.payload as unknown as DocumentOperationPayload)
      }),
      wsClient.subscribeMessageType('DOCUMENT_OPERATION_BATCH', (env: WsEnvelope) => {
        callbacks.onRemoteOperationBatch?.(env.payload as unknown as DocumentOperationBatchPayload)
      }),
      wsClient.subscribeMessageType('DOCUMENT_OPERATION_ACK', (env: WsEnvelope) => {
        callbacks.onOperationAck(env.payload as unknown as DocumentOperationAckPayload)
      }),
      wsClient.subscribeMessageType('DOCUMENT_OPERATION_BATCH_ACK', (env: WsEnvelope) => {
        callbacks.onOperationBatchAck?.(env.payload as unknown as DocumentOperationBatchAckPayload)
      }),
      wsClient.subscribeMessageType('ROOM_ERROR', (env: WsEnvelope) => {
        callbacks.onDocumentError(env.roomId, env.payload as unknown as WsErrorPayload)
      }),
      wsClient.subscribeMessageType('CONNECTION_ERROR', (env: WsEnvelope) => {
        callbacks.onDocumentError(env.roomId, env.payload as unknown as WsErrorPayload)
      }),
    )
  }

  public requestSync(
    workspaceId: string,
    fileId: string,
    replicaId: string,
    versionVector: Record<string, number>,
  ): boolean {
    return this.wsClient.sendEnvelope('DOCUMENT_SYNC_REQUEST', workspaceId, {
      documentId: fileId,
      replicaId,
      versionVector,
    })
  }

  public leaveDocument(workspaceId: string, fileId: string): boolean {
    return this.wsClient.sendEnvelope('DOCUMENT_LEAVE', workspaceId, {
      documentId: fileId,
    })
  }

  public sendOperation(workspaceId: string, fileId: string, operation: CrdtOperation): boolean {
    return this.wsClient.sendEnvelope('DOCUMENT_OPERATION', workspaceId, {
      documentId: fileId,
      operationId: operation.operationId,
      operationType: operation.type,
      operation,
    })
  }

  public sendOperationBatch(
    workspaceId: string,
    fileId: string,
    operations: readonly CrdtOperation[],
  ): boolean {
    if (operations.length === 0) {
      return true
    }
    if (operations.length === 1) {
      return this.sendOperation(workspaceId, fileId, operations[0])
    }
    return this.wsClient.sendEnvelope('DOCUMENT_OPERATION_BATCH', workspaceId, {
      documentId: fileId,
      operations,
    })
  }

  public dispose(): void {
    while (this.unsubscribers.length > 0) {
      const unsubscribe = this.unsubscribers.pop()
      unsubscribe?.()
    }
  }
}
