package com.syncengine.websocket.handler;

import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.util.Set;

/**
 * Strategy interface implemented by modular handlers per WebSocket protocol capability group.
 */
public interface WsMessageHandler {

	Set<WsMessageType> supportedTypes();

	void handle(WebSocketConnectionMetadata connection, WsEnvelope envelope);
}
