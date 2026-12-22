package com.syncengine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest
@ActiveProfiles("test")
class SyncEngineApplicationTests {

	@Autowired
	private Environment environment;

	@Autowired
	private WebApplicationContext webApplicationContext;

	@Test
	void contextLoads() {
		assertThat(webApplicationContext).isNotNull();
	}

	@Test
	void applicationConfigurationIsLoaded() {
		assertThat(environment.getProperty("spring.application.name")).isEqualTo("sync-engine");
		assertThat(environment.getProperty("server.port")).isEqualTo("8080");
	}

	@Test
	void actuatorHealthEndpointReturnsUpWithoutDetails() throws Exception {
		MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();

		mockMvc.perform(get("/actuator/health"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("UP"))
				.andExpect(jsonPath("$.components").doesNotExist());
	}

	@Test
	void actuatorInfoEndpointReturnsProjectMetadata() throws Exception {
		MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();

		mockMvc.perform(get("/actuator/info"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.app.name").value("Sync Engine"))
				.andExpect(jsonPath("$.app.version").value("0.1.0"))
				.andExpect(jsonPath("$.app.description").isNotEmpty())
				.andExpect(jsonPath("$.app.stage").isNotEmpty());
	}
}
