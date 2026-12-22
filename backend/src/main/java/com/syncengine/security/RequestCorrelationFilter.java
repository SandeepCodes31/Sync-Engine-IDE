package com.syncengine.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Assigns or propagates a sanitized correlation ID ({@code X-Request-Id}) across log events and
 * response headers without logging sensitive payloads or credentials.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestCorrelationFilter extends OncePerRequestFilter {

	public static final String HEADER_NAME = "X-Request-Id";
	public static final String MDC_KEY = "requestId";

	@Override
	protected void doFilterInternal(
			HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain) throws ServletException, IOException {
		String requestId = sanitizeRequestId(request.getHeader(HEADER_NAME));
		if (requestId == null) {
			requestId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
		}
		MDC.put(MDC_KEY, requestId);
		response.setHeader(HEADER_NAME, requestId);
		try {
			filterChain.doFilter(request, response);
		} finally {
			MDC.remove(MDC_KEY);
		}
	}

	private static String sanitizeRequestId(String candidate) {
		if (candidate == null || candidate.isBlank()) {
			return null;
		}
		String trimmed = candidate.trim();
		if (trimmed.length() > 64 || !trimmed.matches("^[a-zA-Z0-9._-]+$")) {
			return null;
		}
		return trimmed;
	}
}
