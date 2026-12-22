package com.syncengine.websocket.controller;

import com.syncengine.websocket.exception.WebSocketExceptionHandler;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.routing.WebSocketMessageRouter;
import java.security.Principal;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Controller;

/**
 * STOMP application gateway for Phase 9 structured protocol envelopes at {@code /app/ws}.
 */
@Controller
public class WebSocketGatewayController {

	private final WebSocketMessageRouter messageRouter;
	private final WebSocketExceptionHandler exceptionHandler;

	public WebSocketGatewayController(
			WebSocketMessageRouter messageRouter,
			WebSocketExceptionHandler exceptionHandler) {
		this.messageRouter = messageRouter;
		this.exceptionHandler = exceptionHandler;
	}

	@MessageMapping("/ws")
	public void handleEnvelope(
			@Header("simpSessionId") String connectionId,
			Principal user,
			@Payload WsEnvelope envelope) {
		messageRouter.route(connectionId, user, envelope);
	}

	@MessageExceptionHandler
	public void handleConversionOrRuntimeException(
			@Header(name = "simpSessionId", required = false) String connectionId,
			Exception ex) {
		if (connectionId != null) {
			exceptionHandler.handleUnexpectedFailure(connectionId, null, null, ex);
		}
	}
}
