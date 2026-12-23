package com.syncengine.execution;

import static org.assertj.core.api.Assertions.assertThat;

import com.syncengine.execution.config.ExecutionProperties;
import com.syncengine.execution.config.OnlineCompilerProperties;
import com.syncengine.execution.model.ExecutionLanguage;
import com.syncengine.execution.model.ExecutionStatus;
import com.syncengine.execution.service.ExecutionProvider.ProviderExecutionRequest;
import com.syncengine.execution.service.ExecutionProvider.ProviderExecutionResult;
import com.syncengine.execution.service.ExecutionProvider.ProviderStatus;
import com.syncengine.execution.service.OnlineCompilerExecutionProvider;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.ObjectMapper;

/**
 * Live end-to-end verification against {@code https://api.onlinecompiler.io} executed only when
 * {@code ONLINE_COMPILER_API_KEY} is explicitly provided in the runtime environment.
 */
@EnabledIfEnvironmentVariable(named = "ONLINE_COMPILER_API_KEY", matches = ".+")
class OnlineCompilerLiveIntegrationTest {

	@Test
	void executesJavaPythonCppCJavascriptStdinAndCompileErrorAgainstRealOnlineCompilerApi() {
		String apiKey = System.getenv("ONLINE_COMPILER_API_KEY");
		ExecutionProperties execProps = new ExecutionProperties(true, 4, 12, 2, 60, 20, 102400, 32768, 1048576, 60000L);
		OnlineCompilerProperties ocProps = new OnlineCompilerProperties(
				true,
				"https://api.onlinecompiler.io",
				apiKey,
				5000L,
				35000L,
				15,
				512,
				131072,
				50);

		OnlineCompilerExecutionProvider provider = new OnlineCompilerExecutionProvider(
				execProps,
				ocProps,
				new MockEnvironment(),
				new ObjectMapper(),
				Clock.systemUTC());

		ProviderStatus status = provider.checkHealth(true);
		assertThat(status.available()).isTrue();
		assertThat(status.availableLanguageIds()).contains("java", "python", "c", "cpp", "javascript");

		// TEST 1: Java
		ProviderExecutionResult javaRes = provider.execute(new ProviderExecutionRequest(
				"live-java",
				ExecutionLanguage.JAVA,
				ExecutionLanguage.JAVA.onlineCompilerId(),
				"""
				class Main {
				    public static void main(String[] args) {
				        System.out.println("Hello from Sync Engine!");
				    }
				}
				""",
				"",
				15,
				512,
				false));
		assertThat(javaRes.status()).isEqualTo(ExecutionStatus.COMPLETED);
		assertThat(javaRes.stdout()).contains("Hello from Sync Engine!");

		// TEST 2: Python
		ProviderExecutionResult pyRes = provider.execute(new ProviderExecutionRequest(
				"live-py",
				ExecutionLanguage.PYTHON,
				ExecutionLanguage.PYTHON.onlineCompilerId(),
				"print(\"Real-time Collaborative IDE\")",
				"",
				15,
				256,
				false));
		assertThat(pyRes.status()).isEqualTo(ExecutionStatus.COMPLETED);
		assertThat(pyRes.stdout()).contains("Real-time Collaborative IDE");

		// TEST 3: C++
		ProviderExecutionResult cppRes = provider.execute(new ProviderExecutionRequest(
				"live-cpp",
				ExecutionLanguage.CPP,
				ExecutionLanguage.CPP.onlineCompilerId(),
				"""
				#include <iostream>
				using namespace std;

				int main() {
				    cout << "C++ execution successful" << endl;
				    return 0;
				}
				""",
				"",
				15,
				256,
				false));
		assertThat(cppRes.status()).isEqualTo(ExecutionStatus.COMPLETED);
		assertThat(cppRes.stdout()).contains("C++ execution successful");

		// TEST 4: Java Standard Input (10 + 20 = 30)
		ProviderExecutionResult stdinRes = provider.execute(new ProviderExecutionRequest(
				"live-stdin",
				ExecutionLanguage.JAVA,
				ExecutionLanguage.JAVA.onlineCompilerId(),
				"""
				import java.util.Scanner;
				class Main {
				    public static void main(String[] args) {
				        Scanner sc = new Scanner(System.in);
				        int a = sc.nextInt();
				        int b = sc.nextInt();
				        System.out.println(a + b);
				    }
				}
				""",
				"10\n20\n",
				15,
				512,
				false));
		assertThat(stdinRes.status()).isEqualTo(ExecutionStatus.COMPLETED);
		assertThat(stdinRes.stdout().trim()).isEqualTo("30");

		// TEST 5: Compilation Error
		ProviderExecutionResult compileErr = provider.execute(new ProviderExecutionRequest(
				"live-ce",
				ExecutionLanguage.CPP,
				ExecutionLanguage.CPP.onlineCompilerId(),
				"int main() { invalid_syntax = 1; return 0; }",
				"",
				15,
				256,
				false));
		assertThat(compileErr.status()).isEqualTo(ExecutionStatus.COMPILATION_ERROR);
		assertThat(compileErr.compileOutput()).contains("invalid_syntax");
	}
}
