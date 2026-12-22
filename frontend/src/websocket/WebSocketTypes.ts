import type { CrdtAnchor, CrdtOperation } from '../crdt'

export type ConnectionState =
  | 'DISCONNECTED'
  | 'CONNECTING'
  | 'CONNECTED'
  | 'RECONNECTING'
  | 'FAILED'

export type WsMessageType =
  | 'CONNECTED'
  | 'CONNECTION_ACK'
  | 'CONNECTION_ERROR'
  | 'DISCONNECTED'
  | 'JOIN_ROOM'
  | 'ROOM_JOINED'
  | 'LEAVE_ROOM'
  | 'ROOM_LEFT'
  | 'ROOM_ERROR'
  | 'CLIENT_MESSAGE'
  | 'SERVER_MESSAGE'
  | 'ROOM_BROADCAST'
  | 'MESSAGE_ACK'
  | 'PING'
  | 'PONG'
  | 'DOCUMENT_SYNC_REQUEST'
  | 'DOCUMENT_SYNC_RESPONSE'
  | 'DOCUMENT_OPERATION'
  | 'DOCUMENT_OPERATION_ACK'
  | 'DOCUMENT_OPERATION_BATCH'
  | 'DOCUMENT_OPERATION_BATCH_ACK'
  | 'DOCUMENT_LEAVE'
  | 'PRESENCE_JOIN'
  | 'PRESENCE_LEAVE'
  | 'PRESENCE_ACTIVITY'
  | 'DOCUMENT_VIEW_STARTED'
  | 'DOCUMENT_VIEW_STOPPED'
  | 'CURSOR_UPDATE'
  | 'SELECTION_UPDATE'
  | 'PRESENCE_SNAPSHOT'
  | 'USER_JOINED'
  | 'USER_LEFT'
  | 'USER_STATUS_CHANGED'
  | 'DOCUMENT_VIEWERS_UPDATED'
  | 'CURSOR_BROADCAST'
  | 'SELECTION_BROADCAST'
  | 'PRESENCE_ERROR'
  | 'CHAT_MESSAGE'
  | 'CHAT_MESSAGE_CREATED'
  | 'CHAT_MESSAGE_UPDATED'
  | 'CHAT_MESSAGE_DELETED'
  | 'CHAT_TYPING'
  | 'CHAT_READ_RECEIPT'
  | 'CHAT_DELIVERY_ACK'
  | 'WORKSPACE_SHARED'
  | 'WORKSPACE_INVITATION_RECEIVED'
  | 'WORKSPACE_INVITATION_ACCEPTED'
  | 'WORKSPACE_INVITATION_REJECTED'
  | 'WORKSPACE_INVITATION_REVOKED'
  | 'WORKSPACE_MEMBER_ADDED'
  | 'WORKSPACE_MEMBER_REMOVED'
  | 'WORKSPACE_MEMBER_ROLE_CHANGED'
  | 'WORKSPACE_MEMBER_LEFT'
  | 'WORKSPACE_UPDATED'
  | 'WORKSPACE_DELETED'
  | 'NOTIFICATION_CREATED'
  | 'NOTIFICATION_READ'
  | 'NOTIFICATION_ALL_READ'
  | 'ACTIVITY_CREATED'
  | 'ACTIVITY_UPDATED'
  | 'USER_SETTINGS_UPDATED'
  | 'SESSION_REVOKED'

export interface WsEnvelope<TPayload = Record<string, unknown>> {
  protocolVersion: number
  messageId: string
  type: WsMessageType
  roomId: string | null
  correlationId: string | null
  timestamp: string
  payload: TPayload
}

export interface ConnectionAckPayload {
  connectionId: string
  userId: string
  username: string
  heartbeatIntervalMs: number
  heartbeatTimeoutMs: number
}

export interface DisconnectedPayload {
  connectionId: string
  reason: string
}

export interface RoomEventPayload {
  roomId: string
  connectionId: string
  userId: string
  username: string
  participantCount: number
  participantUserIds: string[]
}

export interface ClientMessagePayload {
  content: string
  metadata?: Record<string, unknown>
}

export interface RoomBroadcastPayload {
  roomId: string
  senderConnectionId: string
  senderUserId: string
  senderUsername: string
  content: string
  metadata: Record<string, unknown>
}

