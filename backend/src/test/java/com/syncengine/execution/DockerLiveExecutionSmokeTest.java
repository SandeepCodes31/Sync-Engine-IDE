package com.syncengine.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.constants.ApiConstants;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Real end-to-end Docker sandbox verification through the live Sync Engine backend
 * (MockMvc + JWT + CodeExecutionService + real DockerSandboxExecutor containers).
 * Skips safely only if Docker daemon or required language images are absent.
 */
@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.MOCK,
		properties = {
				"app.execution.default-timeout-ms=5000",
				"app.execution.compile-timeout-ms=15000",
				"app.execution.max-pending-per-user=6",
				"app.execution.capability-cache-ms=1000",
				"app.execution.dev-diagnostics=true"
		})
@ActiveProfiles("test")
class DockerLiveExecutionSmokeTest {

	@Autowired
	private WebApplicationContext webApplicationContext;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	@Autowired
	private WorkspaceFileRepository workspaceFileRepository;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private ObjectMapper objectMapper;

	private MockMvc mockMvc;
	private Workspace workspace;
	private String jwt;

	private static boolean isDockerDaemonRunning() {
		try {
			Process p = new ProcessBuilder("docker", "info", "--format", "{{.ServerVersion}}")
					.redirectErrorStream(true)
					.start();
			try (InputStream ignored = p.getInputStream()) {
				ignored.readAllBytes();
			}
			return p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == 0;
		} catch (Exception ex) {
			return false;
		}
	}

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();

		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();

