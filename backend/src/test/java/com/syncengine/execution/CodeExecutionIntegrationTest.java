package com.syncengine.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.constants.ApiConstants;
import com.syncengine.execution.exception.ExecutionProviderException;
import com.syncengine.execution.model.ExecutionLanguage;
import com.syncengine.execution.model.ExecutionStatus;
import com.syncengine.execution.service.ExecutionProvider;
import com.syncengine.execution.service.ExecutionProvider.ProviderExecutionRequest;
import com.syncengine.execution.service.ExecutionProvider.ProviderExecutionResult;
import com.syncengine.execution.service.ExecutionProvider.ProviderStatus;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.revision.repository.DocumentRevisionRepository;
import com.syncengine.security.JwtService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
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
 * Full Spring Boot integration tests verifying execution lifecycle, workspace permissions,
 * request size & language allowlist validation, ownership isolation, cancellation,
 * provider unavailability handling, and non-interference with workspace files & revisions.
 */
@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.MOCK,
		properties = {
				"app.execution.capability-cache-ms=1000",
				"app.execution.max-pending-per-user=2"
		})
@ActiveProfiles("test")
class CodeExecutionIntegrationTest {

	@Autowired
	private WebApplicationContext webApplicationContext;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	@Autowired
	private WorkspaceFileRepository workspaceFileRepository;

	@Autowired
	private DocumentRevisionRepository revisionRepository;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoBean
	private ExecutionProvider executionProvider;

	private MockMvc mockMvc;
	private User alice;
	private User bob;
	private User outsider;
	private Workspace workspace;
	private String fileId;
	private String jwtAlice;
	private String jwtBob;
	private String jwtOutsider;

	private static final Set<String> ALL_LANG_IDS = Set.of(
			"java", "python", "c", "cpp", "javascript", "typescript", "go", "csharp", "php", "ruby", "rust");

