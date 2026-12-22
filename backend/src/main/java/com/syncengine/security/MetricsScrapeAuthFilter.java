package com.syncengine.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates internal Prometheus/monitoring scrapers against {@code /actuator/prometheus} and
 * {@code /actuator/metrics/**} using a constant-time comparison against {@code METRICS_SCRAPE_TOKEN}
 * when configured, without exposing monitoring endpoints publicly.
 */
@Component
public class MetricsScrapeAuthFilter extends OncePerRequestFilter {

	private final byte[] expectedTokenBytes;

	public MetricsScrapeAuthFilter(
			@Value("${app.monitoring.scrape-token:}") String scrapeToken) {
		this.expectedTokenBytes = (scrapeToken != null && !scrapeToken.isBlank())
				? scrapeToken.trim().getBytes(StandardCharsets.UTF_8)
				: null;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		if (expectedTokenBytes == null) {
			return true;
		}
		String uri = request.getRequestURI();
		return uri == null || (!uri.equals("/actuator/prometheus") && !uri.startsWith("/actuator/metrics"));
	}

	@Override
	protected void doFilterInternal(
			HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain) throws ServletException, IOException {
		String candidate = extractCandidateToken(request);
		if (candidate != null
				&& MessageDigest.isEqual(expectedTokenBytes, candidate.getBytes(StandardCharsets.UTF_8))
				&& SecurityContextHolder.getContext().getAuthentication() == null) {
			var auth = new UsernamePasswordAuthenticationToken(
					"prometheus-scraper",
					null,
					List.of(new SimpleGrantedAuthority("ROLE_METRICS")));
			SecurityContextHolder.getContext().setAuthentication(auth);
		}
		filterChain.doFilter(request, response);
	}

	private static String extractCandidateToken(HttpServletRequest request) {
		String header = request.getHeader("X-Metrics-Token");
		if (header != null && !header.isBlank()) {
			return header.trim();
		}
		String authHeader = request.getHeader("Authorization");
		if (authHeader != null && authHeader.startsWith("Bearer ")) {
			return authHeader.substring(7).trim();
		}
		return null;
	}
}
