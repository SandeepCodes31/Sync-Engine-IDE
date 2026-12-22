package com.syncengine.exception;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest
@ActiveProfiles("test")
@Import(GlobalExceptionHandlerTest.TestExceptionAndValidationController.class)
class GlobalExceptionHandlerTest {

	@Autowired
	private WebApplicationContext webApplicationContext;

	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
	}

	@Test
	void resourceNotFoundReturnsStructured404Response() throws Exception {
		mockMvc.perform(get("/test/errors/not-found"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.status").value(404))
				.andExpect(jsonPath("$.error").value("Not Found"))
				.andExpect(jsonPath("$.message").value("Sample resource was not found"))
				.andExpect(jsonPath("$.path").value("/test/errors/not-found"))
				.andExpect(jsonPath("$.timestamp").isNotEmpty());
	}

	@Test
	void unexpectedExceptionReturns500WithoutLeakingInternalDetails() throws Exception {
		mockMvc.perform(get("/test/errors/unexpected"))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.status").value(500))
				.andExpect(jsonPath("$.error").value("Internal Server Error"))
				.andExpect(jsonPath("$.message").value("An unexpected internal error occurred"))
				.andExpect(jsonPath("$.timestamp").isNotEmpty())
				.andExpect(content().string(not(containsString("Sensitive internal failure"))))
				.andExpect(content().string(not(containsString("IllegalStateException"))));
	}

	@Test
	void invalidRequestBodyTriggersValidationErrorResponse() throws Exception {
		String invalidPayload = """
				{
				  "name": " ",
				  "code": "a",
				  "count": null
				}
				""";

		mockMvc.perform(post("/test/errors/validate")
						.contentType(MediaType.APPLICATION_JSON)
						.content(invalidPayload))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.message").value("Validation failed"))
				.andExpect(jsonPath("$.validationErrors.name").isNotEmpty())
				.andExpect(jsonPath("$.validationErrors.code").isNotEmpty())
				.andExpect(jsonPath("$.validationErrors.count").isNotEmpty())
				.andExpect(jsonPath("$.timestamp").isNotEmpty());
	}

	@Test
	void validRequestBodyPassesValidation() throws Exception {
		String validPayload = """
				{
				  "name": "SyncWorkspace",
				  "code": "SYNC",
				  "count": 1
				}
				""";

		mockMvc.perform(post("/test/errors/validate")
						.contentType(MediaType.APPLICATION_JSON)
						.content(validPayload))
				.andExpect(status().isOk())
				.andExpect(content().string("ok"));
	}

	@Test
	void constraintViolationOnRequestParamReturns400() throws Exception {
		mockMvc.perform(get("/test/errors/param").param("tag", "ab"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.message").value("Constraint violation"))
				.andExpect(jsonPath("$.validationErrors").isMap())
				.andExpect(jsonPath("$.timestamp").isNotEmpty());
	}

	@Test
	void databaseUnavailableReturns503WithoutLeakingConnectionDetails() throws Exception {
		mockMvc.perform(get("/test/errors/db-down"))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.status").value(503))
				.andExpect(jsonPath("$.message").value("Database service is temporarily unavailable. Please try again later."))
				.andExpect(content().string(not(containsString("mongodb+srv"))))
				.andExpect(content().string(not(containsString("cluster0"))))
				.andExpect(jsonPath("$.timestamp").isNotEmpty());
	}

	@Test
	void duplicateKeyExceptionStillReturns409Conflict() throws Exception {
		mockMvc.perform(get("/test/errors/duplicate-key"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.status").value(409))
				.andExpect(jsonPath("$.message").value("A user with that username or email already exists"));
	}

	@RestController
	@Validated
	@RequestMapping("/test/errors")
	static class TestExceptionAndValidationController {

		@GetMapping("/not-found")
		String triggerNotFound() {
			throw new ResourceNotFoundException("Sample resource was not found");
		}

		@GetMapping("/unexpected")
		String triggerUnexpected() {
			throw new IllegalStateException("Sensitive internal failure");
		}

		@GetMapping("/db-down")
		String triggerDbDown() {
			throw new DataAccessResourceFailureException("Timed out connecting to mongodb+srv://user:secret@cluster0.example.net");
		}

		@GetMapping("/duplicate-key")
		String triggerDuplicateKey() {
			throw new DuplicateKeyException("E11000 duplicate key error");
		}

		@PostMapping("/validate")
		String validateBody(@Valid @RequestBody ValidationPayload payload) {
			return "ok";
		}

		@GetMapping("/param")
		String validateParam(@RequestParam @Size(min = 3, max = 10) String tag) {
			return tag;
		}
	}

	record ValidationPayload(
			@NotBlank(message = "name must not be blank") String name,
			@Size(min = 3, max = 10, message = "code must be 3-10 characters") String code,
			@NotNull(message = "count must not be null") Integer count) {
	}
}
