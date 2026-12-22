package com.syncengine.presence.handler;

import com.syncengine.presence.dto.PresencePayloads.CursorUpdateRequest;
import com.syncengine.presence.dto.PresencePayloads.DocumentViewRequest;
import com.syncengine.presence.dto.PresencePayloads.PresenceActivityRequest;
import com.syncengine.presence.dto.PresencePayloads.PresenceJoinRequest;
import com.syncengine.presence.dto.PresencePayloads.PresenceLeaveRequest;
import com.syncengine.presence.dto.PresencePayloads.SelectionUpdateRequest;
import com.syncengine.presence.router.PresenceEventRouter;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import com.syncengine.websocket.handler.WsMessageHandler;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Handles all Phase 11 presence, cursor position, and text selection WebSocket frames
 * routed through Phase 9's {@code WebSocketMessageRouter}.
 */
@Component
public class PresenceAndCursorHandler implements WsMessageHandler {

	private final PresenceEventRouter eventRouter;
	private final ObjectMapper objectMapper;

	public PresenceAndCursorHandler(
			PresenceEventRouter eventRouter,
			ObjectMapper objectMapper) {
		this.eventRouter = eventRouter;
		this.objectMapper = objectMapper;
	}

	@Override
	public Set<WsMessageType> supportedTypes() {
		return Set.of(
				WsMessageType.PRESENCE_JOIN,
				WsMessageType.PRESENCE_LEAVE,
				WsMessageType.PRESENCE_ACTIVITY,
				WsMessageType.DOCUMENT_VIEW_STARTED,
				WsMessageType.DOCUMENT_VIEW_STOPPED,
				WsMessageType.CURSOR_UPDATE,
				WsMessageType.SELECTION_UPDATE);
	}

	@Override
	public void handle(WebSocketConnectionMetadata connection, WsEnvelope envelope) {
		switch (envelope.type()) {
			case PRESENCE_JOIN -> {
				PresenceJoinRequest req = convertPayload(envelope, PresenceJoinRequest.class, true);
				String roomId = resolveRoomId(envelope.roomId(), req != null ? req.roomId() : null);
				eventRouter.handleJoin(
						connection,
						roomId,
						envelope.messageId(),
						req != null ? req.activeDocumentId() : null);
			}
			case PRESENCE_LEAVE -> {
				PresenceLeaveRequest req = convertPayload(envelope, PresenceLeaveRequest.class, true);
				resolveRoomId(envelope.roomId(), req != null ? req.roomId() : null);
				eventRouter.handleLeaveOrDisconnect(connection.getConnectionId(), envelope.messageId());
			}
			case PRESENCE_ACTIVITY -> {
				PresenceActivityRequest req = convertPayload(envelope, PresenceActivityRequest.class, false);
				eventRouter.handleActivityUpdate(connection, envelope.messageId(), req);
			}
			case DOCUMENT_VIEW_STARTED -> {
				String roomId = requireEnvelopeRoomId(envelope);
				DocumentViewRequest req = convertPayload(envelope, DocumentViewRequest.class, false);
				eventRouter.handleDocumentViewStarted(connection, roomId, envelope.messageId(), req);
			}
			case DOCUMENT_VIEW_STOPPED -> {
				String roomId = requireEnvelopeRoomId(envelope);
				DocumentViewRequest req = convertPayload(envelope, DocumentViewRequest.class, false);
				eventRouter.handleDocumentViewStopped(connection, roomId, envelope.messageId(), req);
			}
			case CURSOR_UPDATE -> {
				String roomId = requireEnvelopeRoomId(envelope);
				CursorUpdateRequest req = convertPayload(envelope, CursorUpdateRequest.class, false);
				eventRouter.handleCursorUpdate(connection, roomId, envelope.messageId(), req);
			}
			case SELECTION_UPDATE -> {
				String roomId = requireEnvelopeRoomId(envelope);
				SelectionUpdateRequest req = convertPayload(envelope, SelectionUpdateRequest.class, false);
				eventRouter.handleSelectionUpdate(connection, roomId, envelope.messageId(), req);
			}
			default -> throw new WebSocketProtocolException(
					"UNSUPPORTED_MESSAGE_TYPE",
					"Unsupported presence message type: " + envelope.type(),
					true,
					false,
					true);
		}
	}

	private String requireEnvelopeRoomId(WsEnvelope envelope) {
		if (envelope.roomId() == null || envelope.roomId().isBlank()) {
			throw new WebSocketProtocolException(
					"MISSING_ROOM_ID",
					"roomId is required for presence and cursor messages",
					true,
					false,
					true);
		}
		return envelope.roomId().trim();
	}

	private String resolveRoomId(String envelopeRoomId, String payloadRoomId) {
		if (envelopeRoomId != null && payloadRoomId != null && !envelopeRoomId.equals(payloadRoomId)) {
			throw new WebSocketProtocolException(
					"ROOM_ID_MISMATCH",
					"Envelope roomId must match payload roomId",
					true,
					false,
					true);
		}
		String resolved = envelopeRoomId != null ? envelopeRoomId : payloadRoomId;
		if (resolved == null || resolved.isBlank()) {
			throw new WebSocketProtocolException(
					"MISSING_ROOM_ID",
					"roomId is required for presence messages",
					true,
					false,
					true);
		}
		return resolved.trim();
	}

	private <T> T convertPayload(WsEnvelope envelope, Class<T> targetType, boolean allowEmpty) {
		try {
			if (envelope.payload() == null || envelope.payload().isEmpty()) {
				if (allowEmpty) {
					return null;
				}
				throw new IllegalArgumentException("Empty payload");
			}
			return objectMapper.convertValue(envelope.payload(), targetType);
		} catch (RuntimeException ex) {
			throw new WebSocketProtocolException(
					"INVALID_PAYLOAD",
					"Malformed payload for " + envelope.type(),
					true,
					false,
					true);
		}
	}
}
