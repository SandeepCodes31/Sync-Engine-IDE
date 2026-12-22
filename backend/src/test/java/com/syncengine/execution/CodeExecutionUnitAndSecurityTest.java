package com.syncengine.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.syncengine.execution.adapter.CExecutionAdapter;
import com.syncengine.execution.adapter.CppExecutionAdapter;
import com.syncengine.execution.adapter.JavaExecutionAdapter;
import com.syncengine.execution.adapter.JavaScriptExecutionAdapter;
import com.syncengine.execution.adapter.LanguageExecutionAdapter.PreparedExecution;
import com.syncengine.execution.adapter.PythonExecutionAdapter;
import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.model.ExecutionLanguage;
import com.syncengine.execution.sandbox.DockerSandboxExecutor;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.ContainerExecutionSpec;
import com.syncengine.execution.sandbox.SandboxCommandExecutor.SandboxProbeResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies hardened Docker container flags, trusted per-language adapters,
 * and fail-closed probe behavior when container infrastructure is unavailable.
 */
class CodeExecutionUnitAndSecurityTest {

	@TempDir
	Path tempDir;

	private static ExecutionProperties defaultProperties(String dockerBinary) {
		return new ExecutionProperties(
				true,
				dockerBinary,
				"",
				4,
				12,
				2,
				60,
				20,
				5000L,
				10000L,
				60000L,
				102400,
				32768,
				1048576,
				1.0,
				32,
				1000L,
				"eclipse-temurin:21-jdk-alpine",
				256,
				"python:3.12-alpine",
				128,
				"gcc:14-bookworm",
				256,
				"node:22-alpine",
				128);
	}

	@Test
	void hardenedDockerCommandEnforcesAllContainerSecurityControls() {
		DockerSandboxExecutor executor = new DockerSandboxExecutor(defaultProperties("docker"));

		ContainerExecutionSpec spec = new ContainerExecutionSpec(
				"exec1234567890abcdef",
				"sync-exec-run-exec1234",
				"python:3.12-alpine",
				tempDir,
				List.of("python3", "-I", "-u", "/work/main.py"),
				new byte[0],
				5000L,
				128,
				1.0,
				32,
				1048576,
				false);

		List<String> cmd = executor.buildHardenedDockerCommand(spec);
		assertThat(cmd).containsSequence("docker", "run", "--rm", "--name", "sync-exec-run-exec1234", "--init");
		assertThat(cmd).containsSequence("--network", "none");
		assertThat(cmd).containsSequence("--user", "65534:65534");
		assertThat(cmd).contains("--cap-drop=ALL");
		assertThat(cmd).contains("--security-opt=no-new-privileges:true");
		assertThat(cmd).contains("--read-only");
		assertThat(cmd).contains("--pids-limit=32");
		assertThat(cmd).contains("--cpus=1.0");
		assertThat(cmd).contains("--memory=128m");
		assertThat(cmd).contains("--memory-swap=128m");
		assertThat(cmd).containsSequence("--workdir", "/work");
		assertThat(cmd).contains(tempDir.toAbsolutePath().normalize() + ":/work:ro");
		assertThat(cmd).doesNotContain("--privileged");
		assertThat(cmd.stream().anyMatch(arg -> arg.contains("docker.sock"))).isFalse();
		assertThat(cmd.stream().anyMatch(arg -> arg.contains("MONGODB") || arg.contains("REDIS") || arg.contains("JWT")))
				.isFalse();
	}

	@Test
	void languageAdaptersPrepareSafeCommandsAndJavaPublicClassNames() throws Exception {
		ExecutionProperties props = defaultProperties("docker");

		JavaExecutionAdapter javaAdapter = new JavaExecutionAdapter();
		Path javaDir = Files.createDirectory(tempDir.resolve("java-test"));
		PreparedExecution javaPrep = javaAdapter.prepare(
				javaDir,
				"package demo.app;\npublic class CustomSolver {\n  public static void main(String[] a) {}\n}\n",
				"WrongName.java",
				props);
		assertThat(javaDir.resolve("CustomSolver.java")).exists();
		assertThat(javaPrep.compileCommand()).isPresent();
		assertThat(javaPrep.compileCommand().get()).containsExactly(
				"javac", "-encoding", "UTF-8", "-d", "/work", "/work/CustomSolver.java");
		assertThat(javaPrep.runCommand()).containsExactly(
				"java", "-Xmx192m", "-cp", "/work", "demo.app.CustomSolver");
		assertThat(javaPrep.compileNeedsWritableWorkDir()).isTrue();
		assertThat(javaPrep.runNeedsWritableWorkDir()).isFalse();

		PythonExecutionAdapter pyAdapter = new PythonExecutionAdapter();
		Path pyDir = Files.createDirectory(tempDir.resolve("py-test"));
		PreparedExecution pyPrep = pyAdapter.prepare(pyDir, "print(input())", "app.py", props);
		assertThat(pyDir.resolve("main.py")).exists();
		assertThat(pyPrep.compileCommand()).isEmpty();
		assertThat(pyPrep.runCommand()).containsExactly("python3", "-I", "-u", "/work/main.py");

		CppExecutionAdapter cppAdapter = new CppExecutionAdapter();
		Path cppDir = Files.createDirectory(tempDir.resolve("cpp-test"));
		PreparedExecution cppPrep = cppAdapter.prepare(cppDir, "int main() { return 0; }", "sol.cpp", props);
		assertThat(cppDir.resolve("main.cpp")).exists();
		assertThat(cppPrep.compileCommand()).isPresent();
		assertThat(cppPrep.runCommand()).containsExactly("/usr/bin/stdbuf", "-o0", "-e0", "/work/main");

		CExecutionAdapter cAdapter = new CExecutionAdapter();
		Path cDir = Files.createDirectory(tempDir.resolve("c-test"));
		PreparedExecution cPrep = cAdapter.prepare(cDir, "int main() { return 0; }", "sol.c", props);
		assertThat(cDir.resolve("main.c")).exists();
		assertThat(cPrep.compileCommand()).isPresent();
		assertThat(cPrep.compileCommand().get()).contains("gcc");
		assertThat(cPrep.runCommand()).containsExactly("/usr/bin/stdbuf", "-o0", "-e0", "/work/main");

		JavaScriptExecutionAdapter jsAdapter = new JavaScriptExecutionAdapter();
		Path jsDir = Files.createDirectory(tempDir.resolve("js-test"));
		PreparedExecution jsPrep = jsAdapter.prepare(jsDir, "console.log(42)", "index.js", props);
		assertThat(jsDir.resolve("main.js")).exists();
		assertThat(jsPrep.compileCommand()).isEmpty();
		assertThat(jsPrep.runCommand()).containsExactly("node", "--max-old-space-size=96", "/work/main.js");
	}

	@Test
	void probeFailsClosedWhenContainerRuntimeIsUnavailable() {
		ExecutionProperties missingBinaryProps = defaultProperties("nonexistent-docker-binary-phase16");
		DockerSandboxExecutor executor = new DockerSandboxExecutor(missingBinaryProps);

		SandboxProbeResult probe = executor.probe(
				missingBinaryProps,
				Set.of(ExecutionLanguage.JAVA.resolveImage(missingBinaryProps)));

		assertThat(probe.daemonAvailable()).isFalse();
		assertThat(probe.availableImages()).isEmpty();
		assertThat(probe.statusMessage()).containsIgnoringCase("Docker");
	}
}
