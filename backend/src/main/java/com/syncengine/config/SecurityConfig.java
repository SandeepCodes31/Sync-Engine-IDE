package com.syncengine.config;

import com.syncengine.constants.ApiConstants;
import com.syncengine.exception.ErrorResponse;
import com.syncengine.security.JwtAuthenticationFilter;
import com.syncengine.security.MetricsScrapeAuthFilter;
import com.syncengine.security.OriginCsrfProtectionFilter;
import com.syncengine.security.RequestCorrelationFilter;
import com.syncengine.util.DateTimeUtil;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.web.filter.CorsFilter;
import tools.jackson.databind.ObjectMapper;

@Configuration
public class SecurityConfig {

	private final JwtAuthenticationFilter jwtAuthenticationFilter;
	private final MetricsScrapeAuthFilter metricsScrapeAuthFilter;
	private final OriginCsrfProtectionFilter originCsrfProtectionFilter;
	private final RequestCorrelationFilter requestCorrelationFilter;
	private final ObjectMapper objectMapper;
	private final DateTimeUtil dateTimeUtil;

	public SecurityConfig(
			JwtAuthenticationFilter jwtAuthenticationFilter,
			MetricsScrapeAuthFilter metricsScrapeAuthFilter,
			OriginCsrfProtectionFilter originCsrfProtectionFilter,
			RequestCorrelationFilter requestCorrelationFilter,
			ObjectMapper objectMapper,
			DateTimeUtil dateTimeUtil) {
		this.jwtAuthenticationFilter = jwtAuthenticationFilter;
		this.metricsScrapeAuthFilter = metricsScrapeAuthFilter;
		this.originCsrfProtectionFilter = originCsrfProtectionFilter;
		this.requestCorrelationFilter = requestCorrelationFilter;
		this.objectMapper = objectMapper;
		this.dateTimeUtil = dateTimeUtil;
	}

	@Bean
	public FilterRegistrationBean<RequestCorrelationFilter> disableStandaloneCorrelationFilterRegistration(
			RequestCorrelationFilter filter) {
		FilterRegistrationBean<RequestCorrelationFilter> reg = new FilterRegistrationBean<>(filter);
		reg.setEnabled(false);
		return reg;
	}

	@Bean
	public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		/*
		 * Stateless Bearer JWT APIs do not rely on session cookies and are immune to CSRF.
		 * Cookie-authenticated endpoints (/api/v1/auth/refresh and /api/v1/auth/logout) are
		 * protected via SameSite HttpOnly cookies plus OriginCsrfProtectionFilter.
		 */
		http
				.cors(Customizer.withDefaults())
				.csrf(AbstractHttpConfigurer::disable)
				.headers(headers -> headers
						.contentTypeOptions(Customizer.withDefaults())
						.frameOptions(frame -> frame.deny())
						.referrerPolicy(referrer -> referrer.policy(
								ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
						.contentSecurityPolicy(csp -> csp.policyDirectives(
								"default-src 'self'; frame-ancestors 'none'; object-src 'none'; base-uri 'self'; form-action 'self'"))
						.httpStrictTransportSecurity(hsts -> hsts
								.includeSubDomains(true)
								.maxAgeInSeconds(31_536_000L))
						.addHeaderWriter(new StaticHeadersWriter(
								"Permissions-Policy", "camera=(), microphone=(), geolocation=()")))
				.sessionManagement(session ->
						session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.exceptionHandling(exceptions -> exceptions
						.authenticationEntryPoint((request, response, authException) ->
								writeSecurityError(
										response,
										HttpStatus.UNAUTHORIZED,
										"Authentication is required",
										request.getRequestURI()))
						.accessDeniedHandler((request, response, accessDeniedException) ->
								writeSecurityError(
										response,
										HttpStatus.FORBIDDEN,
										"Access denied",
										request.getRequestURI())))
				.authorizeHttpRequests(auth -> auth
						.requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
						.requestMatchers(HttpMethod.GET, ApiConstants.API_V1_BASE + "/profile-photos/*").permitAll()
						.requestMatchers(HttpMethod.GET, ApiConstants.API_V1_BASE + "/invitations/resolve").permitAll()
						.requestMatchers(
								ApiConstants.AUTH_BASE_PATH + "/register",
								ApiConstants.AUTH_BASE_PATH + "/login",
								ApiConstants.AUTH_BASE_PATH + "/refresh",
								ApiConstants.AUTH_BASE_PATH + "/logout",
								ApiConstants.SYSTEM_BASE_PATH + "/status",
								"/actuator/health",
								"/actuator/health/**",
								"/actuator/info",
								"/ws")
						.permitAll()
						.anyRequest()
						.authenticated())
				.addFilterBefore(originCsrfProtectionFilter, CorsFilter.class)
				.addFilterBefore(requestCorrelationFilter, OriginCsrfProtectionFilter.class)
				.addFilterBefore(metricsScrapeAuthFilter, UsernamePasswordAuthenticationFilter.class)
				.addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

		return http.build();
	}

	@Bean
	public PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder();
	}

	@Bean
	public AuthenticationManager authenticationManager(
			AuthenticationConfiguration authenticationConfiguration) throws Exception {
		return authenticationConfiguration.getAuthenticationManager();
	}

	private void writeSecurityError(
			HttpServletResponse response,
			HttpStatus status,
			String message,
			String path) throws IOException {
		response.setStatus(status.value());
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		ErrorResponse body = ErrorResponse.of(status, message, path, null, dateTimeUtil.nowUtc());
		response.getWriter().write(objectMapper.writeValueAsString(body));
	}
}
