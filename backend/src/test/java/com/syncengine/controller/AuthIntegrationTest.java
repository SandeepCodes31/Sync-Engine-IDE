package com.syncengine.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.constants.ApiConstants;
import com.syncengine.model.RefreshToken;
import com.syncengine.model.User;
import com.syncengine.repository.RefreshTokenRepository;
import com.syncengine.repository.UserRepository;
import com.syncengine.service.TokenService;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@ActiveProfiles("test")
class AuthIntegrationTest {

	private static final String ALLOWED_ORIGIN = "http://localhost:5173";
	private static final String REFRESH_COOKIE_NAME = "sync_refresh_token";

	@Autowired
	private WebApplicationContext webApplicationContext;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private RefreshTokenRepository refreshTokenRepository;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private TokenService tokenService;

	@Autowired
	private ObjectMapper objectMapper;

	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();
		refreshTokenRepository.deleteAll();
		userRepository.deleteAll();
	}

	@Test
	void registersUserWithNormalizedFieldsAndHashedPassword() throws Exception {
		String body = """
				{
				  "username": "  Dev_User01 ",
				  "email": "  Dev.User@Example.COM  ",
				  "password": "StrongPassword123",
				  "confirmPassword": "StrongPassword123"
				}
				""";

		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.data.id").isNotEmpty())
				.andExpect(jsonPath("$.data.username").value("dev_user01"))
				.andExpect(jsonPath("$.data.email").value("dev.user@example.com"))
				.andExpect(jsonPath("$.data.createdAt").isNotEmpty())
				.andExpect(jsonPath("$.data.passwordHash").doesNotExist())
				.andExpect(content().string(not(containsString("StrongPassword123"))));

		User saved = userRepository.findByEmail("dev.user@example.com").orElseThrow();
		assertThat(saved.getUsername()).isEqualTo("dev_user01");
		assertThat(saved.getPasswordHash()).isNotEqualTo("StrongPassword123");
		assertThat(passwordEncoder.matches("StrongPassword123", saved.getPasswordHash())).isTrue();
	}

	@Test
	void rejectsInvalidRegistrationInputs() throws Exception {
		String invalidBody = """
				{
				  "username": "a!",
				  "email": "not-an-email",
				  "password": "short"
				}
				""";

		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content(invalidBody))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.validationErrors.username").isNotEmpty())
				.andExpect(jsonPath("$.validationErrors.email").isNotEmpty())
				.andExpect(jsonPath("$.validationErrors.password").isNotEmpty());
	}

	@Test
	void rejectsDuplicateEmailAndDuplicateUsername() throws Exception {
		registerUser("alice_dev", "alice@example.com", "Password1234");

		String duplicateEmail = """
				{
				  "username": "alice_other",
				  "email": "ALICE@EXAMPLE.COM",
				  "password": "Password1234"
				}
				""";

		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content(duplicateEmail))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.success").value(false));

		String duplicateUsername = """
				{
				  "username": "ALICE_DEV",
				  "email": "alice2@example.com",
				  "password": "Password1234"
				}
				""";

		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content(duplicateUsername))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.success").value(false));
	}

	@Test
	void loginIssuesAccessTokenAndHttpOnlyHashedRefreshCookie() throws Exception {
		registerUser("bob_dev", "bob@example.com", "SecretPass123");

		String loginBody = """
				{
				  "email": "  BOB@Example.com ",
				  "password": "SecretPass123"
				}
				""";

		MvcResult result = mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content(loginBody))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.data.accessToken").isNotEmpty())
				.andExpect(jsonPath("$.data.tokenType").value("Bearer"))
				.andExpect(jsonPath("$.data.expiresIn").value(900))
				.andExpect(jsonPath("$.data.user.username").value("bob_dev"))
				.andExpect(jsonPath("$.data.user.passwordHash").doesNotExist())
				.andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("HttpOnly")))
				.andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("SameSite=Lax")))
				.andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Path=/api/v1/auth")))
				.andReturn();

		Cookie refreshCookie = result.getResponse().getCookie(REFRESH_COOKIE_NAME);
		assertThat(refreshCookie).isNotNull();
		assertThat(refreshCookie.isHttpOnly()).isTrue();

		List<RefreshToken> storedTokens = refreshTokenRepository.findAll();
		assertThat(storedTokens).hasSize(1);
		assertThat(storedTokens.get(0).getTokenHash()).isNotEqualTo(refreshCookie.getValue());
		assertThat(storedTokens.get(0).getTokenHash())
				.isEqualTo(tokenService.hashToken(refreshCookie.getValue()));
	}

	@Test
	void loginReturnsUniformUnauthorizedForWrongPasswordAndUnknownEmail() throws Exception {
		registerUser("carol_dev", "carol@example.com", "CorrectPass123");

		String wrongPassword = """
				{
				  "email": "carol@example.com",
				  "password": "WrongPassword123"
				}
				""";
		String unknownEmail = """
				{
				  "email": "nobody@example.com",
				  "password": "WrongPassword123"
				}
				""";

		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content(wrongPassword))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.message").value("Invalid email or password"));

		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content(unknownEmail))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.message").value("Invalid email or password"));
	}

	@Test
	void meEndpointRequiresValidJwtAndReturnsCurrentUser() throws Exception {
		mockMvc.perform(get(ApiConstants.AUTH_BASE_PATH + "/me"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.success").value(false));

		mockMvc.perform(get(ApiConstants.AUTH_BASE_PATH + "/me")
						.header(HttpHeaders.AUTHORIZATION, "Bearer invalid.jwt.token"))
				.andExpect(status().isUnauthorized());

		mockMvc.perform(get("/api/v1/workspaces/protected-check"))
				.andExpect(status().isUnauthorized());

		registerUser("dana_dev", "dana@example.com", "DanaSecret123");
		MvcResult loginResult = loginUser("dana@example.com", "DanaSecret123");
		String accessToken = extractAccessToken(loginResult);

		mockMvc.perform(get(ApiConstants.AUTH_BASE_PATH + "/me")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.data.username").value("dana_dev"))
				.andExpect(jsonPath("$.data.email").value("dana@example.com"))
				.andExpect(jsonPath("$.data.passwordHash").doesNotExist());
	}

	@Test
	void refreshRotatesTokenInvalidatesOldTokenAndBlocksReuse() throws Exception {
		registerUser("evan_dev", "evan@example.com", "EvanSecret123");
		MvcResult loginResult = loginUser("evan@example.com", "EvanSecret123");
		Cookie firstCookie = loginResult.getResponse().getCookie(REFRESH_COOKIE_NAME);
		assertThat(firstCookie).isNotNull();

		MvcResult refreshResult = mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/refresh")
						.cookie(firstCookie)
						.header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
						.header("X-Requested-With", "XMLHttpRequest"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.accessToken").isNotEmpty())
				.andReturn();

		Cookie rotatedCookie = refreshResult.getResponse().getCookie(REFRESH_COOKIE_NAME);
		assertThat(rotatedCookie).isNotNull();
		assertThat(rotatedCookie.getValue()).isNotEqualTo(firstCookie.getValue());

		// Old token is revoked; reusing it must fail and invalidate active tokens
		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/refresh")
						.cookie(firstCookie)
						.header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
						.header("X-Requested-With", "XMLHttpRequest"))
				.andExpect(status().isUnauthorized())
				.andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

		// Subsequent refresh with the rotated token must also fail due to reuse detection
		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/refresh")
						.cookie(rotatedCookie)
						.header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
						.header("X-Requested-With", "XMLHttpRequest"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void rejectsExpiredRefreshTokenAndClearsCookie() throws Exception {
		registerUser("frank_dev", "frank@example.com", "FrankSecret123");
		User user = userRepository.findByEmail("frank@example.com").orElseThrow();

		String expiredRawToken = "expired-raw-token-value-123456";
		RefreshToken expiredEntity = new RefreshToken(
				tokenService.hashToken(expiredRawToken),
				user.getId(),
				Instant.now().minusSeconds(60),
				false,
				null,
				Instant.now().minusSeconds(120));
		refreshTokenRepository.save(expiredEntity);

		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/refresh")
						.cookie(new Cookie(REFRESH_COOKIE_NAME, expiredRawToken))
						.header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
						.header("X-Requested-With", "XMLHttpRequest"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.message").value("Refresh token has expired"))
				.andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));
	}

	@Test
	void logoutRevokesRefreshTokenAndIsIdempotent() throws Exception {
		registerUser("grace_dev", "grace@example.com", "GraceSecret123");
		MvcResult loginResult = loginUser("grace@example.com", "GraceSecret123");
		Cookie refreshCookie = loginResult.getResponse().getCookie(REFRESH_COOKIE_NAME);
		assertThat(refreshCookie).isNotNull();

		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/logout")
						.cookie(refreshCookie)
						.header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
						.header("X-Requested-With", "XMLHttpRequest"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

		// Refresh after logout must fail
		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/refresh")
						.cookie(refreshCookie)
						.header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
						.header("X-Requested-With", "XMLHttpRequest"))
				.andExpect(status().isUnauthorized());

		// Repeated logout must succeed cleanly
		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/logout")
						.header(HttpHeaders.ORIGIN, ALLOWED_ORIGIN)
						.header("X-Requested-With", "XMLHttpRequest"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true));
	}

	@Test
	void csrfProtectionBlocksDisallowedOriginAndMissingHeaders() throws Exception {
		registerUser("hank_dev", "hank@example.com", "HankSecret123");
		MvcResult loginResult = loginUser("hank@example.com", "HankSecret123");
		Cookie refreshCookie = loginResult.getResponse().getCookie(REFRESH_COOKIE_NAME);
		assertThat(refreshCookie).isNotNull();

		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/refresh")
						.cookie(refreshCookie)
						.header(HttpHeaders.ORIGIN, "https://evil.example.com")
						.header("X-Requested-With", "XMLHttpRequest"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.success").value(false));

		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/logout")
						.cookie(refreshCookie))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.success").value(false));
	}

	private void registerUser(String username, String email, String password) throws Exception {
		String payload = objectMapper.writeValueAsString(
				new java.util.LinkedHashMap<String, String>() {{
					put("username", username);
					put("email", email);
					put("password", password);
				}});

		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content(payload))
				.andExpect(status().isCreated());
	}

	private MvcResult loginUser(String email, String password) throws Exception {
		String payload = objectMapper.writeValueAsString(
				new java.util.LinkedHashMap<String, String>() {{
					put("email", email);
					put("password", password);
				}});

		return mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content(payload))
				.andExpect(status().isOk())
				.andReturn();
	}

	private String extractAccessToken(MvcResult result) throws Exception {
		JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
		return root.get("data").get("accessToken").asString();
	}
}
