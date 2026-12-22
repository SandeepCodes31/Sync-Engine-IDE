package com.syncengine.websocket.session;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;

/**
 * Captures underlying transport {@link WebSocketSession} handles so the heartbeat monitor
 * can forcibly close unresponsive connections.
 */
@Component
public class WebSocketSessionTerminator implements WebSocketHandlerDecoratorFactory {

	private static final Logger log = LoggerFactory.getLogger(WebSocketSessionTerminator.class);
	private static final int MAX_TRANSPORT_MESSAGE_BYTES = 3 * 1024 * 1024;

	private final Map<String, WebSocketSession> activeTransportSessions = new ConcurrentHashMap<>();

	@Override
	public WebSocketHandler decorate(WebSocketHandler handler) {
		return new WebSocketHandlerDecorator(handler) {
			@Override
			public void afterConnectionEstablished(WebSocketSession session) throws Exception {
				if (session.getTextMessageSizeLimit() < MAX_TRANSPORT_MESSAGE_BYTES) {
					session.setTextMessageSizeLimit(MAX_TRANSPORT_MESSAGE_BYTES);
				}
				if (session.getBinaryMessageSizeLimit() < MAX_TRANSPORT_MESSAGE_BYTES) {
					session.setBinaryMessageSizeLimit(MAX_TRANSPORT_MESSAGE_BYTES);
				}
				activeTransportSessions.put(session.getId(), session);
				super.afterConnectionEstablished(session);
			}

			@Override
			public void afterConnectionClosed(WebSocketSession session, CloseStatus closeStatus) throws Exception {
				activeTransportSessions.remove(session.getId());
				super.afterConnectionClosed(session, closeStatus);
			}
		};
	}

	public void closeConnection(String connectionId, CloseStatus reason) {
		WebSocketSession session = activeTransportSessions.remove(connectionId);
		if (session != null && session.isOpen()) {
			try {
				session.close(reason);
			} catch (IOException ex) {
				log.debug("Failed while closing timed-out WebSocket connection {}: {}", connectionId, ex.getMessage());
			}
		}
	}
}
