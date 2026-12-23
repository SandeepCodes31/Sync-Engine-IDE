package com.syncengine.sandboxrunner.security;

import com.syncengine.sandboxrunner.config.SandboxRunnerProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Enforces constant-time Bearer token authentication for all {@code /v1/sandbox/**} endpoints
 * so the execution runner never accepts unauthenticated remote container execution requests.
 */
@Component
public class BearerTokenAuthFilter extends OncePerRequestFilter implements InitializingBean {

	private static final int MIN_AUTH_TOKEN_LENGTH = 24;
	private static final String BEARER_PREFIX = "Bearer ";

	private final SandboxRunnerProperties properties;
	private final Environment environment;
	private byte[] expectedTokenBytes;

	public BearerTokenAuthFilter(SandboxRunnerProperties properties, Environment environment) {
		this.properties = properties;
		this.environment = environment;
	}

	@Override
	public void afterPropertiesSet() {
		String raw = properties.authToken() == null ? "" : properties.authToken().trim();
		boolean testProfile = environment != null
				&& Arrays.stream(environment.getActiveProfiles()).anyMatch(p -> "test".equalsIgnoreCase(p));
		if (raw.length() < MIN_AUTH_TOKEN_LENGTH) {
			if (!testProfile) {
				throw new IllegalStateException(
						"SANDBOX_AUTH_TOKEN must be configured with at least "
								+ MIN_AUTH_TOKEN_LENGTH + " characters");
			}
			this.expectedTokenBytes = raw.getBytes(StandardCharsets.UTF_8);
			return;
		}
		this.expectedTokenBytes = raw.getBytes(StandardCharsets.UTF_8);
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		String uri = request.getRequestURI();
		return uri != null && uri.startsWith("/actuator/health");
	}

	@Override
	protected void doFilterInternal(
			HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain) throws ServletException, IOException {
		String authHeader = request.getHeader("Authorization");
		String candidate = (authHeader != null && authHeader.startsWith(BEARER_PREFIX))
				? authHeader.substring(BEARER_PREFIX.length()).trim()
				: null;

		if (expectedTokenBytes == null
				|| expectedTokenBytes.length == 0
				|| candidate == null
				|| candidate.isEmpty()
				|| !MessageDigest.isEqual(expectedTokenBytes, candidate.getBytes(StandardCharsets.UTF_8))) {
			response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
			response.setContentType(MediaType.APPLICATION_JSON_VALUE);
			response.getWriter().write("{\"error\":\"Unauthorized sandbox runner request\"}");
			return;
		}

		filterChain.doFilter(request, response);
	}
}