		Instant now = Instant.now();
		User user = userRepository.save(new User("docker_tester", "docker_tester@example.com", "hash", now, now, true));
		jwt = jwtService.generateAccessToken(user);
		workspace = workspaceRepository.save(new Workspace(
				"Live Docker Studio",
				"Phase 16 Real Container Tests",
				user.getId(),
				List.of(new WorkspaceMember(user.getId(), user.getUsername(), user.getEmail(), WorkspaceRole.OWNER, now)),
				now,
				now));
	}

	@Test
	void verifiesAllFourLanguagesStdinErrorsTimeoutsSecurityAndContainerCleanupThroughLiveBackend() throws Exception {
		Assumptions.assumeTrue(isDockerDaemonRunning(), "Docker daemon is not running on this host");
		// 1. Capabilities endpoint verifies live Docker connectivity, all 5 languages, and smoke security probe
		MvcResult capRes = mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/capabilities?refresh=true")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt))
				.andExpect(status().isOk())
				.andReturn();
		JsonNode capData = objectMapper.readTree(capRes.getResponse().getContentAsString()).path("data");
		assertThat(capData.path("sandboxAvailable").asBoolean())
				.withFailMessage("Expected sandboxAvailable=true but got response: %s", capData.toPrettyString())
				.isTrue();
		assertThat(capData.path("languages")).hasSize(5);
		for (JsonNode langNode : capData.path("languages")) {
			assertThat(langNode.path("available").asBoolean())
					.withFailMessage("Language %s unavailable: %s", langNode.path("id").asText(), langNode.toPrettyString())
					.isTrue();
		}

		// 2. Java: stdout + stdin + compile error + runtime error + timeout
		JsonNode javaOk = submitAndAwait(
				"java",
				"Main.java",
				"""
				import java.util.Scanner;
				public class Main {
				    public static void main(String[] args) {
				        Scanner sc = new Scanner(System.in);
				        int a = sc.nextInt();
				        int b = sc.nextInt();
				        System.out.println("Sum = " + (a + b));
				        sc.close();
				    }
				}
				""",
				"10\n20\n");
		assertThat(javaOk.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(javaOk.path("stdout").asText().trim()).isEqualTo("Sum = 30");
		assertThat(javaOk.path("exitCode").asInt()).isZero();

		JsonNode javaCompileErr = submitAndAwait(
				"java",
				"Main.java",
				"public class Main { public static void main(String[] args) { broken_syntax } }",
				"");
		assertThat(javaCompileErr.path("status").asText()).isEqualTo("COMPILATION_ERROR");
		assertThat(javaCompileErr.path("compileOutput").asText()).isNotBlank();

		JsonNode javaRuntimeErr = submitAndAwait(
				"java",
				"Main.java",
				"public class Main { public static void main(String[] args) { throw new IllegalStateException(\"boom\"); } }",
				"");
		assertThat(javaRuntimeErr.path("status").asText()).isEqualTo("RUNTIME_ERROR");
		assertThat(javaRuntimeErr.path("stderr").asText()).contains("IllegalStateException");

		JsonNode javaTimeout = submitAndAwait(
				"java",
				"Main.java",
				"public class Main { public static void main(String[] args) { while (true) {} } }",
				"");
		assertThat(javaTimeout.path("status").asText()).isEqualTo("TIMEOUT");
		assertThat(javaTimeout.path("timedOut").asBoolean()).isTrue();

		// 3. Python: stdin + output + runtime error + timeout + security check (no network / no secrets)
		JsonNode pyOk = submitAndAwait(
				"python",
				"main.py",
				"""
				import os
				a = int(input())
				b = int(input())
				print("Sum =", a + b)
				print("ENV_KEYS=", ",".join(sorted(os.environ.keys())))
				""",
				"10\n20\n");
		assertThat(pyOk.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(pyOk.path("stdout").asText()).contains("Sum = 30");
		assertThat(pyOk.path("stdout").asText()).doesNotContain("MONGODB_URI");
		assertThat(pyOk.path("stdout").asText()).doesNotContain("REDIS_PASSWORD");
		assertThat(pyOk.path("stdout").asText()).doesNotContain("JWT_SECRET");

		JsonNode pyNetBlocked = submitAndAwait(
				"python",
				"main.py",
				"""
				import socket
				try:
				    socket.create_connection(("1.1.1.1", 80), timeout=1)
				    print("NET=OPEN")
				except Exception as e:
				    print("NET=BLOCKED")
				""",
				"");
		assertThat(pyNetBlocked.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(pyNetBlocked.path("stdout").asText().trim()).isEqualTo("NET=BLOCKED");

		JsonNode pyRuntimeErr = submitAndAwait("python", "main.py", "1 / 0", "");
		assertThat(pyRuntimeErr.path("status").asText()).isEqualTo("RUNTIME_ERROR");
		assertThat(pyRuntimeErr.path("stderr").asText()).contains("ZeroDivisionError");

		JsonNode pyTimeout = submitAndAwait("python", "main.py", "while True:\n    pass\n", "");
		assertThat(pyTimeout.path("status").asText()).isEqualTo("TIMEOUT");
		assertThat(pyTimeout.path("timedOut").asBoolean()).isTrue();

		// 3b. Python sys.stdin.readline() & sys.stdin.read() EOF input
		JsonNode pyStdio = submitAndAwait(
				"python",
				"main.py",
				"""
				import sys
				first = sys.stdin.readline().strip()
				rest = sys.stdin.read().strip().split()
				nums = list(map(int, rest))
				print("First:", first, "Max:", max(nums), "Min:", min(nums), "Total:", sum(nums))
				""",
				"AlphaLine\n10 20 30 40 50\n");
		assertThat(pyStdio.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(pyStdio.path("stdout").asText()).contains("First: AlphaLine Max: 50 Min: 10 Total: 150");

		// 3c. Java BufferedReader
		JsonNode javaBr = submitAndAwait(
				"java",
				"Main.java",
				"""
				import java.io.BufferedReader;
				import java.io.InputStreamReader;
				public class Main {
				    public static void main(String[] args) throws Exception {
				        BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
				        String line = br.readLine();
				        System.out.println("BR:" + line);
				    }
				}
				""",
				"SyncJavaLine\n");
		assertThat(javaBr.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(javaBr.path("stdout").asText().trim()).isEqualTo("BR:SyncJavaLine");

		// 4. C++: compile + cin + getline + compile error + timeout
		JsonNode cppOk = submitAndAwait(
				"cpp",
				"main.cpp",
				"""
				#include <iostream>
				#include <string>
				using namespace std;
				int main() {
				    int a = 0, b = 0;
				    cin >> a >> b;
				    cin.ignore();
				    string line;
				    getline(cin, line);
				    cout << "Sum = " << (a + b) << " Line=" << line << endl;
				    return 0;
				}
				""",
				"10 20\nHello Cpp\n");
		assertThat(cppOk.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(cppOk.path("stdout").asText().trim()).isEqualTo("Sum = 30 Line=Hello Cpp");

		JsonNode cppCompileErr = submitAndAwait("cpp", "main.cpp", "int main() { missing_semi }", "");
		assertThat(cppCompileErr.path("status").asText()).isEqualTo("COMPILATION_ERROR");
		assertThat(cppCompileErr.path("compileOutput").asText()).isNotBlank();

		JsonNode cppTimeout = submitAndAwait("cpp", "main.cpp", "int main() { while (true) {} return 0; }", "");
		assertThat(cppTimeout.path("status").asText()).isEqualTo("TIMEOUT");
		assertThat(cppTimeout.path("timedOut").asBoolean()).isTrue();

		// 4b. C: compile + scanf + fgets + compile error
		JsonNode cOk = submitAndAwait(
				"c",
				"main.c",
				"""
				#include <stdio.h>
				int main() {
				    int x = 0;
				    char buf[64];
				    if (scanf("%d", &x) != 1) return 1;
				    getchar();
				    if (!fgets(buf, sizeof(buf), stdin)) return 1;
				    printf("Val=%d Line=%s\\n", x, buf);
				    return 0;
				}
				""",
				"77\nSync Engine C\n");
		assertThat(cOk.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(cOk.path("stdout").asText()).contains("Val=77 Line=Sync Engine C");

		// 4c. Python interactive STDIN session: prompt -> stdin chunk 1 -> prompt -> stdin chunk 2
		String interactivePy = """
				name = input("Enter your name: ")
				age = int(input("Enter your age: "))
				print("Hello", name)
				print("Your age:", age)
				""";
		MvcResult interactiveSubmit = mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"fileName", "interactive.py",
								"language", "python",
								"sourceCode", interactivePy,
								"stdin", "",
								"interactive", true))))
				.andExpect(status().isAccepted())
				.andReturn();
		String interactiveExecId = objectMapper.readTree(interactiveSubmit.getResponse().getContentAsString())
				.path("data").path("executionId").asText();

		awaitStdoutContains(interactiveExecId, "Enter your name:");
		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH + "/" + interactiveExecId + "/stdin")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"input\":\"Sandeep\\n\",\"eof\":false}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.accepted").value(true));

		awaitStdoutContains(interactiveExecId, "Enter your age:");
		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH + "/" + interactiveExecId + "/stdin")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"input\":\"22\\n\",\"eof\":false}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.accepted").value(true));

		JsonNode interactiveDone = awaitTerminalResult(interactiveExecId);
		assertThat(interactiveDone.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(interactiveDone.path("stdout").asText()).contains("Hello Sandeep");
		assertThat(interactiveDone.path("stdout").asText()).contains("Your age: 22");

		// 5. JavaScript: stdin + output + runtime error + timeout
		JsonNode jsOk = submitAndAwait(
				"javascript",
				"main.js",
				"""
				const fs = require('fs');
				const nums = fs.readFileSync(0, 'utf8').trim().split(/\\s+/).map(Number);
				console.log('Sum = ' + (nums[0] + nums[1]));
				""",
				"10\n20\n");
		assertThat(jsOk.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(jsOk.path("stdout").asText().trim()).isEqualTo("Sum = 30");

		JsonNode jsRuntimeErr = submitAndAwait("javascript", "main.js", "throw new Error('js failure');", "");
		assertThat(jsRuntimeErr.path("status").asText()).isEqualTo("RUNTIME_ERROR");
		assertThat(jsRuntimeErr.path("stderr").asText()).contains("js failure");

		JsonNode jsTimeout = submitAndAwait("javascript", "main.js", "while (true) {}", "");
		assertThat(jsTimeout.path("status").asText()).isEqualTo("TIMEOUT");
		assertThat(jsTimeout.path("timedOut").asBoolean()).isTrue();

		// 5b. JavaScript Node.js readline multiline
		JsonNode jsReadline = submitAndAwait(
				"javascript",
				"main.js",
				"""
				const readline = require('readline');
				const rl = readline.createInterface({ input: process.stdin });
				const lines = [];
				rl.on('line', (l) => lines.push(l));
				rl.on('close', () => console.log('RL:' + lines.join('|')));
				""",
				"one\ntwo\n");
		assertThat(jsReadline.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(jsReadline.path("stdout").asText().trim()).isEqualTo("RL:one|two");

		// 6. Verify ZERO leftover Sync Engine execution containers remain
		ProcessBuilder psPb = new ProcessBuilder("docker", "ps", "-a", "--filter", "name=sync-exec-", "--format", "{{.Names}}");
		psPb.redirectErrorStream(true);
		Process psProc = psPb.start();
		assertThat(psProc.waitFor(5, TimeUnit.SECONDS)).isTrue();
		String remainingContainers;
		try (InputStream in = psProc.getInputStream()) {
			remainingContainers = new String(in.readAllBytes(), StandardCharsets.UTF_8).trim();
		}
		assertThat(remainingContainers).isEmpty();
	}

	@Test
	void verifyLiveDockerSandboxSecurityIsolationAndLifecycleCleanup() throws Exception {
		Assumptions.assumeTrue(isDockerDaemonRunning(), "Docker daemon is required for live sandbox security audit.");

		// 1. Live mid-execution container visibility & docker inspect HostConfig verification
		String inspectPy = """
				import os, time
				print("ALIVE:" + str(os.getuid()) + ":" + str(os.getgid()), flush=True)
				time.sleep(3.5)
				print("DONE", flush=True)
				""";
		MvcResult aliveSubmit = mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"fileName", "inspect.py",
								"language", "python",
								"sourceCode", inspectPy,
								"stdin", ""))))
				.andExpect(status().isAccepted())
				.andReturn();
		String aliveExecId = objectMapper.readTree(aliveSubmit.getResponse().getContentAsString())
				.path("data").path("executionId").asText();
		String expectedContainerName = "sync-exec-run-" + aliveExecId.substring(0, 16);

		awaitStdoutContains(aliveExecId, "ALIVE:65534:65534");

		String inspectJson = runDockerCli(
				"inspect", expectedContainerName);
		JsonNode inspectRoot = objectMapper.readTree(inspectJson);
		assertThat(inspectRoot.isArray() && inspectRoot.size() == 1).isTrue();
		JsonNode container = inspectRoot.get(0);
		String liveContainerId = container.path("Id").asText();
		assertThat(liveContainerId).hasSize(64);
		JsonNode hostCfg = container.path("HostConfig");
		assertThat(hostCfg.path("NetworkMode").asText()).isEqualTo("none");
		assertThat(hostCfg.path("IpcMode").asText()).isEqualTo("none");
		assertThat(hostCfg.path("ReadonlyRootfs").asBoolean()).isTrue();
		assertThat(hostCfg.path("Memory").asLong()).isEqualTo(128L * 1024L * 1024L);
		assertThat(hostCfg.path("MemorySwap").asLong()).isEqualTo(128L * 1024L * 1024L);
		assertThat(hostCfg.path("NanoCpus").asLong()).isEqualTo(1_000_000_000L);
		assertThat(hostCfg.path("PidsLimit").asInt()).isEqualTo(32);
		assertThat(hostCfg.path("SecurityOpt").toString()).contains("no-new-privileges:true");
		assertThat(hostCfg.path("CapDrop").toString()).contains("ALL");
		assertThat(container.path("Config").path("User").asText()).isEqualTo("65534:65534");

		JsonNode aliveDone = awaitTerminalResult(aliveExecId);
		assertThat(aliveDone.path("status").asText()).isEqualTo("COMPLETED");
		assertThat(aliveDone.path("stdout").asText()).contains("ALIVE:65534:65534", "DONE");
		// Immediately after completion, --rm has auto-removed it
		assertThat(runDockerCli("ps", "-a", "--filter", "name=^/" + expectedContainerName + "$", "--format", "{{.ID}}").trim())
				.isEmpty();

		// 2. Network isolation verification (internet, host/backend, MongoDB, Redis, cloud metadata)
		String redisIp = "";
		try {
			redisIp = runDockerCli("inspect", "-f", "{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}", "sync-engine-redis").trim();
		} catch (Exception ignored) {
			redisIp = "";
		}
		String redisTargetLine = (redisIp.matches("^\\d+\\.\\d+\\.\\d+\\.\\d+$"))
				? "    (\"redis_live_ip\", \"" + redisIp + "\", 6379),\n"
				: "";
		String netIsolationPy = """
				import os, socket, threading
				targets = [
				    ("internet", "1.1.1.1", 80),
				    ("backend_local", "127.0.0.1", 8080),
				    ("mongo_local", "127.0.0.1", 27017),
				""" + redisTargetLine + """
				    ("redis_bridge_gw", "172.17.0.1", 6379),
				    ("cloud_metadata", "169.254.169.254", 80),
				]
				results = []
				for label, host, port in targets:
				    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
				    s.settimeout(0.3)
				    try:
				        s.connect((host, port))
				        results.append(f"{label}:CONNECTED")
				    except Exception as ex:
				        results.append(f"{label}:BLOCKED({type(ex).__name__})")
				    finally:
				        s.close()
				for dns_name in ["host.docker.internal", "sync-engine-redis", "google.com"]:
				    res_box = [f"dns_{dns_name}:BLOCKED(Timeout)"]
				    def resolve_fn(name=dns_name, box=res_box):
				        try:
				            socket.getaddrinfo(name, 80)
				            box[0] = f"dns_{name}:RESOLVED"
				        except Exception as ex:
				            box[0] = f"dns_{name}:BLOCKED({type(ex).__name__})"
				    t = threading.Thread(target=resolve_fn, daemon=True)
				    t.start()
				    t.join(0.3)
				    results.append(res_box[0])
				ifaces = os.listdir("/sys/class/net") if os.path.exists("/sys/class/net") else []
				print("IFACES=" + ",".join(sorted(ifaces)))
				print("NET=" + "|".join(results))
				""";
		JsonNode netRes = submitAndAwait("python", "net_check.py", netIsolationPy, "");
		assertThat(netRes.path("status").asText()).isEqualTo("COMPLETED");
		String netOut = netRes.path("stdout").asText();
		System.out.println("[SANDBOX-VERIFY] " + netOut.trim());
		assertThat(netOut).contains("IFACES=lo");
		assertThat(netOut).doesNotContain("eth0");
		assertThat(netOut).doesNotContain(":CONNECTED");
		assertThat(netOut).doesNotContain(":RESOLVED");

		// 3. Filesystem, tmpfs (32m + noexec), /work:ro, nofile ulimit, env scrubbing verification
		String fsEnvPy = """
				import os, stat, subprocess
				def try_write(path, data=b"x"):
				    try:
				        with open(path, "wb") as f:
				            f.write(data)
				        return "WRITABLE"
				    except Exception as ex:
				        return "BLOCKED(" + type(ex).__name__ + ")"

				print("ROOT_FS=" + try_write("/root_write_test"))
				print("WORK_RO=" + try_write("/work/ro_write_test"))
				print("TMP_SMALL=" + try_write("/tmp/small.sh", b"#!/bin/sh\\necho HI\\n"))
				os.chmod("/tmp/small.sh", stat.S_IRWXU)
				try:
				    subprocess.run(["/tmp/small.sh"], check=True)
				    print("TMP_EXEC=ALLOWED")
				except Exception as ex:
				    print("TMP_EXEC=BLOCKED(" + type(ex).__name__ + ")")

				# Fill /tmp beyond 32m cap using 1MB chunks
				try:
				    chunk = b"a" * (1024 * 1024)
				    with open("/tmp/big.bin", "wb") as bf:
				        for _ in range(34):
				            bf.write(chunk)
				    print("TMP_32M=EXCEEDED")
				except Exception as ex:
				    print("TMP_32M=CAPPED(" + type(ex).__name__ + ")")

				env_keys = sorted(os.environ.keys())
				leaked = [k for k in env_keys if any(tok in k.upper() for tok in ("MONGO", "REDIS", "JWT", "SECRET", "PASS", "TOKEN", "COOKIE", "URI"))]
				print("ENV_KEYS=" + ",".join(env_keys))
				print("ENV_LEAKS=" + ",".join(leaked))
				""";
		JsonNode fsRes = submitAndAwait("python", "fs_check.py", fsEnvPy, "");
		assertThat(fsRes.path("status").asText()).isEqualTo("COMPLETED");
		String fsOut = fsRes.path("stdout").asText();
		System.out.println("[SANDBOX-VERIFY] " + fsOut.trim().replace("\n", " | "));
		assertThat(fsOut).contains("ROOT_FS=BLOCKED(");
		assertThat(fsOut).contains("WORK_RO=BLOCKED(");
		assertThat(fsOut).contains("TMP_SMALL=WRITABLE");
		assertThat(fsOut).contains("TMP_EXEC=BLOCKED(PermissionError)");
		assertThat(fsOut).contains("TMP_32M=CAPPED(OSError)");
		assertThat(fsOut).contains("ENV_LEAKS=\n");

		// 4. PID limit enforcement (--pids-limit=32 blocks 45 forked workers)
		String pidBombPy = """
				import os
				spawned = 0
				children = []
				try:
				    for _ in range(45):
				        pid = os.fork()
				        if pid == 0:
				            os._exit(0)
				        children.append(pid)
				        spawned += 1
				    print("PID_LIMIT=NOT_HIT:" + str(spawned))
				except Exception as ex:
				    print("PID_LIMIT=HIT(" + type(ex).__name__ + ")_AFTER_" + str(spawned))
				finally:
				    for c in children:
				        try:
				            os.waitpid(c, 0)
				        except Exception:
				            pass
				""";
		JsonNode pidRes = submitAndAwait("python", "pid_check.py", pidBombPy, "");
		assertThat(pidRes.path("status").asText()).isEqualTo("COMPLETED");
		System.out.println("[SANDBOX-VERIFY] " + pidRes.path("stdout").asText().trim());
		assertThat(pidRes.path("stdout").asText()).contains("PID_LIMIT=HIT(");

		// 5. Memory OOM enforcement (--memory=128m --memory-swap=128m kills >200MB allocation)
		String oomPy = """
				buf = bytearray(220 * 1024 * 1024)
				buf[-1] = 1
				print("SURVIVED", len(buf))
				""";
		JsonNode oomRes = submitAndAwait("python", "oom_check.py", oomPy, "");
		System.out.println("[SANDBOX-VERIFY] OOM status=" + oomRes.path("status").asText() + " exitCode=" + oomRes.path("exitCode").asInt());
		assertThat(oomRes.path("status").asText()).isEqualTo("RUNTIME_ERROR");
		assertThat(oomRes.path("exitCode").asInt()).isEqualTo(137);

		// 6. Output size limit enforcement (>1MB combined stdout triggers termination & cleanup)
		String outSpamPy = """
				chunk = "A" * 65536
				for _ in range(30):
				    print(chunk, flush=True)
				""";
		JsonNode spamRes = submitAndAwait("python", "spam_check.py", outSpamPy, "");
		System.out.println("[SANDBOX-VERIFY] SPAM status=" + spamRes.path("status").asText() + " truncated=" + spamRes.path("outputTruncated").asBoolean());
		assertThat(spamRes.path("outputTruncated").asBoolean()).isTrue();
		assertThat(spamRes.path("status").asText()).isNotEqualTo("COMPLETED");

		// 7. Active cancellation terminates running container and cleans up
		String cancelPy = """
				import time
				print("WAIT_CANCEL", flush=True)
				time.sleep(30)
				""";
		MvcResult cancelSubmit = mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"fileName", "cancel.py",
								"language", "python",
								"sourceCode", cancelPy,
								"stdin", ""))))
				.andExpect(status().isAccepted())
				.andReturn();
		String cancelExecId = objectMapper.readTree(cancelSubmit.getResponse().getContentAsString())
				.path("data").path("executionId").asText();
		awaitStdoutContains(cancelExecId, "WAIT_CANCEL");
		String cancelContainerName = "sync-exec-run-" + cancelExecId.substring(0, 16);
		assertThat(runDockerCli("ps", "--filter", "name=^/" + cancelContainerName + "$", "--format", "{{.Names}}").trim())
				.isEqualTo(cancelContainerName);

		mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH + "/" + cancelExecId + "/cancel")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt))
				.andExpect(status().isOk());
		JsonNode cancelledRes = awaitTerminalResult(cancelExecId);
		assertThat(cancelledRes.path("status").asText()).isEqualTo("CANCELLED");

		// 8. Zero residual execution containers after completed, failed, OOM, output-limited, timed-out, and cancelled runs
		assertThat(runDockerCli("ps", "-a", "--filter", "name=sync-exec-", "--format", "{{.Names}}").trim())
				.isEmpty();
	}

	private static String runDockerCli(String... args) throws Exception {
		List<String> cmd = new java.util.ArrayList<>();
		cmd.add("docker");
		cmd.addAll(List.of(args));
		ProcessBuilder pb = new ProcessBuilder(cmd);
		pb.redirectErrorStream(true);
		Process proc = pb.start();
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		Thread drainer = Thread.ofVirtual().start(() -> {
			try (InputStream in = proc.getInputStream()) {
				in.transferTo(out);
			} catch (Exception ignored) {
			}
		});
		boolean finished = proc.waitFor(15, TimeUnit.SECONDS);
		if (!finished) {
			proc.destroyForcibly();
		}
		drainer.join(2000L);
		assertThat(finished).isTrue();
		return out.toString(StandardCharsets.UTF_8);
	}

	private JsonNode submitAndAwait(String language, String fileName, String code, String stdin) throws Exception {
		MvcResult submitRes = mockMvc.perform(post(ApiConstants.EXECUTIONS_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"workspaceId", workspace.getId(),
								"fileName", fileName,
								"language", language,
								"sourceCode", code,
								"stdin", stdin))))
				.andExpect(status().isAccepted())
				.andReturn();
		String execId = objectMapper.readTree(submitRes.getResponse().getContentAsString())
				.path("data").path("executionId").asText();

		long deadline = System.currentTimeMillis() + 20_000L;
		while (System.currentTimeMillis() < deadline) {
			MvcResult getRes = mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/" + execId)
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt))
					.andExpect(status().isOk())
					.andReturn();
			JsonNode data = objectMapper.readTree(getRes.getResponse().getContentAsString()).path("data");
			String statusText = data.path("status").asText();
			if (!Set.of("QUEUED", "STARTING", "COMPILING", "RUNNING").contains(statusText)) {
				return data;
			}
			Thread.sleep(75L);
		}
		throw new AssertionError("Timed out awaiting live container execution " + execId + " (" + language + ")");
	}

	private void awaitStdoutContains(String execId, String needle) throws Exception {
		long deadline = System.currentTimeMillis() + 15_000L;
		while (System.currentTimeMillis() < deadline) {
			MvcResult getRes = mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/" + execId)
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt))
					.andExpect(status().isOk())
					.andReturn();
			JsonNode data = objectMapper.readTree(getRes.getResponse().getContentAsString()).path("data");
			if (data.path("stdout").asText().contains(needle)) {
				return;
			}
			Thread.sleep(75L);
		}
		throw new AssertionError("Timed out awaiting stdout containing '" + needle + "' for " + execId);
	}

	private JsonNode awaitTerminalResult(String execId) throws Exception {
		long deadline = System.currentTimeMillis() + 20_000L;
		while (System.currentTimeMillis() < deadline) {
			MvcResult getRes = mockMvc.perform(get(ApiConstants.EXECUTIONS_BASE_PATH + "/" + execId)
							.header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt))
					.andExpect(status().isOk())
					.andReturn();
			JsonNode data = objectMapper.readTree(getRes.getResponse().getContentAsString()).path("data");
			String statusText = data.path("status").asText();
			if (!Set.of("QUEUED", "STARTING", "COMPILING", "RUNNING").contains(statusText)) {
				return data;
			}
			Thread.sleep(75L);
		}
		throw new AssertionError("Timed out awaiting terminal result for " + execId);
	}
}
