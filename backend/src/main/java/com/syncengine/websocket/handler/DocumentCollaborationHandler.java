package com.syncengine.websocket.handler;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.collaboration.service.DocumentCollaborationManager.AsyncBatchContext;
import com.syncengine.collaboration.session.CollaborativeDocumentSession.BatchOperationApplicationOutcome;
import com.syncengine.collaboration.session.CollaborativeDocumentSession.OperationReceipt;
import com.syncengine.collaboration.session.CollaborativeDocumentSession.SyncSnapshotData;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.OperationStatus;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.redis.publisher.RedisEventPublisher;
import com.syncengine.service.WorkspaceAuthorizationService;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.protocol.WsPayloads.DocumentLeavePayload;
import com.syncengine.websocket.protocol.WsPayloads.DocumentOperationAckPayload;
import com.syncengine.websocket.protocol.WsPayloads.DocumentOperationBatchAckPayload;
import com.syncengine.websocket.protocol.WsPayloads.DocumentOperationBatchPayload;
import com.syncengine.websocket.protocol.WsPayloads.DocumentOperationPayload;
import com.syncengine.websocket.protocol.WsPayloads.DocumentSyncRequestPayload;
import com.syncengine.websocket.protocol.WsPayloads.DocumentSyncResponsePayload;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Connects Phase 9 STOMP WebSocket envelopes ({@code DOCUMENT_SYNC_REQUEST},
 * {@code DOCUMENT_LEAVE}, and {@code DOCUMENT_OPERATION}) with Phase 8's custom RGA
 * CRDT sessions managed by {@link DocumentCollaborationManager}.
 */
@Component
public class DocumentCollaborationHandler implements WsMessageHandler {

	public static final int MAX_OPERATIONS_PER_BATCH = 500;

	private final DocumentCollaborationManager collaborationManager;
	private final WebSocketMessageSender messageSender;
	private final ObjectMapper objectMapper;
	private ObjectProvider<RedisEventPublisher> redisEventPublisherProvider;
	private ObjectProvider<SyncPerformanceMetrics> metricsProvider;
	private ObjectProvider<WorkspaceAuthorizationService> authorizationServiceProvider;

	public DocumentCollaborationHandler(
			DocumentCollaborationManager collaborationManager,
			WebSocketMessageSender messageSender,
			ObjectMapper objectMapper) {
		this.collaborationManager = collaborationManager;
		this.messageSender = messageSender;
		this.objectMapper = objectMapper;
	}

	@Autowired(required = false)
	public void setRedisEventPublisherProvider(ObjectProvider<RedisEventPublisher> provider) {
		this.redisEventPublisherProvider = provider;
	}

	@Autowired(required = false)
	public void setMetricsProvider(ObjectProvider<SyncPerformanceMetrics> provider) {
		this.metricsProvider = provider;
	}

	@Autowired(required = false)
	public void setAuthorizationServiceProvider(ObjectProvider<WorkspaceAuthorizationService> provider) {
		this.authorizationServiceProvider = provider;
	}

	@Override
	public Set<WsMessageType> supportedTypes() {
		return Set.of(
				WsMessageType.DOCUMENT_SYNC_REQUEST,
				WsMessageType.DOCUMENT_LEAVE,
				WsMessageType.DOCUMENT_OPERATION,
				WsMessageType.DOCUMENT_OPERATION_BATCH);
	}

	@Override
	public void handle(WebSocketConnectionMetadata connection, WsEnvelope envelope) {
		String workspaceId = requireRoomId(envelope);

		switch (envelope.type()) {
			case DOCUMENT_SYNC_REQUEST -> handleSyncRequest(connection, workspaceId, envelope);
			case DOCUMENT_LEAVE -> handleLeaveDocument(connection, workspaceId, envelope);
			case DOCUMENT_OPERATION -> handleDocumentOperation(connection, workspaceId, envelope);
			case DOCUMENT_OPERATION_BATCH -> handleDocumentOperationBatch(connection, workspaceId, envelope);
			default -> throw new WebSocketProtocolException(
					"UNSUPPORTED_MESSAGE_TYPE",
					"Unsupported document collaboration type: " + envelope.type(),
					true,
					true);
		}
	}

