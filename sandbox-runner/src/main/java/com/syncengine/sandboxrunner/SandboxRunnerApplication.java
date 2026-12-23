package com.syncengine.sandboxrunner;

import com.syncengine.sandboxrunner.config.SandboxRunnerProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(SandboxRunnerProperties.class)
public class SandboxRunnerApplication {

	public static void main(String[] args) {
		SpringApplication.run(SandboxRunnerApplication.class, args);
	}
}
