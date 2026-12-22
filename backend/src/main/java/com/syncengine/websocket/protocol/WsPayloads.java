package com.syncengine.websocket.protocol;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.syncengine.crdt.model.CrdtOperation;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Typed payload contracts carried inside {@link WsEnvelope#payload()}.
 */
public final class WsPayloads {

	private WsPayloads() {
	}

	public record ConnectionAckPayload(
			String connectionId,
			String userId,
			String username,
			long heartbeatIntervalMs,
			long heartbeatTimeoutMs) {
	}

	public record DisconnectedPayload(
			String connectionId,
			String reason) {
	}

	@JsonIgnoreProperties(ignoreUnknown = false)
	public record JoinRoomPayload(
			String roomId) {
	}

	@JsonIgnoreProperties(ignoreUnknown = false)
	public record LeaveRoomPayload(
			String roomId) {
	}

	public record RoomEventPayload(
			String roomId,
			String connectionId,
			String userId,
			String username,
			int participantCount,
			List<String> participantUserIds) {
	}

	@JsonIgnoreProperties(ignoreUnknown = false)
	public record ClientMessagePayload(
			String content,
			Map<String, Object> metadata) {
	}

	public record RoomBroadcastPayload(
			String roomId,
			String senderConnectionId,
			String senderUserId,
			String senderUsername,
			String content,
			Map<String, Object> metadata) {
	}

	public record MessageAckPayload(
			String acknowledgedMessageId,
			String status,
			String roomId) {
	}

	@JsonIgnoreProperties(ignoreUnknown = false)
	public record PingPongPayload(
			Long clientTimestampEpochMs,
			Long serverTimestampEpochMs) {
	}

	public record WsErrorPayload(
			String code,
			String message,
			String relatedMessageId,
			Instant timestamp,
			boolean recoverable) {
	}

	// Phase 10 real-time collaborative editing payloads
	@JsonIgnoreProperties(ignoreUnknown = false)
	public record DocumentSyncRequestPayload(
			String documentId,
			String replicaId,
			Map<String, Long> versionVector) {
	}

	@JsonIgnoreProperties(ignoreUnknown = false)
	public record DocumentLeavePayload(
			String documentId) {
	}

	public record DocumentSyncResponsePayload(
			String documentId,
			String workspaceId,
			String replicaId,
			String snapshotJson,
			long serverSequence,
			long fileRevision,
			int participantCount,
			boolean accepted,
			String note) {
	}

	@JsonIgnoreProperties(ignoreUnknown = false)
	public record DocumentOperationPayload(
			String documentId,
			String operationId,
			String operationType,
			CrdtOperation operation,
			String senderConnectionId,
			String senderUserId,
			Long serverSequence) {
	}

	@JsonIgnoreProperties(ignoreUnknown = false)
	public record DocumentOperationBatchPayload(
			String documentId,
			List<CrdtOperation> operations,
			String senderConnectionId,
			String senderUserId,
			Long serverSequence) {
	}

	public record DocumentOperationBatchAckPayload(
			String documentId,
			List<String> operationIds,
			String status,
			long serverSequence,
			int routedCount,
			int cascadedCount,
			String note,
			boolean persisted) {
	}

	public record DocumentOperationAckPayload(
			String documentId,
			String operationId,
			String status,
			long serverSequence,
			int routedCount,
			int cascadedCount,
			String note,
			boolean persisted) {

		public DocumentOperationAckPayload(
				String documentId,
				String operationId,
				String status,
				long serverSequence,
				int routedCount,
				int cascadedCount,
				String note) {
			this(
					documentId,
					operationId,
					status,
					serverSequence,
					routedCount,
					cascadedCount,
					note,
					!"PERSISTENCE_FAILED".equals(status)
							&& !"REJECTED".equals(status)
							&& !"PENDING_DEPENDENCY".equals(status));
		}
	}
}