	private void handleSyncRequest(
			WebSocketConnectionMetadata connection,
			String workspaceId,
			WsEnvelope envelope) {
		DocumentSyncRequestPayload req = convertPayload(envelope, DocumentSyncRequestPayload.class);
		collaborationManager.requireRoomMembership(connection.getConnectionId(), workspaceId);
		WorkspaceAuthorizationService authz = authorizationServiceProvider != null
				? authorizationServiceProvider.getIfAvailable()
				: null;
		if (authz != null) {
			try {
				authz.requireWorkspaceMember(workspaceId, connection.getUserId());
			} catch (AccessDeniedException ex) {
				throw new WebSocketProtocolException(
						"ROOM_ACCESS_DENIED",
						"You do not have access to this workspace",
						false,
						true);
			}
		}
		SyncSnapshotData snapshot = collaborationManager.subscribeAndSync(
				connection.getConnectionId(),
				connection.getUserId(),
				workspaceId,
				req.documentId(),
				req.replicaId());

		WsEnvelope response = messageSender.createEnvelope(
				WsMessageType.DOCUMENT_SYNC_RESPONSE,
				workspaceId,
				envelope.messageId(),
				new DocumentSyncResponsePayload(
						snapshot.documentId(),
						snapshot.workspaceId(),
						snapshot.replicaId(),
						snapshot.snapshotJson(),
						snapshot.serverSequence(),
						snapshot.fileRevision(),
						snapshot.participantCount(),
						true,
						"Synchronized with authoritative in-memory RGA session"));
		messageSender.sendToConnection(connection, response);
	}

	private void handleLeaveDocument(
			WebSocketConnectionMetadata connection,
			String workspaceId,
			WsEnvelope envelope) {
		DocumentLeavePayload req = convertPayload(envelope, DocumentLeavePayload.class);
		collaborationManager.unsubscribeDocument(
				connection.getConnectionId(),
				workspaceId,
				req.documentId());
	}

	private void handleDocumentOperation(
			WebSocketConnectionMetadata connection,
			String workspaceId,
			WsEnvelope envelope) {
		DocumentOperationPayload req = convertPayload(envelope, DocumentOperationPayload.class);
		CrdtOperation crdtOp = req.operation();
		if (crdtOp == null || req.documentId() == null || !req.documentId().equals(crdtOp.documentId())) {
			throw new WebSocketProtocolException(
					"INVALID_PAYLOAD",
					"DOCUMENT_OPERATION requires matching documentId and valid CRDT operation payload",
					true,
					true);
		}
		handleOperationsSubmission(connection, workspaceId, envelope, req.documentId(), List.of(crdtOp), false);
	}

	private void handleDocumentOperationBatch(
			WebSocketConnectionMetadata connection,
			String workspaceId,
			WsEnvelope envelope) {
		DocumentOperationBatchPayload req = convertPayload(envelope, DocumentOperationBatchPayload.class);
		if (req.documentId() == null || req.operations() == null || req.operations().isEmpty()) {
			throw new WebSocketProtocolException(
					"INVALID_PAYLOAD",
					"DOCUMENT_OPERATION_BATCH requires documentId and non-empty operations list",
					true,
					true);
		}
		if (req.operations().size() > MAX_OPERATIONS_PER_BATCH) {
			throw new WebSocketProtocolException(
					"BATCH_TOO_LARGE",
					"DOCUMENT_OPERATION_BATCH cannot exceed " + MAX_OPERATIONS_PER_BATCH + " operations",
					true,
					true);
		}
		for (CrdtOperation op : req.operations()) {
			if (op == null || !req.documentId().equals(op.documentId())) {
				throw new WebSocketProtocolException(
						"INVALID_PAYLOAD",
						"All operations in DOCUMENT_OPERATION_BATCH must match documentId",
						true,
						true);
			}
		}
		handleOperationsSubmission(connection, workspaceId, envelope, req.documentId(), req.operations(), true);
	}

