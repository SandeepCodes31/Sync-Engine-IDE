package com.syncengine.redis.health;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.channels.ClosedChannelException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLException;

/**
 * Traverses Spring Data Redis / Lettuce exception chains, classifies failures into
 * actionable diagnostic categories (auth, TLS/SSL, timeout, connection), and scrubs
 * any embedded passwords, tokens, or URI credentials before logging or surfacing status.
 */
public final class RedisDiagnosticClassifier {

	private static final int MAX_CAUSE_DEPTH = 16;

	private RedisDiagnosticClassifier() {
	}

	public static Diagnosis diagnose(Throwable error) {
		if (error == null) {
			return new Diagnosis(Category.UNKNOWN_ERROR, "Unknown Redis error", "Check Redis configuration and availability");
		}

		List<Throwable> chain = collectChain(error);
		Throwable deepest = chain.get(chain.size() - 1);

		// Inspect deepest causes first so transport/protocol errors (NOAUTH, NotSslRecordException,
		// ConnectTimeoutException) take precedence over generic wrapper messages ("Unable to connect to Redis").
		List<Throwable> reversed = new ArrayList<>(chain);
		Collections.reverse(reversed);

		for (Throwable cause : reversed) {
			String className = cause.getClass().getName();
			String simpleName = cause.getClass().getSimpleName();
			String sanitizedMsg = sanitize(cause.getMessage());
			String lowerMsg = sanitizedMsg != null ? sanitizedMsg.toLowerCase(Locale.ROOT) : "";

			if (isAuthError(className, lowerMsg)) {
				return new Diagnosis(
						Category.AUTH_ERROR,
						describe(simpleName, sanitizedMsg),
						"Verify REDIS_USERNAME and REDIS_PASSWORD match the Redis Cloud user ACL");
			}
			if (isTlsError(cause, className, lowerMsg)) {
				return new Diagnosis(
						Category.TLS_ERROR,
						describe(simpleName, sanitizedMsg),
						"Verify REDIS_SSL_ENABLED matches whether the Redis endpoint expects TLS or non-TLS connections");
			}
			if (isTimeoutError(cause, className, lowerMsg)) {
				return new Diagnosis(
						Category.TIMEOUT_ERROR,
						describe(simpleName, sanitizedMsg),
						"Verify firewall/security group access and REDIS_CONNECT_TIMEOUT / REDIS_TIMEOUT");
			}
			if (isConnectionFailure(cause, className, lowerMsg)) {
				return new Diagnosis(
						Category.CONNECTION_FAILURE,
						describe(simpleName, sanitizedMsg),
						"Verify REDIS_HOST, REDIS_PORT, and network connectivity to the Redis endpoint");
			}
		}

		String fallbackMsg = sanitize(deepest.getMessage());
		if (fallbackMsg == null || fallbackMsg.isBlank()) {
			fallbackMsg = sanitize(error.getMessage());
		}
		return new Diagnosis(
				Category.UNKNOWN_ERROR,
				describe(deepest.getClass().getSimpleName(), fallbackMsg),
				"Inspect Redis connectivity and client logs");
	}

	public static String format(Throwable error) {
		return diagnose(error).formattedMessage();
	}

	public static String sanitize(String message) {
		if (message == null) {
			return null;
		}
		String redacted = message.replaceAll("rediss?://[^@\\s]+@", "redis://***@");
		redacted = redacted.replaceAll("(?i)(password|passwd|pwd)\\s*[=:]\\s*[^\\s,;]+", "$1=***");
		redacted = redacted.replaceAll("(?i)\\bAUTH\\s+[^\\s]+", "AUTH ***");
		return redacted;
	}

	private static List<Throwable> collectChain(Throwable root) {
		List<Throwable> chain = new ArrayList<>();
		Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
		Throwable current = root;
		while (current != null && visited.add(current) && chain.size() < MAX_CAUSE_DEPTH) {
			chain.add(current);
			current = current.getCause();
		}
		return chain;
	}

	private static boolean isAuthError(String className, String lowerMsg) {
		if (className.contains("RedisSecurityException")) {
			return true;
		}
		return lowerMsg.contains("noauth")
				|| lowerMsg.contains("wrongpass")
				|| lowerMsg.contains("invalid username-password")
				|| lowerMsg.contains("invalid password")
				|| lowerMsg.contains("err auth")
				|| lowerMsg.contains("noperm");
	}

	private static boolean isTlsError(Throwable cause, String className, String lowerMsg) {
		if (cause instanceof SSLException
				|| className.contains("NotSslRecordException")
				|| className.contains("SslHandshakeTimeoutException")) {
			return true;
		}
		return lowerMsg.contains("wrong version number")
				|| lowerMsg.contains("not an ssl/tls record")
				|| lowerMsg.contains("unrecognized ssl message")
				|| lowerMsg.contains("ssl_connect")
				|| lowerMsg.contains("sslhandshake")
				|| lowerMsg.contains("pkix path")
				|| lowerMsg.contains("handshake_failure");
	}

	private static boolean isTimeoutError(Throwable cause, String className, String lowerMsg) {
		if (cause instanceof TimeoutException
				|| cause instanceof SocketTimeoutException
				|| className.contains("RedisCommandTimeoutException")
				|| className.contains("ConnectTimeoutException")) {
			return true;
		}
		return lowerMsg.contains("timed out") || lowerMsg.contains("timeout");
	}

	private static boolean isConnectionFailure(Throwable cause, String className, String lowerMsg) {
		if (cause instanceof UnknownHostException
				|| cause instanceof ConnectException
				|| cause instanceof NoRouteToHostException
				|| cause instanceof ClosedChannelException
				|| className.contains("RedisConnectionException")) {
			return true;
		}
		return lowerMsg.contains("connection refused")
				|| lowerMsg.contains("unable to connect to redis")
				|| lowerMsg.contains("unknownhost")
				|| lowerMsg.contains("name or service not known");
	}

	private static String describe(String simpleName, String sanitizedMsg) {
		if (sanitizedMsg == null || sanitizedMsg.isBlank()) {
			return simpleName;
		}
		return simpleName + ": " + sanitizedMsg;
	}

	public enum Category {
		AUTH_ERROR,
		TLS_ERROR,
		TIMEOUT_ERROR,
		CONNECTION_FAILURE,
		UNKNOWN_ERROR
	}

	public record Diagnosis(Category category, String rootCause, String actionHint) {

		public String formattedMessage() {
			return "[" + category.name() + "] " + rootCause + " — " + actionHint;
		}
	}
}
