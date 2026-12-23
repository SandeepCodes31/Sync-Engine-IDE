package com.syncengine.sharing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import com.syncengine.email.BrevoEmailService;
import com.syncengine.email.BrevoProperties;
import com.syncengine.email.EmailSendResult;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.notification.repository.NotificationRepository;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import com.syncengine.sharing.model.WorkspaceInvitationEntity;
import com.syncengine.sharing.model.WorkspaceInvitationStatus;
import com.syncengine.sharing.model.WorkspaceInvitationType;
import com.syncengine.sharing.repository.WorkspaceInvitationRepository;
import com.syncengine.sharing.service.InvitationTokenHelper;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Verifies Brevo email client behavior, unregistered email invitations, resend & revoke,
 * single-use & shareable link token hashing, auth enforcement, and direct sharing by username/ID.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class WorkspaceSharingEmailAndLinksTest {

	private static final Pattern TOKEN_URL_PATTERN = Pattern.compile("token=([^&\"\\s<]+)");

	@Autowired
	private WebApplicationContext webApplicationContext;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	@Autowired
	private WorkspaceInvitationRepository invitationRepository;

	@Autowired
	private NotificationRepository notificationRepository;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoBean
	private com.syncengine.email.EmailService emailService;

	private MockMvc mockMvc;
	private User ownerUser;
	private User registeredCollab;
	private User thirdUser;
	private String ownerJwt;
	private String collabJwt;
	private String thirdJwt;
	private Workspace workspace;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();

		notificationRepository.deleteAll();
		invitationRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();

		Instant now = Instant.now();
		ownerUser = userRepository.save(new User("link_owner", "link_owner@example.com", "hash", now, now, true));
		registeredCollab = userRepository.save(new User("link_collab", "link_collab@example.com", "hash", now, now, true));
		thirdUser = userRepository.save(new User("link_third", "link_third@example.com", "hash", now, now, true));

		ownerJwt = jwtService.generateAccessToken(ownerUser);
		collabJwt = jwtService.generateAccessToken(registeredCollab);
		thirdJwt = jwtService.generateAccessToken(thirdUser);

		workspace = workspaceRepository.save(new Workspace(
				"Collab Email Lab",
				"Workspace sharing & email tests",
				ownerUser.getId(),
				List.of(new WorkspaceMember(
						ownerUser.getId(),
						ownerUser.getUsername(),
						ownerUser.getEmail(),
						WorkspaceRole.OWNER,
						now)),
				now,
				now));

		Mockito.reset(emailService);
	}

	@Test
	void brevoEmailServiceSendsV3PayloadAndHandlesErrorsWithoutLeakingKey() throws Exception {
		AtomicReference<String> capturedApiKey = new AtomicReference<>();
		AtomicReference<String> capturedBody = new AtomicReference<>();
		AtomicInteger statusToReturn = new AtomicInteger(201);
		AtomicReference<String> responseBody = new AtomicReference<>("{\"messageId\":\"<brevo-msg-42>\"}");

		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/v3/smtp/email", exchange -> {
			capturedApiKey.set(exchange.getRequestHeaders().getFirst("api-key"));
			capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			byte[] out = responseBody.get().getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(statusToReturn.get(), out.length);
			try (OutputStream os = exchange.getResponseBody()) {
				os.write(out);
			}
		});
		server.start();
		try {
			String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
			BrevoProperties props = new BrevoProperties(
					true,
					"super-secret-brevo-key-value",
					baseUrl,
					"noreply@verified-sync.dev",
					"Sync Engine",
					"https://sync-engine-ide.vercel.app",
					2000,
					3000);
			BrevoEmailService client = new BrevoEmailService(props, objectMapper);

			EmailSendResult ok = client.sendEmail(
					"invitee@external.com",
					null,
					"You've been invited",
					"<p>Hello</p>",
					"Hello");
			assertThat(ok.sent()).isTrue();
			assertThat(ok.messageId()).isEqualTo("<brevo-msg-42>");
			assertThat(capturedApiKey.get()).isEqualTo("super-secret-brevo-key-value");
			assertThat(capturedBody.get()).contains("noreply@verified-sync.dev");
			assertThat(capturedBody.get()).contains("invitee@external.com");

			statusToReturn.set(401);
			responseBody.set("{\"message\":\"Key not found\"}");
			EmailSendResult unauth = client.sendEmail("a@b.com", null, "Sub", "<p>Hi</p>", "Hi");
			assertThat(unauth.sent()).isFalse();
			assertThat(unauth.deliveryStatus()).isEqualTo("FAILED");
			assertThat(unauth.errorMessage()).contains("401");
			assertThat(unauth.errorMessage()).doesNotContain("super-secret-brevo-key-value");

			statusToReturn.set(429);
			responseBody.set("{\"message\":\"Too many requests\"}");
			EmailSendResult rateLimited = client.sendEmail("a@b.com", null, "Sub", "<p>Hi</p>", "Hi");
			assertThat(rateLimited.sent()).isFalse();
			assertThat(rateLimited.retryable()).isTrue();
		} finally {
			server.stop(0);
		}
	}

	@Test
	void supportsUnregisteredEmailInvitationsResendRevokeFailureHandlingAndSingleUseTokenAcceptance()
			throws Exception {
		AtomicReference<String> deliveredHtml = new AtomicReference<>();
		Mockito.when(emailService.sendEmail(
						Mockito.eq("new_dev@outside.io"),
						Mockito.any(),
						Mockito.anyString(),
						Mockito.anyString(),
						Mockito.anyString()))
				.thenAnswer(inv -> {
					deliveredHtml.set(inv.getArgument(3));
					return EmailSendResult.ok("<msg-unreg-1>");
				});

		// Owner invites an UNREGISTERED email address -> creates PENDING invite & sends Brevo CTA
		MvcResult createdResult = mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"New_Dev@outside.io\",\"role\":\"MEMBER\",\"personalMessage\":\"Welcome aboard!\"}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.invitationType").value("EMAIL"))
				.andExpect(jsonPath("$.data.inviteeEmail").value("new_dev@outside.io"))
				.andExpect(jsonPath("$.data.status").value("PENDING"))
				.andExpect(jsonPath("$.data.emailSent").value(true))
				.andReturn();

		String invitationId = objectMapper.readTree(createdResult.getResponse().getContentAsString())
				.path("data").path("id").asText();

		// Duplicate active invite to same unregistered email is blocked (409)
		mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"new_dev@outside.io\",\"role\":\"VIEWER\"}"))
				.andExpect(status().isConflict());

		// Extract raw token from dispatched email & verify MongoDB stored ONLY SHA-256 hash
		Matcher matcher = TOKEN_URL_PATTERN.matcher(deliveredHtml.get());
		assertThat(matcher.find()).isTrue();
		String firstRawToken = matcher.group(1);

		WorkspaceInvitationEntity stored = invitationRepository.findById(invitationId).orElseThrow();
		assertThat(stored.getTokenHash()).isEqualTo(InvitationTokenHelper.sha256Hex(firstRawToken));
		assertThat(stored.getTokenHash()).isNotEqualTo(firstRawToken);
		assertThat(workspaceRepository.findById(workspace.getId()).orElseThrow().getMembers()).hasSize(1);

		// Public preview works without auth without exposing private data
		mockMvc.perform(get("/api/v1/invitations/resolve").param("token", firstRawToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.valid").value(true))
				.andExpect(jsonPath("$.data.workspaceName").value("Collab Email Lab"))
				.andExpect(jsonPath("$.data.requiresEmailMatch").value(true))
				.andExpect(jsonPath("$.data.maskedInviteeEmail").value("ne***@outside.io"));

		// Wrong authenticated user cannot consume another email's targeted invite (403)
		mockMvc.perform(post("/api/v1/invitations/accept-token")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + collabJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"token\":\"" + firstRawToken + "\"}"))
				.andExpect(status().isForbidden());

		// Resend rotates token hash cleanly (invalidating previous token)
		AtomicReference<String> resentHtml = new AtomicReference<>();
		Mockito.when(emailService.sendEmail(
						Mockito.eq("new_dev@outside.io"),
						Mockito.any(),
						Mockito.anyString(),
						Mockito.anyString(),
						Mockito.anyString()))
				.thenAnswer(inv -> {
					resentHtml.set(inv.getArgument(3));
					return EmailSendResult.ok("<msg-unreg-2>");
				});

		mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations/" + invitationId + "/resend")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.resendCount").value(1))
				.andExpect(jsonPath("$.data.emailSent").value(true));

		Matcher resentMatcher = TOKEN_URL_PATTERN.matcher(resentHtml.get());
		assertThat(resentMatcher.find()).isTrue();
		String secondRawToken = resentMatcher.group(1);
		assertThat(secondRawToken).isNotEqualTo(firstRawToken);

		// Intended invitee registers with new_dev@outside.io -> sees pending invite & accepts via token!
		Instant now = Instant.now();
		User newlyRegistered = userRepository.save(
				new User("new_dev_user", "new_dev@outside.io", "hash", now, now, true));
		String newDevJwt = jwtService.generateAccessToken(newlyRegistered);

		mockMvc.perform(get("/api/v1/invitations")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + newDevJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data", hasSize(1)))
				.andExpect(jsonPath("$.data[0].id").value(invitationId));

		mockMvc.perform(post("/api/v1/invitations/accept-token")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + newDevJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"token\":\"" + secondRawToken + "\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.workspaceId").value(workspace.getId()))
				.andExpect(jsonPath("$.data.role").value("MEMBER"))
				.andExpect(jsonPath("$.data.alreadyMember").value(false));

		// Single-use token reuse is blocked cleanly (409)
		mockMvc.perform(post("/api/v1/invitations/accept-token")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + newDevJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"token\":\"" + secondRawToken + "\"}"))
				.andExpect(status().isConflict());

		// If Brevo fails, invitation never marks emailSent=true
		Mockito.when(emailService.sendEmail(
						Mockito.eq("broken@outside.io"),
						Mockito.any(),
						Mockito.anyString(),
						Mockito.anyString(),
						Mockito.anyString()))
				.thenReturn(EmailSendResult.failed("FAILED", "Brevo rejected sender", false));

		MvcResult failedEmailRes = mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitations")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"broken@outside.io\",\"role\":\"VIEWER\"}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.emailSent").value(false))
				.andExpect(jsonPath("$.data.emailDeliveryStatus").value("FAILED"))
				.andReturn();

		String failedId = objectMapper.readTree(failedEmailRes.getResponse().getContentAsString())
				.path("data").path("id").asText();
		// Owner can revoke unregistered email invite cleanly (no NPE when inviteeUserId is null)
		mockMvc.perform(delete("/api/v1/workspaces/" + workspace.getId() + "/invitations/" + failedId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.status").value("REVOKED"));
	}

	@Test
	void supportsShareableInvitationLinksRegenerationRevocationAndDirectUsernameSharing()
			throws Exception {
		// Unregistered email returns clear 404 suggestion when trying direct share
		mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/members")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"missing_person@outside.io\",\"role\":\"MEMBER\"}"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.message").value("No registered account found. You can invite this person by email."));

		// Direct share by username identifier works cleanly
		mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/members")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"identifier\":\"link_collab\",\"role\":\"VIEWER\"}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.username").value("link_collab"))
				.andExpect(jsonPath("$.data.role").value("VIEWER"));

		// Owner generates a shareable link
		MvcResult linkRes = mockMvc.perform(post("/api/v1/workspaces/" + workspace.getId() + "/invitation-links")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"role\":\"MEMBER\",\"expiresInHours\":24}"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.invitation.invitationType").value("LINK"))
				.andExpect(jsonPath("$.data.invitation.reusable").value(true))
				.andReturn();

		JsonNode linkData = objectMapper.readTree(linkRes.getResponse().getContentAsString()).path("data");
		String linkId = linkData.path("invitation").path("id").asText();
		String inviteUrl = linkData.path("inviteUrl").asText();
		Matcher urlMatcher = TOKEN_URL_PATTERN.matcher(inviteUrl);
		assertThat(urlMatcher.find()).isTrue();
		String rawLinkToken = urlMatcher.group(1);

		// Unauthenticated accept fails (401)
		mockMvc.perform(post("/api/v1/invitations/accept-token")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"token\":\"" + rawLinkToken + "\"}"))
				.andExpect(status().isUnauthorized());

		// Existing member opening link gets alreadyMember=true cleanly
		mockMvc.perform(post("/api/v1/invitations/accept-token")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + collabJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"token\":\"" + rawLinkToken + "\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.alreadyMember").value(true));

		// Third user joins cleanly via link
		mockMvc.perform(post("/api/v1/invitations/accept-token")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + thirdJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"token\":\"" + rawLinkToken + "\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.alreadyMember").value(false))
				.andExpect(jsonPath("$.data.role").value("MEMBER"));

		// Regenerate link -> invalidates previous token immediately
		MvcResult regenRes = mockMvc.perform(
						post("/api/v1/workspaces/" + workspace.getId() + "/invitation-links/" + linkId + "/regenerate")
								.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt)
								.contentType(MediaType.APPLICATION_JSON)
								.content("{\"role\":\"VIEWER\",\"expiresInHours\":48}"))
				.andExpect(status().isOk())
				.andReturn();

		String newLinkId = objectMapper.readTree(regenRes.getResponse().getContentAsString())
				.path("data").path("invitation").path("id").asText();

		mockMvc.perform(get("/api/v1/invitations/resolve").param("token", rawLinkToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.valid").value(false))
				.andExpect(jsonPath("$.data.status").value("REVOKED"));

		// Revoke new link
		mockMvc.perform(delete("/api/v1/workspaces/" + workspace.getId() + "/invitation-links/" + newLinkId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerJwt))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.status").value("REVOKED"));
	}

	@Test
	void expiredLinkCannotBeAccepted() throws Exception {
		Instant now = Instant.now();
		String raw = InvitationTokenHelper.generateRawToken();
		WorkspaceInvitationEntity expiredLink = new WorkspaceInvitationEntity(
				workspace.getId(),
				workspace.getName(),
				ownerUser.getId(),
				ownerUser.getUsername(),
				null,
				null,
				null,
				WorkspaceRole.MEMBER,
				WorkspaceInvitationStatus.PENDING,
				now.minus(Duration.ofDays(10)),
				now.minus(Duration.ofHours(1)));
		expiredLink.setInvitationType(WorkspaceInvitationType.LINK);
		expiredLink.setTokenHash(InvitationTokenHelper.sha256Hex(raw));
		expiredLink.setReusable(true);
		invitationRepository.save(expiredLink);

		mockMvc.perform(get("/api/v1/invitations/resolve").param("token", raw))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.valid").value(false))
				.andExpect(jsonPath("$.data.status").value("EXPIRED"));

		mockMvc.perform(post("/api/v1/invitations/accept-token")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + thirdJwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"token\":\"" + raw + "\"}"))
				.andExpect(status().isBadRequest());
	}
}