	private void handleOperationsSubmission(
			WebSocketConnectionMetadata connection,
			String workspaceId,
			WsEnvelope envelope,
			String documentId,
			List<CrdtOperation> operations,
			boolean batchInput) {
		long receivedAtMs = System.currentTimeMillis();
		WorkspaceAuthorizationService authz = authorizationServiceProvider != null
				? authorizationServiceProvider.getIfAvailable()
				: null;
		if (authz != null) {
			try {
				authz.requireEditorAccess(workspaceId, connection.getUserId());
			} catch (AccessDeniedException ex) {
				String msg = ex.getMessage() != null && ex.getMessage().contains("read-only")
						? "VIEWER_READ_ONLY"
						: "ROOM_ACCESS_DENIED";
				throw new WebSocketProtocolException(msg, ex.getMessage(), true, true);
			}
		}
		AsyncBatchContext ctx = collaborationManager.applyClientOperationsForAsyncPersistence(
				connection.getConnectionId(),
				connection.getUserId(),
				workspaceId,
				documentId,
				operations);

		BatchOperationApplicationOutcome outcome = ctx.outcome();
		// Throw protocol error for single malformed op reject to match historical behavior
		if (!batchInput && operations.size() == 1 && !outcome.nonAppliedReceipts().isEmpty()) {
			OperationReceipt receipt = outcome.nonAppliedReceipts().get(0);
			if (receipt.status() == OperationStatus.REJECTED) {
				throw new WebSocketProtocolException(
						"INVALID_CRDT_OPERATION",
						receipt.note(),
						true,
						true);
			}
		}

		// 1. Send immediate ACKs for non-applied items (DUPLICATE_IGNORED / PENDING_DEPENDENCY / REJECTED)
		for (OperationReceipt receipt : outcome.nonAppliedReceipts()) {
			String ackStatus = switch (receipt.status()) {
				case DUPLICATE_IGNORED -> "DUPLICATE_IGNORED";
				case PENDING_DEPENDENCY -> "PENDING_DEPENDENCY";
				case REJECTED -> "REJECTED";
				case APPLIED -> "ACCEPTED_AND_ROUTED";
			};
			boolean persisted = receipt.status() == OperationStatus.DUPLICATE_IGNORED;
			WsEnvelope ack = messageSender.createEnvelope(
					WsMessageType.DOCUMENT_OPERATION_ACK,
					workspaceId,
					envelope.messageId(),
					new DocumentOperationAckPayload(
							documentId,
							receipt.operationId(),
							ackStatus,
							receipt.serverSequence(),
							0,
							receipt.cascadedCount(),
							receipt.note(),
							persisted));
			messageSender.sendToConnection(connection, ack);
		}

		List<CrdtOperation> appliedOps = outcome.appliedOperations();
		if (appliedOps.isEmpty()) {
			return;
		}

		// 2. Broadcast applied operations immediately to local peers & off-thread Redis Pub/Sub
		Set<String> primaryIdSet = Set.copyOf(outcome.primaryAppliedOperationIds());
		Map<String, Integer> deliveriesByOpId = new HashMap<>();
		String originReplica = appliedOps.get(0).elementId().getReplicaId();

		if (batchInput && appliedOps.size() > 1) {
			int batchDeliveries = 0;
			WsEnvelope batchOutbound = messageSender.createEnvelope(
					WsMessageType.DOCUMENT_OPERATION_BATCH,
					workspaceId,
					envelope.messageId(),
					new DocumentOperationBatchPayload(
							documentId,
							appliedOps,
							originReplica,
							connection.getUserId(),
							outcome.serverSequence()));
			for (String targetConnectionId : outcome.targetConnectionIds()) {
				if (!targetConnectionId.equals(originReplica)
						&& messageSender.sendToConnectionId(targetConnectionId, batchOutbound)) {
					batchDeliveries++;
				}
			}
			for (CrdtOperation appliedOp : appliedOps) {
				deliveriesByOpId.put(appliedOp.operationId(), batchDeliveries);
			}
		} else {
			for (CrdtOperation appliedOp : appliedOps) {
				String opOrigin = appliedOp.elementId().getReplicaId();
				WsEnvelope outboundOp = messageSender.createEnvelope(
						WsMessageType.DOCUMENT_OPERATION,
						workspaceId,
						envelope.messageId(),
						new DocumentOperationPayload(
								documentId,
								appliedOp.operationId(),
								appliedOp.type().name(),
								appliedOp,
								opOrigin,
								connection.getUserId(),
								outcome.serverSequence()));
				int opDeliveries = 0;
				for (String targetConnectionId : outcome.targetConnectionIds()) {
					if (!targetConnectionId.equals(opOrigin)
							&& messageSender.sendToConnectionId(targetConnectionId, outboundOp)) {
						opDeliveries++;
					}
				}
				deliveriesByOpId.put(appliedOp.operationId(), opDeliveries);
			}
		}

		publishAppliedOpsToRedis(workspaceId, documentId, connection.getUserId(), originReplica, appliedOps, outcome.serverSequence());

		// 3. Persist durably in background ordered queue and send ACK strictly after MongoDB confirms write
		collaborationManager.enqueueAsyncPersistence(
				workspaceId,
				documentId,
				appliedOps,
				ctx.snapshotSupplier(),
				ctx.visibleTextSupplier(),
				connection.getUserId(),
				connection.getConnectionId(),
				persistedOutcome -> {
					boolean persisted = persistedOutcome.durable();
					long latestSeq = Math.max(outcome.serverSequence(), persistedOutcome.latestPersistedSequence());
					String ackStatus = persisted ? "ACCEPTED_AND_ROUTED" : "PERSISTENCE_FAILED";
					String ackNote = persisted
							? "CRDT operation persisted to MongoDB (snapshot v" + persistedOutcome.snapshotVersion() + ")"
							: "MongoDB persistence failed: " + safeFailureNote(persistedOutcome.errorMessage());

					List<String> primaryAckIds = new ArrayList<>();
					List<CrdtOperation> cascadedOps = new ArrayList<>();
					for (CrdtOperation appliedOp : appliedOps) {
						if (primaryIdSet.contains(appliedOp.operationId())) {
							primaryAckIds.add(appliedOp.operationId());
						} else {
							cascadedOps.add(appliedOp);
						}
					}

					if (!primaryAckIds.isEmpty()) {
						if (batchInput && primaryAckIds.size() > 1) {
							int routed = deliveriesByOpId.getOrDefault(primaryAckIds.get(0), 0);
							WsEnvelope batchAck = messageSender.createEnvelope(
									WsMessageType.DOCUMENT_OPERATION_BATCH_ACK,
									workspaceId,
									envelope.messageId(),
									new DocumentOperationBatchAckPayload(
											documentId,
											primaryAckIds,
											ackStatus,
											latestSeq,
											routed,
											outcome.cascadedCount(),
											ackNote,
											persisted));
							messageSender.sendToConnection(connection, batchAck);
						} else {
							for (String opId : primaryAckIds) {
								int routed = deliveriesByOpId.getOrDefault(opId, 0);
								WsEnvelope singleAck = messageSender.createEnvelope(
										WsMessageType.DOCUMENT_OPERATION_ACK,
										workspaceId,
										envelope.messageId(),
										new DocumentOperationAckPayload(
												documentId,
												opId,
												ackStatus,
												latestSeq,
												routed,
												outcome.cascadedCount(),
												ackNote,
												persisted));
								messageSender.sendToConnection(connection, singleAck);
							}
						}
					}

					for (CrdtOperation cascadedOp : cascadedOps) {
						String originConnectionId = cascadedOp.elementId().getReplicaId();
						int deliveries = deliveriesByOpId.getOrDefault(cascadedOp.operationId(), 0);
						String cascadedNote = persisted
								? "Pending operation persisted & cascaded after causal dependency resolved"
								: "MongoDB persistence failed: " + safeFailureNote(persistedOutcome.errorMessage());
						WsEnvelope cascadedAck = messageSender.createEnvelope(
								WsMessageType.DOCUMENT_OPERATION_ACK,
								workspaceId,
								envelope.messageId(),
								new DocumentOperationAckPayload(
										documentId,
										cascadedOp.operationId(),
										ackStatus,
										latestSeq,
										deliveries,
										0,
										cascadedNote,
										persisted));
						if (!messageSender.sendToConnectionId(originConnectionId, cascadedAck)) {
							messageSender.sendToConnection(connection, cascadedAck);
						}
					}

					SyncPerformanceMetrics metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
					if (metrics != null) {
						long elapsedMs = Math.max(0L, System.currentTimeMillis() - receivedAtMs);
						metrics.recordAckLatencyMillis(elapsedMs, appliedOps.size(), batchInput && primaryAckIds.size() > 1);
					}
				});
	}