export interface MessageAckPayload {
  acknowledgedMessageId: string
  status: string
  roomId: string | null
}

export interface PingPongPayload {
  clientTimestampEpochMs: number | null
  serverTimestampEpochMs: number | null
}

export interface WsErrorPayload {
  code: string
  message: string
  relatedMessageId: string | null
  timestamp: string
  recoverable: boolean
}

export interface DocumentSyncRequestPayload {
  documentId: string
  replicaId?: string
  versionVector: Record<string, number>
}

export interface DocumentLeavePayload {
  documentId: string
}

export interface DocumentSyncResponsePayload {
  documentId: string
  workspaceId: string
  replicaId: string
  snapshotJson: string
  serverSequence: number
  fileRevision: number
  participantCount: number
  accepted: boolean
  note: string
}

export interface DocumentOperationPayload {
  documentId: string
  operationId: string
  operationType: string
  operation: CrdtOperation
  senderConnectionId?: string
  senderUserId?: string
  serverSequence?: number
}

export interface DocumentOperationAckPayload {
  documentId: string
  operationId: string
  status: string
  serverSequence: number
  routedCount: number
  cascadedCount: number
  note: string
  persisted?: boolean
}

export interface DocumentOperationBatchPayload {
  documentId: string
  operations: CrdtOperation[]
  senderConnectionId?: string
  senderUserId?: string
  serverSequence?: number
}

export interface DocumentOperationBatchAckPayload {
  documentId: string
  operationIds: string[]
  status: string
  serverSequence: number
  routedCount: number
  cascadedCount: number
  note: string
  persisted?: boolean
}

export type ServerPresenceStatus = 'ACTIVE' | 'IDLE' | 'DISCONNECTED'

export interface CollaboratorPresenceView {
  userId: string
  displayName: string
  cursorColor: string
  status: ServerPresenceStatus
  connectionCount: number
  activeDocumentIds: string[]
  lastActivityAt: string
}

export interface DocumentViewerView {
  userId: string
  displayName: string
  cursorColor: string
  status: ServerPresenceStatus
  connectionCount: number
}

export interface PresenceSnapshotPayload {
  workspaceId: string
  collaborators: CollaboratorPresenceView[]
}

export interface UserPresenceChangedPayload {
  workspaceId: string
  collaborator: CollaboratorPresenceView
  collaborators: CollaboratorPresenceView[]
}

export interface UserLeftPresencePayload {
  workspaceId: string
  userId: string
  connectionId: string
  userFullyOfflineInRoom: boolean
  collaborators: CollaboratorPresenceView[]
}

export interface DocumentViewersUpdatedPayload {
  workspaceId: string
  documentId: string
  viewers: DocumentViewerView[]
}

export interface CursorBroadcastPayload {
  workspaceId: string
  documentId: string
  connectionId: string
  userId: string
  displayName: string
  cursorColor: string
  anchor: CrdtAnchor
  lineNumber: number
  column: number
  active: boolean
  updatedAt: string
}

export interface SelectionBroadcastPayload {
  workspaceId: string
  documentId: string
  connectionId: string
  userId: string
  displayName: string
  cursorColor: string
  anchor: CrdtAnchor
  head: CrdtAnchor
  empty: boolean
  active: boolean
  updatedAt: string
}

export interface WebSocketSnapshot {
  connectionState: ConnectionState
  connectionId: string | null
  userId: string | null
  username: string | null
  joinedRooms: string[]
  intendedRooms: string[]
  lastError: WsErrorPayload | null
  reconnectAttempt: number
  lastHeartbeatAt: string | null
}

export interface ChatWsEventPayload {
  workspaceId: string
  message?: import('../types/chat').ChatMessageItem
  messageId?: string
  deletedByUserId?: string
}

export interface ChatDeliveryAckPayload {
  workspaceId: string
  clientMessageId: string
  status: string
  persisted: boolean
  note?: string | null
  message?: import('../types/chat').ChatMessageItem
}

export interface ChatTypingWsPayload {
  workspaceId: string
  userId: string
  username: string
  connectionId?: string
  typing: boolean
  expiresAt?: string
}

export interface ChatReadReceiptWsPayload {
  workspaceId: string
  userId: string
  lastReadMessageId: string | null
  lastReadCreatedAt: string | null
  unreadCount: number
}
