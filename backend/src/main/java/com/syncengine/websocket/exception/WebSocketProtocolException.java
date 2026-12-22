package com.syncengine.websocket.exception;

/**
 * Domain exception raised during WebSocket protocol validation, room authorization,
 * or message routing, mapped to safe structured error payloads for clients.
 */
public class WebSocketProtocolException extends RuntimeException {

	private final String code;
	private final boolean recoverable;
	private final boolean roomScoped;
	private final boolean presenceScoped;

	public WebSocketProtocolException(String code, String message, boolean recoverable) {
		this(code, message, recoverable, false, false);
	}

	public WebSocketProtocolException(
			String code,
			String message,
			boolean recoverable,
			boolean roomScoped) {
		this(code, message, recoverable, roomScoped, false);
	}

	public WebSocketProtocolException(
			String code,
			String message,
			boolean recoverable,
			boolean roomScoped,
			boolean presenceScoped) {
		super(message);
		this.code = code;
		this.recoverable = recoverable;
		this.roomScoped = roomScoped;
		this.presenceScoped = presenceScoped;
	}

	public String getCode() {
		return code;
	}

	public boolean isRecoverable() {
		return recoverable;
	}

	public boolean isRoomScoped() {
		return roomScoped;
	}

	public boolean isPresenceScoped() {
		return presenceScoped;
	}
}
