package com.syncengine.deployment;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.config.CookieProperties;
import com.syncengine.config.CorsProperties;
import com.syncengine.config.ProdConfigurationValidator;
import com.syncengine.model.User;
import com.syncengine.repository.UserRepository;
import com.syncengine.security.JwtService;
import com.syncengine.security.RequestCorrelationFilter;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * Verifies Phase 20 production readiness controls: Actuator liveness/readiness probes,
 * dependency health isolation, protected Prometheus scraping, request correlation headers,
 * and fail-fast production configuration validation.
 */
@SpringBootTest(properties = {
		"app.monitoring.scrape-token=phase20-test-metrics-token"
})
@AutoConfigureMetrics
@ActiveProfiles("test")
class Phase20ProductionReadinessTest {

	@Autowired
	private WebApplicationContext webApplicationContext;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private JwtService jwtService;

	private MockMvc mockMvc;
	private String jwt;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();
		userRepository.deleteAll();
		Instant now = Instant.now();
		User u = userRepository.save(new User("ops_user", "ops@example.com", "hash", now, now, true));
		jwt = jwtService.generateAccessToken(u);
	}

	@Test
	void exposesLivenessReadinessProbesAndAuthorizedComponentDetailsWithoutSecrets() throws Exception {
		mockMvc.perform(get("/actuator/health/liveness"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"));

		mockMvc.perform(get("/actuator/health/readiness"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"));

		// Unauthenticated aggregate health hides internal component breakdown
		mockMvc.perform(get("/actuator/health"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"))
				.andExpect(jsonPath("$.components").doesNotExist());

		// Authenticated health check reports core and optional dependency indicators safely
		mockMvc.perform(get("/actuator/health")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"))
				.andExpect(jsonPath("$.components.mongo.status").value("UP"))
				.andExpect(jsonPath("$.components.distributedCommunication.status").value("UP"))
				.andExpect(jsonPath("$.components.executionSandbox").exists());
	}

	@Test
	void protectsPrometheusMetricsWithScrapeTokenAndPropagatesRequestCorrelationId() throws Exception {
		mockMvc.perform(get("/actuator/prometheus"))
				.andExpect(status().isUnauthorized());

		mockMvc.perform(get("/actuator/prometheus")
						.header("X-Metrics-Token", "wrong-token"))
				.andExpect(status().isUnauthorized());

		mockMvc.perform(get("/actuator/prometheus")
						.header("X-Metrics-Token", "phase20-test-metrics-token")
						.header(RequestCorrelationFilter.HEADER_NAME, "trace-phase20-req"))
				.andExpect(status().isOk())
				.andExpect(header().string(RequestCorrelationFilter.HEADER_NAME, "trace-phase20-req"))
				.andExpect(content().string(containsString("sync_engine_ws_active_connections")))
				.andExpect(content().string(containsString("sync_engine_crdt_ops_applied_total")))
				.andExpect(content().string(not(containsString("JWT_SECRET"))))
				.andExpect(content().string(not(containsString("MONGODB_URI"))));
	}

	@Test
	void rejectsInvalidProductionConfigurationAtStartup() {
		CookieProperties secureCookie = new CookieProperties("sync_refresh_token", true, "Lax", "/api/v1/auth");
		CookieProperties insecureCookie = new CookieProperties("sync_refresh_token", false, "Lax", "/api/v1/auth");
		CorsProperties httpsOrigin = new CorsProperties(List.of("https://sync.example.com"));

		assertThatThrownBy(() -> new ProdConfigurationValidator(
				"mongodb+srv://<username>:<password>@cluster.mongodb.net/db", httpsOrigin, secureCookie)
				.afterPropertiesSet())
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("MONGODB_URI");

		assertThatThrownBy(() -> new ProdConfigurationValidator(
				"mongodb+srv://realuser:realpass@cluster.mongodb.net/sync_engine", httpsOrigin, insecureCookie)
				.afterPropertiesSet())
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("COOKIE_SECURE");
	}
}
