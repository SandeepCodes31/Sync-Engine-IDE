package com.syncengine.sandboxrunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.sandboxrunner.config.SandboxRunnerProperties;
import com.syncengine.sandboxrunner.security.BearerTokenAuthFilter;
import com.syncengine.sandboxrunner.service.DockerRunnerService;
import com.syncengine.sandboxrunner.service.DockerRunnerService.ExecuteCommandRequest;
import com.syncengine.sandboxrunner.service.DockerRunnerService.FileEntry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest
@ActiveProfiles("test")
class SandboxRunnerSecurityAndProtocolTest {

	private static final String TEST_TOKEN = "test-sandbox-runner-shared-secret-2026";

	@Autowired
	private WebApplicationContext context;

	@Autowired
	private SandboxRunnerProperties properties;

	@Autowired
	private DockerRunnerService dockerRunnerService;

	@Autowired
	private BearerTokenAuthFilter bearerTokenAuthFilter;

	private MockMvc mockMvc;

	@TempDir
	Path tempDir;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(context)
				.addFilters(bearerTokenAuthFilter)
				.build();
	}

	@Test
	void rejectsUnauthorizedSandboxRequestsAndPermitsHealthProbeOnlyWithValidToken() throws Exception {
		mockMvc.perform(get("/v1/sandbox/health"))
				.andExpect(status().isUnauthorized());

		mockMvc.perform(post("/v1/sandbox/executions")
						.header(HttpHeaders.AUTHORIZATION, "Bearer wrong-token")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{}"))
				.andExpect(status().isUnauthorized());

		mockMvc.perform(get("/actuator/health/liveness"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"));

		mockMvc.perform(get("/v1/sandbox/health")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + TEST_TOKEN))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.state").exists());
	}

	@Test
	void enforcesDockerEndpointTlsAndHardenedContainerSecurityFlagsAndImageAllowlist() throws Exception {
		SandboxRunnerProperties insecureTcp = new SandboxRunnerProperties(
				TEST_TOKEN, "docker", "tcp://10.10.0.5:2375", "0", "",
				5000L, 30000L, "", tempDir.toString(), 4, 5000L, 65000L,
				512, 1048576, 262144, 32768, 1.0, 32, 10000L, 120L,
				"eclipse-temurin:21-jdk-alpine", "python:3.12-alpine", "gcc:14-bookworm", "node:22-alpine");
		assertThat(DockerRunnerService.validateDockerEndpointSecurity(insecureTcp))
				.contains("Refusing unauthenticated Docker TCP endpoint");

		Path certs = Files.createDirectory(tempDir.resolve("certs"));
		SandboxRunnerProperties secureTls = new SandboxRunnerProperties(
				TEST_TOKEN, "docker", "tcp://10.10.0.5:2376", "1", certs.toString(),
				5000L, 30000L, "runsc", tempDir.toString(), 4, 5000L, 65000L,
				512, 1048576, 262144, 32768, 1.0, 32, 10000L, 120L,
				"eclipse-temurin:21-jdk-alpine", "python:3.12-alpine", "gcc:14-bookworm", "node:22-alpine");
		assertThat(DockerRunnerService.validateDockerEndpointSecurity(secureTls)).isNull();

		DockerRunnerService customService = new DockerRunnerService(secureTls);
		ExecuteCommandRequest req = new ExecuteCommandRequest(
				"abcd12345678",
				"sync-exec-run-abcd1234",
				"python:3.12-alpine",
				List.of("python3", "-I", "-u", "/work/main.py"),
				List.of(new FileEntry("main.py", Base64.getEncoder().encodeToString("print(1)".getBytes(StandardCharsets.UTF_8)))),
				"",
				5000L,
				99999,
				99.0,
				999,
				1048576,
				false,
				false,
				false,
				true);

		List<String> cmd = customService.buildHardenedDockerCommand(req, tempDir);
		assertThat(cmd).containsSequence("--network", "none");
		assertThat(cmd).containsSequence("--user", "65534:65534");
		assertThat(cmd).contains("--cap-drop=ALL", "--security-opt=no-new-privileges:true", "--read-only");
		// Clamped to runner ceilings (maxMemoryMb=512, cpus=1.0, pidsLimit=32) + gVisor runtime
		assertThat(cmd).contains("--memory=512m", "--cpus=1.0", "--pids-limit=32", "--runtime=runsc");
		assertThat(cmd.stream().anyMatch(s -> s.contains("docker.sock"))).isFalse();
	}

	@Test
	void blocksUnapprovedImagesAndPathTraversalInAuthenticatedRequests() throws Exception {
		String badImageBody = """
				{
				  "executionId": "ab1234567890",
				  "containerName": "sync-exec-run-1234",
				  "image": "alpine:latest",
				  "command": ["sh", "-c", "id"],
				  "files": []
				}
				""";

		MvcResult asyncRes = mockMvc.perform(post("/v1/sandbox/executions")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + TEST_TOKEN)
						.contentType(MediaType.APPLICATION_JSON)
						.content(badImageBody))
				.andExpect(request().asyncStarted())
				.andReturn();
		MvcResult res = mockMvc.perform(asyncDispatch(asyncRes))
				.andExpect(status().isOk())
				.andReturn();
		assertThat(res.getResponse().getContentAsString()).contains("\"type\":\"ERROR\"").contains("not permitted");

		String traversalBody = """
				{
				  "executionId": "cd9999888877",
				  "containerName": "sync-exec-run-9999",
				  "image": "python:3.12-alpine",
				  "command": ["python3", "-I", "/work/main.py"],
				  "files": [{"relativePath": "../../etc/passwd", "contentBase64": "cHJpbnQoMSk="}]
				}
				""";
		MvcResult asyncTravRes = mockMvc.perform(post("/v1/sandbox/executions")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + TEST_TOKEN)
						.contentType(MediaType.APPLICATION_JSON)
						.content(traversalBody))
				.andExpect(request().asyncStarted())
				.andReturn();
		MvcResult travRes = mockMvc.perform(asyncDispatch(asyncTravRes))
				.andExpect(status().isOk())
				.andReturn();
		assertThat(travRes.getResponse().getContentAsString())
				.contains("\"type\":\"ERROR\"")
				.contains("Invalid relative file path");
	}
}
