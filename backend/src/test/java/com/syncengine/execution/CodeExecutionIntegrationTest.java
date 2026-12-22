package com.syncengine.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.constants.ApiConstants;
import com.syncengine.execution.model.ExecutionLanguage;
import com.syncengine.execution.sandbox.SandboxCommandExecutor;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.ContainerExecutionResult;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.ContainerExecutionSpec;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.SandboxProbeResult;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.revision.repository.DocumentRevisionRepository;
import com.syncengine.security.JwtService;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
 * Full Spring Boot integration tests verifying Phase 16 execution lifecycle, security,
 * workspace/file authorization, resource/size limits, ownership isolation, cancellation,
 * Docker unavailability fail-closed handling, and non-interference with documents & revisions.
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
	private SandboxCommandExecutor sandboxCommandExecutor;

	private MockMvc mockMvc;
	private User alice;
	private User bob;
	private User outsider;
	private Workspace workspace;
	private String fileId;
	private String jwtAlice;
	private String jwtBob;
	private String jwtOutsider;

	private static final Set<String> ALL_TEST_IMAGES = Set.of(
			"eclipse-temurin:21-jdk-alpine",
			"python:3.12-alpine",
			"gcc:14-bookworm",
			"node:22-alpine");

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
				"Sandbox Workspace",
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

		when(sandboxCommandExecutor.probe(any(), anySet()))
				.thenReturn(new SandboxProbeResult(true, "Isolated Docker execution sandbox is ready.", ALL_TEST_IMAGES));
	}

	@Test
	void javaPythonCppJsExecutionsStdinErrorsTimeoutAndNonMutation() throws Exception {
		doAnswer(inv -> {
			ContainerExecutionSpec spec = inv.getArgument(0);
			String firstArg = spec.command().get(0);
			if ("javac".equals(firstArg)) {
				return new ContainerExecutionResult(0, "", "", 45L, false, false, false, false, null);
			}
			if ("java".equals(firstArg)) {
				String in = new String(spec.stdinBytes(), StandardCharsets.UTF_8).trim();
				return new ContainerExecutionResult(
						0, in.isEmpty() ? "Hello Sync Engine!\n" : "Sum = 30\n", "", 30L, false, false, false, false, null);
			}
			if ("python3".equals(firstArg)) {
				return new ContainerExecutionResult(0, "Sum = 30\n", "", 15L, false, false, false, false, null);
			}
			if ("gcc".equals(firstArg) || "g++".equals(firstArg)) {
				return new ContainerExecutionResult(0, "", "", 40L, false, false, false, false, null);
			}
			if ("/work/main".equals(firstArg)
					|| ("/usr/bin/stdbuf".equals(firstArg) && spec.command().contains("/work/main"))) {
				return new ContainerExecutionResult(0, "Sum = 30\n", "", 10L, false, false, false, false, null);
			}
			if ("node".equals(firstArg)) {
				return new ContainerExecutionResult(0, "JS OK\n", "", 12L, false, false, false, false, null);
			}
			return new ContainerExecutionResult(1, "", "unknown", 1L, false, false, false, false, null);
		}).when(sandboxCommandExecutor).executeCommand(any());

		// Capabilities list all verified languages
		mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/capabilities?refresh=true")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.sandboxAvailable").value(true))
				.andExpect(jsonPath("$.data.languages.length()").value(5));

		long revCountBefore = revisionRepository.count();

		// 1. Java with stdin
		JsonNode javaRes = submitAndAwait(
				jwtAlice,
				"java",
				"import java.util.Scanner; public class Main { public static void main(String[] a){} }",
				"10\n20\n");
		assertThat(javaRes.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(javaRes.path("stdout").asText()).isEqualTo("Sum = 30\n");
		assertThat(javaRes.path("exitCode").asInt()).isEqualTo(0);

		// 2. Python, C++, JavaScript
		assertThat(submitAndAwait(jwtAlice, "python", "print('hi')", "10\n20").path("stdout").asText())
				.isEqualTo("Sum = 30\n");
		assertThat(submitAndAwait(jwtAlice, "cpp", "int main(){return 0;}", "").path("stdout").asText())
				.isEqualTo("Sum = 30\n");
		assertThat(submitAndAwait(jwtBob, "javascript", "console.log('JS OK')", "").path("stdout").asText())
				.isEqualTo("JS OK\n");

		// Executing code never mutates workspace document or revision history!
		assertThat(revisionRepository.count()).isEqualTo(revCountBefore);
		assertThat(workspaceFileRepository.findById(fileId).orElseThrow().getContent())
				.isEqualTo("public class Main {}");

		// 3. Compilation error, Runtime error, Timeout, Memory OOM, Output limit
		doReturn(new ContainerExecutionResult(1, "", "Main.java:1: error: ';' expected", 20L, false, false, false, false, null))
				.when(sandboxCommandExecutor).executeCommand(any());
		JsonNode compileErr = submitAndAwait(jwtAlice, "java", "public class Main { broken }", "");
		assertThat(compileErr.path("status").asText()).isEqualTo("COMPILATION_ERROR");
		assertThat(compileErr.path("compileOutput").asText()).contains("error: ';' expected");

		doReturn(new ContainerExecutionResult(1, "", "ZeroDivisionError: division by zero", 8L, false, false, false, false, null))
				.when(sandboxCommandExecutor).executeCommand(any());
		JsonNode runtimeErr = submitAndAwait(jwtAlice, "python", "1/0", "");
		assertThat(runtimeErr.path("status").asText()).isEqualTo("RUNTIME_ERROR");
		assertThat(runtimeErr.path("stderr").asText()).contains("ZeroDivisionError");

		doReturn(new ContainerExecutionResult(-1, "partial", "", 5000L, true, false, false, false, null))
				.when(sandboxCommandExecutor).executeCommand(any());
		JsonNode timeoutRes = submitAndAwait(jwtAlice, "python", "while True: pass", "");
		assertThat(timeoutRes.path("status").asText()).isEqualTo("TIMEOUT");
		assertThat(timeoutRes.path("timedOut").asBoolean()).isTrue();

		doReturn(new ContainerExecutionResult(137, "", "Killed", 90L, false, false, false, false, null))
				.when(sandboxCommandExecutor).executeCommand(any());
		JsonNode memRes = submitAndAwait(jwtAlice, "python", "x = 'a' * (10**9)", "");
		assertThat(memRes.path("status").asText()).isEqualTo("RUNTIME_ERROR");
		assertThat(memRes.path("errorMessage").asText()).containsIgnoringCase("memory");

		doReturn(new ContainerExecutionResult(-1, "aaaa...", "[Execution terminated: combined output exceeded limit]", 150L, false, false, true, false, null))
				.when(sandboxCommandExecutor).executeCommand(any());
		JsonNode outLimitRes = submitAndAwait(jwtAlice, "python", "while True: print('x')", "");
		assertThat(outLimitRes.path("status").asText()).isEqualTo("RUNTIME_ERROR");
		assertThat(outLimitRes.path("outputTruncated").asBoolean()).isTrue();
	}

	@Test
	void validationSecurityOwnershipCancellationQueueAndDockerUnavailableBehavior() throws Exception {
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
								"language", "ruby",
								"sourceCode", "puts 1"))))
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

		// Execution ownership & cancellation isolation
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicReference<String> runningExecId = new AtomicReference<>();
		when(sandboxCommandExecutor.executeCommand(any())).thenAnswer(inv -> {
			ContainerExecutionSpec spec = inv.getArgument(0);
			runningExecId.set(spec.executionId());
			entered.countDown();
			release.await(5, TimeUnit.SECONDS);
			return new ContainerExecutionResult(-1, "", "", 20L, false, true, false, false, null);
		});

		MvcResult subRes = mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"fileId", fileId,
								"language", "python",
								"sourceCode", "import time\ntime.sleep(5)"))))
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

		// Workspace history includes Alice's run for workspace members, excludes outsiders -> 403
		mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/history?workspaceId=" + workspace.getId())
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtBob))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[0].executionId").value(execId));
		mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/history?workspaceId=" + workspace.getId())
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtOutsider))
				.andExpect(status().isForbidden());

		// Alice submits a 2nd concurrent job (allowed: max-pending-per-user=2), 3rd returns 429 Too Many Requests
		MvcResult sub2 = mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"language", "python",
								"sourceCode", "print(2)"))))
				.andExpect(status().isAccepted())
				.andReturn();
		String exec2Id = objectMapper.readTree(sub2.getResponse().getContentAsString())
				.path("data").path("executionId").asText();

		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"language", "python",
								"sourceCode", "print(3)"))))
				.andExpect(status().isTooManyRequests());

		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH + "/" + exec2Id + "/cancel")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice))
				.andExpect(status().isOk());

		// Alice cancels her own execution -> CANCELLED cleanly
		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH + "/" + execId + "/cancel")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.status").value("CANCELLED"));
		release.countDown();
		verify(sandboxCommandExecutor, atLeastOnce()).cancelExecution(execId);

		// Docker unavailable fail-closed -> 503 Service Unavailable & capabilities false
		when(sandboxCommandExecutor.probe(any(), anySet()))
				.thenReturn(new SandboxProbeResult(false, "Docker execution sandbox is unavailable.", Set.of()));
		mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/capabilities?refresh=true")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtAlice))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.sandboxAvailable").value(false))
				.andExpect(jsonPath("$.data.languages[0].available").value(false));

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
	void compileOnlySupportsJavaAndCppWithoutRuntimeExecution() throws Exception {
		List<List<String>> executedCommands = new java.util.concurrent.CopyOnWriteArrayList<>();
		doAnswer(inv -> {
			ContainerExecutionSpec spec = inv.getArgument(0);
			executedCommands.add(spec.command());
			String firstArg = spec.command().get(0);
			if ("javac".equals(firstArg) || "g++".equals(firstArg)) {
				java.nio.file.Path javaFile = spec.workDir().resolve("App.java");
				if (java.nio.file.Files.exists(javaFile)
						&& java.nio.file.Files.readString(javaFile).contains("SYNTAX_BROKEN")) {
					return new ContainerExecutionResult(1, "", "App.java:2: error: ';' expected", 18L, false, false, false, false, null);
				}
				return new ContainerExecutionResult(0, "", "", 35L, false, false, false, false, null);
			}
			return new ContainerExecutionResult(99, "SHOULD_NOT_RUN", "", 5L, false, false, false, false, null);
		}).when(sandboxCommandExecutor).executeCommand(any());

		JsonNode javaCompileOk = submitExecutionWithFlags(
				jwtAlice, "java", "App.java", "public class App { public static void main(String[] args) {} }", "", true);
		assertThat(javaCompileOk.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(javaCompileOk.path("exitCode").asInt()).isEqualTo(0);
		assertThat(executedCommands).anyMatch(cmd -> "javac".equals(cmd.get(0)));
		assertThat(executedCommands).noneMatch(cmd -> "java".equals(cmd.get(0)));

		executedCommands.clear();
		JsonNode cppCompileOk = submitExecutionWithFlags(
				jwtAlice, "cpp", "calc.cc", "int main() { return 0; }", "", true);
		assertThat(cppCompileOk.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(cppCompileOk.path("exitCode").asInt()).isEqualTo(0);
		assertThat(executedCommands).anyMatch(cmd -> "g++".equals(cmd.get(0)));
		assertThat(executedCommands)
				.noneMatch(cmd -> "/work/main".equals(cmd.get(0)) || "/usr/bin/stdbuf".equals(cmd.get(0)));

		JsonNode javaCompileErr = submitExecutionWithFlags(
				jwtAlice, "java", "App.java", "public class App { SYNTAX_BROKEN }", "", true);
		assertThat(javaCompileErr.path("status").asText()).isEqualTo("COMPILATION_ERROR");
		assertThat(javaCompileErr.path("compileOutput").asText()).contains("error: ';' expected");
	}

	private JsonNode submitExecutionWithFlags(
			String jwt, String lang, String fileName, String code, String stdin, boolean compileOnly) throws Exception {
		MvcResult submitRes = mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"fileId", fileId,
								"fileName", fileName,
								"language", lang,
								"sourceCode", code,
								"stdin", stdin,
								"compileOnly", compileOnly))))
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
