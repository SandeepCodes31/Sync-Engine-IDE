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
		ExecutionProperties execProps = new ExecutionProperties(4, 12, 2, 60, 20, 102400, 32768, 1048576, 60000L);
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

		// TEST 5: Java Scanner.nextLine() + nextInt() + nextDouble() multi-input
		ProviderExecutionResult javaMultiRes = provider.execute(new ProviderExecutionRequest(
				"live-java-multi",
				ExecutionLanguage.JAVA,
				ExecutionLanguage.JAVA.onlineCompilerId(),
				"""
				import java.util.Scanner;
				public class Main {
				    public static void main(String[] args) {
				        Scanner sc = new Scanner(System.in);
				        System.out.print("Name: ");
				        String name = sc.nextLine();
				        System.out.print("Age: ");
				        int age = sc.nextInt();
				        System.out.print("Salary: ");
				        double salary = sc.nextDouble();
				        System.out.println("\\n" + name + "|" + age + "|" + salary);
				    }
				}
				""",
				"Sample User\n42\n100.5\n",
				15,
				512,
				false));
		assertThat(javaMultiRes.status()).isEqualTo(ExecutionStatus.COMPLETED);
		assertThat(javaMultiRes.stdout()).contains("Sample User|42|100.5");

		// TEST 6: Java BufferedReader
		ProviderExecutionResult brRes = provider.execute(new ProviderExecutionRequest(
				"live-java-br",
				ExecutionLanguage.JAVA,
				ExecutionLanguage.JAVA.onlineCompilerId(),
				"""
				import java.io.*;
				public class Main {
				    public static void main(String[] args) throws Exception {
				        BufferedReader br = new BufferedReader(new InputStreamReader(System.in));
				        String line = br.readLine();
				        System.out.println("BR:" + line);
				    }
				}
				""",
				"Buffered Hello World\n",
				15,
				512,
				false));
		assertThat(brRes.status()).isEqualTo(ExecutionStatus.COMPLETED);
		assertThat(brRes.stdout().trim()).isEqualTo("BR:Buffered Hello World");

		// TEST 7: Java Scanner with NO stdin fails honestly with NoSuchElementException (proving Model A)
		ProviderExecutionResult noStdinRes = provider.execute(new ProviderExecutionRequest(
				"live-java-eof",
				ExecutionLanguage.JAVA,
				ExecutionLanguage.JAVA.onlineCompilerId(),
				"""
				import java.util.Scanner;
				public class Main {
				    public static void main(String[] args) {
				        Scanner sc = new Scanner(System.in);
				        System.out.print("Enter input: ");
				        String val = sc.nextLine();
				        System.out.println(val);
				    }
				}
				""",
				"",
				15,
				512,
				false));
		assertThat(noStdinRes.status()).isEqualTo(ExecutionStatus.RUNTIME_ERROR);
		assertThat(noStdinRes.stderr()).contains("NoSuchElementException");

		// TEST 7b: Invalid numeric input triggers InputMismatchException cleanly
		ProviderExecutionResult invalidIntRes = provider.execute(new ProviderExecutionRequest(
				"live-java-mismatch",
				ExecutionLanguage.JAVA,
				ExecutionLanguage.JAVA.onlineCompilerId(),
				"""
				import java.util.Scanner;
				public class Main {
				    public static void main(String[] args) {
				        Scanner sc = new Scanner(System.in);
				        int n = sc.nextInt();
				        System.out.println(n);
				    }
				}
				""",
				"not_a_number\n",
				15,
				512,
				false));
		assertThat(invalidIntRes.status()).isEqualTo(ExecutionStatus.RUNTIME_ERROR);
		assertThat(invalidIntRes.stderr()).contains("InputMismatchException");

		// TEST 8: Python multi-line input() with spaces & special characters
		ProviderExecutionResult pyMultiRes = provider.execute(new ProviderExecutionRequest(
				"live-py-input",
				ExecutionLanguage.PYTHON,
				ExecutionLanguage.PYTHON.onlineCompilerId(),
				"name = input('Label: ')\ncount = int(input('Count: '))\nprint(f'PY:{name}:{count}')\n",
				"Test @#$ Item\n42\n",
				15,
				256,
				false));
		assertThat(pyMultiRes.status()).isEqualTo(ExecutionStatus.COMPLETED);
		assertThat(pyMultiRes.stdout()).contains("PY:Test @#$ Item:42");

		// TEST 9: C scanf
		ProviderExecutionResult cScanfRes = provider.execute(new ProviderExecutionRequest(
				"live-c-scanf",
				ExecutionLanguage.C,
				ExecutionLanguage.C.onlineCompilerId(),
				"""
				#include <stdio.h>
				int main() {
				    char label[100];
				    int count;
				    scanf("%99s", label);
				    scanf("%d", &count);
				    printf("C:%s:%d\\n", label, count);
				    return 0;
				}
				""",
				"ItemOne\n42\n",
				15,
				256,
				false));
		assertThat(cScanfRes.status()).isEqualTo(ExecutionStatus.COMPLETED);
		assertThat(cScanfRes.stdout().trim()).isEqualTo("C:ItemOne:42");

		// TEST 10: C++ cin
		ProviderExecutionResult cppCinRes = provider.execute(new ProviderExecutionRequest(
				"live-cpp-cin",
				ExecutionLanguage.CPP,
				ExecutionLanguage.CPP.onlineCompilerId(),
				"""
				#include <iostream>
				using namespace std;
				int main() {
				    string label;
				    int count;
				    cin >> label >> count;
				    cout << "CPP:" << label << ":" << count << endl;
				    return 0;
				}
				""",
				"ItemTwo\n42\n",
				15,
				256,
				false));
		assertThat(cppCinRes.status()).isEqualTo(ExecutionStatus.COMPLETED);
		assertThat(cppCinRes.stdout().trim()).isEqualTo("CPP:ItemTwo:42");

		// TEST 11: JavaScript fs.readFileSync(0, 'utf8')
		ProviderExecutionResult jsStdinRes = provider.execute(new ProviderExecutionRequest(
				"live-js-stdin",
				ExecutionLanguage.JAVASCRIPT,
				ExecutionLanguage.JAVASCRIPT.onlineCompilerId(),
				"const fs = require('fs'); console.log('JS:' + fs.readFileSync(0, 'utf8').trim());\n",
				"Sample JS Input\n",
				15,
				256,
				false));
		assertThat(jsStdinRes.status()).isEqualTo(ExecutionStatus.COMPLETED);
		assertThat(jsStdinRes.stdout().trim()).isEqualTo("JS:Sample JS Input");

		// TEST 12: Compilation Error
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
