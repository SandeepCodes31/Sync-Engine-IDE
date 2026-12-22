package com.syncengine.dto.response;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@ActiveProfiles("test")
class ApiResponseTest {

	@Autowired
	private ObjectMapper objectMapper;

	@Test
	void successResponseSerializesExpectedFields() throws Exception {
		Instant fixedTime = Instant.parse("2026-12-01T12:30:00Z");
		ApiResponse<Map<String, String>> response = ApiResponse.success(
				"Operation completed",
				Map.of("key", "value"),
				fixedTime);

		String json = objectMapper.writeValueAsString(response);
		JsonNode tree = objectMapper.readTree(json);

		assertThat(tree.get("success").asBoolean()).isTrue();
		assertThat(tree.get("message").asString()).isEqualTo("Operation completed");
		assertThat(tree.get("data").get("key").asString()).isEqualTo("value");
		assertThat(tree.get("timestamp").asString()).isEqualTo("2026-12-01T12:30:00Z");
	}

	@Test
	void errorResponseSerializesExpectedFields() throws Exception {
		Instant fixedTime = Instant.parse("2026-12-01T12:30:00Z");
		ApiResponse<Void> response = ApiResponse.error("Request failed", fixedTime);

		String json = objectMapper.writeValueAsString(response);
		JsonNode tree = objectMapper.readTree(json);

		assertThat(tree.get("success").asBoolean()).isFalse();
		assertThat(tree.get("message").asString()).isEqualTo("Request failed");
		assertThat(tree.get("data").isNull()).isTrue();
		assertThat(tree.get("timestamp").asString()).isEqualTo("2026-12-01T12:30:00Z");
	}
}