	private void publishAppliedOpsToRedis(
			String workspaceId,
			String documentId,
			String userId,
			String originConnectionId,
			List<CrdtOperation> appliedOps,
			long serverSequence) {
		if (redisEventPublisherProvider == null || appliedOps.isEmpty()) {
			return;
		}
		redisEventPublisherProvider.ifAvailable(publisher -> {
			if (appliedOps.size() == 1) {
				CrdtOperation appliedOp = appliedOps.get(0);
				publisher.publishAsync(
						DistributedEventType.CRDT_OPERATION,
						workspaceId,
						documentId,
						userId,
						appliedOp.elementId().getReplicaId(),
						java.util.Map.of(
								"documentId", documentId,
								"operationId", appliedOp.operationId(),
								"operationType", appliedOp.type().name(),
								"operation", appliedOp,
								"senderConnectionId", appliedOp.elementId().getReplicaId(),
								"senderUserId", userId != null ? userId : "system",
								"serverSequence", serverSequence));
				return;
			}
			// Chunk large batches safely below Redis maxEventBytes (128KB)
			final int redisChunkSize = 40;
			for (int start = 0; start < appliedOps.size(); start += redisChunkSize) {
				int end = Math.min(start + redisChunkSize, appliedOps.size());
				List<CrdtOperation> chunk = appliedOps.subList(start, end);
				publisher.publishAsync(
						DistributedEventType.CRDT_OPERATION,
						workspaceId,
						documentId,
						userId,
						originConnectionId,
						java.util.Map.of(
								"documentId", documentId,
								"operations", List.copyOf(chunk),
								"senderConnectionId", originConnectionId,
								"senderUserId", userId != null ? userId : "system",
								"serverSequence", serverSequence));
			}
		});
	}

	private static String safeFailureNote(String rawError) {
		return rawError != null && !rawError.isBlank() ? rawError : "Database unavailable";
	}

	private String requireRoomId(WsEnvelope envelope) {
		if (envelope.roomId() == null || envelope.roomId().isBlank()) {
			throw new WebSocketProtocolException(
					"MISSING_ROOM_ID",
					"roomId is required for document collaboration messages",
					true,
					true);
		}
		return envelope.roomId().trim();
	}

	private <T> T convertPayload(WsEnvelope envelope, Class<T> targetType) {
		try {
			if (envelope.payload() == null || envelope.payload().isEmpty()) {
				throw new IllegalArgumentException("Empty payload");
			}
			return objectMapper.convertValue(envelope.payload(), targetType);
		} catch (RuntimeException ex) {
			throw new WebSocketProtocolException(
					"INVALID_PAYLOAD",
					"Malformed payload for " + envelope.type(),
					true,
					true);
		}
	}
}
