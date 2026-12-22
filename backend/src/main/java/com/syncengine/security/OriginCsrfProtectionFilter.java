package com.syncengine.security;

import com.syncengine.config.CorsProperties;
import com.syncengine.constants.ApiConstants;
import com.syncengine.exception.ErrorResponse;
import com.syncengine.util.DateTimeUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

/**
 * Protects cookie-authenticated endpoints (/refresh and /logout) against CSRF.
 * Because these endpoints rely on an HttpOnly refresh cookie rather than a Bearer header,
 * requests must originate from an allowed frontend origin and/or include X-Requested-With,
 * which cross-site HTML forms cannot forge.
 */
@Component
public class OriginCsrfProtectionFilter extends OncePerRequestFilter {

	private static final Set<String> COOKIE_PROTECTED_PATHS = Set.of(
			ApiConstants.AUTH_BASE_PATH + "/refresh",
			ApiConstants.AUTH_BASE_PATH + "/logout");

	private final CorsProperties corsProperties;
	private final ObjectMapper objectMapper;
	private final DateTimeUtil dateTimeUtil;

	public OriginCsrfProtectionFilter(
			CorsProperties corsProperties,
			ObjectMapper objectMapper,
			DateTimeUtil dateTimeUtil) {
		this.corsProperties = corsProperties;
		this.objectMapper = objectMapper;
		this.dateTimeUtil = dateTimeUtil;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !HttpMethod.POST.matches(request.getMethod())
				|| !COOKIE_PROTECTED_PATHS.contains(request.getRequestURI());
	}

	@Override
	protected void doFilterInternal(
			HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain) throws ServletException, IOException {
		String origin = request.getHeader(HttpHeaders.ORIGIN);
		String referer = request.getHeader(HttpHeaders.REFERER);
		String requestedWith = request.getHeader("X-Requested-With");

		if (origin != null && !isAllowedOrigin(origin)) {
			writeForbidden(request, response, "Origin is not allowed for cookie-authenticated request");
			return;
		}

		if (origin == null && referer != null && !isAllowedReferer(referer)) {
			writeForbidden(request, response, "Referer is not allowed for cookie-authenticated request");
			return;
		}

		boolean hasAllowedOrigin = origin != null && isAllowedOrigin(origin);
		boolean hasRequestedWith = requestedWith != null && !requestedWith.isBlank();
		if (!hasAllowedOrigin && !hasRequestedWith) {
			writeForbidden(request, response, "Missing CSRF origin or X-Requested-With header");
			return;
		}

		filterChain.doFilter(request, response);
	}

	private boolean isAllowedOrigin(String origin) {
		return corsProperties.allowedOrigins().stream()
				.anyMatch(allowed -> allowed.equalsIgnoreCase(origin));
	}

	private boolean isAllowedReferer(String referer) {
		try {
			URI uri = URI.create(referer);
			String portSuffix = uri.getPort() != -1 ? ":" + uri.getPort() : "";
			String refererOrigin = uri.getScheme() + "://" + uri.getHost() + portSuffix;
			return isAllowedOrigin(refererOrigin);
		} catch (IllegalArgumentException ex) {
			return false;
		}
	}

	private void writeForbidden(
			HttpServletRequest request,
			HttpServletResponse response,
			String message) throws IOException {
		response.setStatus(HttpStatus.FORBIDDEN.value());
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		ErrorResponse body = ErrorResponse.of(
				HttpStatus.FORBIDDEN,
				message,
				request.getRequestURI(),
				null,
				dateTimeUtil.nowUtc());
		response.getWriter().write(objectMapper.writeValueAsString(body));
	}
}