	@BeforeEach
	void setUp() throws Exception {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();

		revisionRepository.deleteAll();
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();

		Instant now = Instant.now();
		alice = userRepository.save(new User("exec_alice", "exec_alice@example.com", "hash", now, now, true));
		bob = userRepository.save(new User("exec_bob", "exec_bob@example.com", "hash", now, now, true));
		outsider = userRepository.save(new User("exec_outsider", "exec_outsider@example.com", "hash", now, now, true));

		jwtAlice = jwtService.generateAccessToken(alice);
		jwtBob = jwtService.generateAccessToken(bob);
		jwtOutsider = jwtService.generateAccessToken(outsider);

		workspace = workspaceRepository.save(new Workspace(
				"Phase 16 Studio",
				"OnlineCompiler Workspace",
				alice.getId(),
				List.of(
						new WorkspaceMember(alice.getId(), alice.getUsername(), alice.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(bob.getId(), bob.getUsername(), bob.getEmail(), WorkspaceRole.MEMBER, now)),
				now,
				now));

		MvcResult fileRes = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspace.getId() + "/files")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"name", "Main.java",
								"content", "public class Main {}"))))
				.andExpect(status().isCreated())
				.andReturn();
		fileId = objectMapper.readTree(fileRes.getResponse().getContentAsString())
				.path("data").path("id").asText();

		when(executionProvider.providerId()).thenReturn("onlinecompiler");
		when(executionProvider.checkHealth(anyBoolean())).thenReturn(new ProviderStatus(
				true,
				"READY",
				"OnlineCompiler execution provider is ready.",
				ALL_LANG_IDS,
				false,
				"onlinecompiler"));
	}

	@Test
	void executesAllCoreLanguagesWithStdinErrorsAndNonMutation() throws Exception {
		when(executionProvider.execute(any())).thenAnswer(inv -> {
			ProviderExecutionRequest req = inv.getArgument(0);
			if (req.sourceCode().contains("SYNTAX_ERR")) {
				return new ProviderExecutionResult(
						ExecutionStatus.COMPILATION_ERROR,
						"",
						"",
						"Main.java:1: error: ';' expected",
						1,
						25L,
						false,
						false,
						"Compilation failed.");
			}
			if (req.sourceCode().contains("RUNTIME_ERR")) {
				return new ProviderExecutionResult(
						ExecutionStatus.RUNTIME_ERROR,
						"",
						"ZeroDivisionError: division by zero",
						"",
						1,
						14L,
						false,
						false,
						"Process exited with non-zero code 1.");
			}
			if (req.sourceCode().contains("TIMEOUT_ERR")) {
				return new ProviderExecutionResult(
						ExecutionStatus.TIMEOUT,
						"",
						"",
						"",
						124,
						10000L,
						true,
						false,
						"Execution timed out.");
			}
			if (req.sourceCode().contains("RATE_LIMIT_SIM")) {
				throw new ExecutionProviderException(
						"Execution provider rate limit reached. Retry after 5 seconds.",
						HttpStatus.TOO_MANY_REQUESTS,
						true);
			}
			String in = req.stdin() != null ? req.stdin().trim() : "";
			String out = switch (req.language()) {
				case JAVA -> in.isEmpty() ? "Hello from Sync Engine!\n" : "Sum = 30\n";
				case PYTHON -> in.isEmpty() ? "PY_OK\n" : "30\n";
				case C -> "C_OK\n";
				case CPP -> "C++ execution successful\n";
				case JAVASCRIPT -> "JS_OK\n";
				default -> "OK\n";
			};
			return new ProviderExecutionResult(
					ExecutionStatus.COMPLETED, out, "", "", 0, 32L, false, false, null);
		});

		// Capabilities advertise verified OnlineCompiler languages and honest non-interactive stdin flag
		mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/capabilities?refresh=true")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.sandboxAvailable").value(true))
				.andExpect(jsonPath("$.data.sandboxStatus").value("READY"))
				.andExpect(jsonPath("$.data.interactiveStdinSupported").value(false))
				.andExpect(jsonPath("$.data.provider").value("onlinecompiler"))
				.andExpect(jsonPath("$.data.languages.length()").value(11));

		long revCountBefore = revisionRepository.count();

		// 1. Java with stdin, Python with stdin, C, C++, JavaScript
		JsonNode javaRes = submitAndAwait(jwtAlice, "java", "class Main {}", "10\n20\n");
		assertThat(javaRes.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(javaRes.path("stdout").asText()).isEqualTo("Sum = 30\n");

		assertThat(submitAndAwait(jwtAlice, "python", "print(int(input())+int(input()))", "10\n20").path("stdout").asText())
				.isEqualTo("30\n");
		assertThat(submitAndAwait(jwtAlice, "c", "int main(){return 0;}", "").path("stdout").asText())
				.isEqualTo("C_OK\n");
		assertThat(submitAndAwait(jwtAlice, "cpp", "int main(){return 0;}", "").path("stdout").asText())
				.isEqualTo("C++ execution successful\n");
		assertThat(submitAndAwait(jwtBob, "javascript", "console.log('JS_OK')", "").path("stdout").asText())
				.isEqualTo("JS_OK\n");

		// Executing code never mutates workspace document or revision history!
		assertThat(revisionRepository.count()).isEqualTo(revCountBefore);
		assertThat(workspaceFileRepository.findById(fileId).orElseThrow().getContent())
				.isEqualTo("public class Main {}");

		// 2. Compilation error, runtime error, timeout, provider exception
		JsonNode compileErr = submitAndAwait(jwtAlice, "java", "SYNTAX_ERR", "");
		assertThat(compileErr.path("status").asText()).isEqualTo("COMPILATION_ERROR");
		assertThat(compileErr.path("compileOutput").asText()).contains("error: ';' expected");

		JsonNode runtimeErr = submitAndAwait(jwtAlice, "python", "RUNTIME_ERR", "");
		assertThat(runtimeErr.path("status").asText()).isEqualTo("RUNTIME_ERROR");
		assertThat(runtimeErr.path("stderr").asText()).contains("ZeroDivisionError");

		JsonNode timeoutRes = submitAndAwait(jwtAlice, "python", "TIMEOUT_ERR", "");
		assertThat(timeoutRes.path("status").asText()).isEqualTo("TIMEOUT");
		assertThat(timeoutRes.path("timedOut").asBoolean()).isTrue();

		JsonNode rateLimitedJob = submitAndAwait(jwtAlice, "python", "RATE_LIMIT_SIM", "");
		assertThat(rateLimitedJob.path("status").asText()).isEqualTo("FAILED");
		assertThat(rateLimitedJob.path("errorMessage").asText()).contains("rate limit");
	}

	@Test
	void enforcesAuthWorkspacePermissionsLimitsOwnershipAndProviderUnavailability() throws Exception {
		// Unauthenticated -> 401
		mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/capabilities"))
				.andExpect(status().isUnauthorized());

		// Non-member workspace -> 403
		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtOutsider)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"language", "python",
								"sourceCode", "print(1)"))))
				.andExpect(status().isForbidden());

		// Unsupported language, empty source, oversized source (>100KB), oversized stdin (>32KB)
		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"language", "cobol_invalid",
								"sourceCode", "DISPLAY 1."))))
				.andExpect(status().isBadRequest());

		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"language", "python",
								"sourceCode", "   "))))
				.andExpect(status().isBadRequest());

		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"language", "python",
								"sourceCode", "a".repeat(102401)))))
				.andExpect(status().isBadRequest());

		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"language", "python",
								"sourceCode", "print(1)",
								"stdin", "x".repeat(32769)))))
				.andExpect(status().isBadRequest());

		// Execution ownership, honest mid-run stdin rejection, and cancellation
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		when(executionProvider.execute(any())).thenAnswer(inv -> {
			entered.countDown();
			release.await(5, TimeUnit.SECONDS);
			return new ProviderExecutionResult(ExecutionStatus.COMPLETED, "done", "", "", 0, 20L, false, false, null);
		});

		MvcResult subRes = mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"fileId", fileId,
								"language", "python",
								"sourceCode", "import time\ntime.sleep(2)"))))
				.andExpect(status().isAccepted())
				.andReturn();
		String execId = objectMapper.readTree(subRes.getResponse().getContentAsString())
				.path("data").path("executionId").asText();
		assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();

		// Collaborator Bob in SAME workspace cannot view, send stdin, or cancel Alice's execution -> 403 Forbidden
		mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/" + execId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtBob))
				.andExpect(status().isForbidden());
		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH + "/" + execId + "/stdin")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtBob)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"input\":\"hi\\n\",\"eof\":false}"))
				.andExpect(status().isForbidden());
		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH + "/" + execId + "/cancel")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtBob))
				.andExpect(status().isForbidden());

		// Alice trying interactive /stdin on non-interactive OnlineCompiler provider -> 400 with clear message
		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH + "/" + execId + "/stdin")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"input\":\"hi\\n\",\"eof\":false}"))
				.andExpect(status().isBadRequest());

		// Workspace history includes Alice's run for workspace members, excludes outsiders -> 403
		mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/history?workspaceId=" + workspace.getId())
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtBob))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[0].executionId").value(execId));
		mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/history?workspaceId=" + workspace.getId())
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtOutsider))
				.andExpect(status().isForbidden());

		// Alice cancels her execution
		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH + "/" + execId + "/cancel")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.status").value("CANCELLED"));
		release.countDown();

		// Provider unavailable -> capabilities false + 503 on submit
		when(executionProvider.checkHealth(anyBoolean())).thenReturn(new ProviderStatus(
				false,
				"PROVIDER_UNAVAILABLE",
				"Code execution provider API key is not configured on the backend.",
				Set.of(),
				false,
				"onlinecompiler"));
		mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/capabilities?refresh=true")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.sandboxAvailable").value(false))
				.andExpect(jsonPath("$.data.sandboxStatus").value("PROVIDER_UNAVAILABLE"));

		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"language", "python",
								"sourceCode", "print(1)"))))
				.andExpect(status().isServiceUnavailable());
	}

	@Test
	void isolatesConcurrentExecutionsBetweenUsersAndPreservesMultilineStdinVerbatim() throws Exception {
		when(executionProvider.checkHealth(anyBoolean())).thenReturn(new ProviderStatus(
				true, "READY", "Ready", ALL_LANG_IDS, false, "onlinecompiler"));
		when(executionProvider.execute(any())).thenAnswer(inv -> {
			ProviderExecutionRequest req = inv.getArgument(0);
			Thread.sleep(30L);
			return new ProviderExecutionResult(
					ExecutionStatus.COMPLETED,
					"ECHO:" + req.stdin(),
					"",
					"",
					0,
					30L,
					false,
					false,
					null);
		});

		String aliceStdin = "  Alice Example\n42\n";
		String bobStdin = "Bob Example\n99\n";

		MvcResult aliceSubmit = mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"fileId", fileId,
								"fileName", "Main.java",
								"language", "java",
								"sourceCode", "class Main {}",
								"stdin", aliceStdin))))
				.andExpect(status().isAccepted())
				.andReturn();
		MvcResult bobSubmit = mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtBob)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"fileId", fileId,
								"fileName", "Main.java",
								"language", "java",
								"sourceCode", "class Main {}",
								"stdin", bobStdin))))
				.andExpect(status().isAccepted())
				.andReturn();

		String aliceExecId = objectMapper.readTree(aliceSubmit.getResponse().getContentAsString())
				.path("data").path("executionId").asText();
		String bobExecId = objectMapper.readTree(bobSubmit.getResponse().getContentAsString())
				.path("data").path("executionId").asText();

		// Cross-user isolation: Alice cannot inspect or cancel Bob's execution
		mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/" + bobExecId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice))
				.andExpect(status().isForbidden());
		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH + "/" + bobExecId + "/cancel")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice))
				.andExpect(status().isForbidden());

		long deadline = System.currentTimeMillis() + 5000L;
		String aliceOut = null;
		String bobOut = null;
		while (System.currentTimeMillis() < deadline && (aliceOut == null || bobOut == null)) {
			if (aliceOut == null) {
				JsonNode d = objectMapper.readTree(mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/" + aliceExecId)
								.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice))
						.andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
				if ("COMPLETED".equals(d.path("status").asText())) {
					aliceOut = d.path("stdout").asText();
				}
			}
			if (bobOut == null) {
				JsonNode d = objectMapper.readTree(mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/" + bobExecId)
								.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtBob))
						.andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("data");
				if ("COMPLETED".equals(d.path("status").asText())) {
					bobOut = d.path("stdout").asText();
				}
			}
			Thread.sleep(25L);
		}
		assertThat(aliceOut).isEqualTo("ECHO:" + aliceStdin);
		assertThat(bobOut).isEqualTo("ECHO:" + bobStdin);
	}

	private JsonNode submitAndAwait(String jwt, String lang, String code, String stdin) throws Exception {
		MvcResult submitRes = mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"fileId", fileId,
								"fileName", "Main" + ExecutionLanguage.fromId(lang).orElseThrow().fileExtension(),
								"language", lang,
								"sourceCode", code,
								"stdin", stdin))))
				.andExpect(status().isAccepted())
				.andReturn();
		String execId = objectMapper.readTree(submitRes.getResponse().getContentAsString())
				.path("data").path("executionId").asText();

		long deadline = System.currentTimeMillis() + 5000L;
		while (System.currentTimeMillis() < deadline) {
			MvcResult getRes = mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/" + execId)
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt))
					.andExpect(status().isOk())
					.andReturn();
			JsonNode data = objectMapper.readTree(getRes.getResponse().getContentAsString()).path("data");
			String st = data.path("status").asText();
			if (!Set.of("QUEUED", "STARTING", "COMPILING", "RUNNING").contains(st)) {
				return data;
			}
			Thread.sleep(25L);
		}
		throw new AssertionError("Timed out awaiting execution " + execId);
	}
}
