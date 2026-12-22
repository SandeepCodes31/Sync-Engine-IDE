package com.syncengine.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.constants.ApiConstants;
import com.syncengine.model.User;
import com.syncengine.repository.RefreshTokenRepository;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceRepository;
import java.util.LinkedHashMap;
import org.bson.types.ObjectId;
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

@SpringBootTest
@ActiveProfiles("test")
class WorkspaceIntegrationTest {

	@Autowired
	private WebApplicationContext webApplicationContext;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	@Autowired
	private RefreshTokenRepository refreshTokenRepository;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private ObjectMapper objectMapper;

	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();
		workspaceRepository.deleteAll();
		refreshTokenRepository.deleteAll();
		userRepository.deleteAll();
	}

	@Test
	void unauthenticatedWorkspaceRequestsAreRejected() throws Exception {
		mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH))
				.andExpect(status().isUnauthorized());

		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\"Unauth\"}"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void createsWorkspaceWithAuthenticatedOwnerAndValidatesInput() throws Exception {
		AuthUserContext owner = registerAndLogin("owner_dev", "owner@example.com");

		// Invalid blank workspace name
		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, bearer(owner.accessToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\" \",\"description\":\"desc\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.validationErrors.name").isNotEmpty());

		// Valid creation; extra ownerId in body must be ignored in favor of JWT principal
		String createBody = """
				{
				  "name": "Sync Core",
				  "description": "CRDT and sync engine core",
				  "ownerId": "spoofed-owner-id"
				}
				""";

		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, bearer(owner.accessToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content(createBody))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.data.id").isNotEmpty())
				.andExpect(jsonPath("$.data.name").value("Sync Core"))
				.andExpect(jsonPath("$.data.description").value("CRDT and sync engine core"))
				.andExpect(jsonPath("$.data.ownerId").value(owner.userId()))
				.andExpect(jsonPath("$.data.currentUserRole").value("OWNER"))
				.andExpect(jsonPath("$.data.memberCount").value(1))
				.andExpect(jsonPath("$.data.members", hasSize(1)))
				.andExpect(jsonPath("$.data.members[0].userId").value(owner.userId()))
				.andExpect(jsonPath("$.data.members[0].role").value("OWNER"))
				.andExpect(content().string(not(containsString("passwordHash"))));
	}

	@Test
	void listsOnlyUserWorkspacesOrderedByRecentUpdate() throws Exception {
		AuthUserContext alice = registerAndLogin("alice", "alice@example.com");
		AuthUserContext bob = registerAndLogin("bob", "bob@example.com");

		mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, bearer(alice.accessToken())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data", hasSize(0)));

		String firstId = createWorkspace(alice.accessToken(), "Alpha Workspace", "First");
		String secondId = createWorkspace(alice.accessToken(), "Beta Workspace", "Second");
		createWorkspace(bob.accessToken(), "Bob Private", "Should not appear for Alice");

		// Update first workspace so it becomes most recently updated
		mockMvc.perform(put(ApiConstants.WORKSPACES_BASE_PATH + "/" + firstId)
						.header(HttpHeaders.AUTHORIZATION, bearer(alice.accessToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\"Alpha Workspace Updated\",\"description\":\"Updated\"}"))
				.andExpect(status().isOk());

		mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, bearer(alice.accessToken())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data", hasSize(2)))
				.andExpect(jsonPath("$.data[0].id").value(firstId))
				.andExpect(jsonPath("$.data[0].currentUserRole").value("OWNER"))
				.andExpect(jsonPath("$.data[1].id").value(secondId));
	}

	@Test
	void enforcesWorkspaceAccessValidationAndNotFoundRules() throws Exception {
		AuthUserContext owner = registerAndLogin("owner_one", "owner1@example.com");
		AuthUserContext outsider = registerAndLogin("outsider", "outsider@example.com");

		String workspaceId = createWorkspace(owner.accessToken(), "Private Repo", "Internal");

		// Invalid ObjectId
		mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH + "/not-a-valid-id")
						.header(HttpHeaders.AUTHORIZATION, bearer(owner.accessToken())))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.success").value(false));

		// Nonexistent ObjectId
		mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH + "/" + new ObjectId().toHexString())
						.header(HttpHeaders.AUTHORIZATION, bearer(owner.accessToken())))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.success").value(false));

		// Non-member cannot access
		mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId)
						.header(HttpHeaders.AUTHORIZATION, bearer(outsider.accessToken())))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.success").value(false));

		// Owner accesses details cleanly
		mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId)
						.header(HttpHeaders.AUTHORIZATION, bearer(owner.accessToken())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.name").value("Private Repo"))
				.andExpect(jsonPath("$.data.members", hasSize(1)));
	}

	@Test
	void enforcesRoleMatrixAcrossMemberManagementUpdateLeaveAndDelete() throws Exception {
		AuthUserContext owner = registerAndLogin("owner_u", "owner.u@example.com");
		AuthUserContext admin = registerAndLogin("admin_u", "admin.u@example.com");
		AuthUserContext member = registerAndLogin("member_u", "member.u@example.com");
		AuthUserContext extra = registerAndLogin("extra_u", "extra.u@example.com");

		String workspaceId = createWorkspace(owner.accessToken(), "Team Sync", "Collab");

		// Add unknown user -> 404
		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members")
						.header(HttpHeaders.AUTHORIZATION, bearer(owner.accessToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"missing@example.com\"}"))
				.andExpect(status().isNotFound());

		// Owner adds admin & member (both start as MEMBER)
		addMember(owner.accessToken(), workspaceId, admin.email());
		addMember(owner.accessToken(), workspaceId, member.email());

		// Duplicate add -> 409
		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members")
						.header(HttpHeaders.AUTHORIZATION, bearer(owner.accessToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"" + member.email() + "\"}"))
				.andExpect(status().isConflict());

		// Standard member cannot update workspace, add members, change roles, remove, or delete
		mockMvc.perform(put(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId)
						.header(HttpHeaders.AUTHORIZATION, bearer(member.accessToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\"Hacked\",\"description\":\"\"}"))
				.andExpect(status().isForbidden());

		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members")
						.header(HttpHeaders.AUTHORIZATION, bearer(member.accessToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"" + extra.email() + "\"}"))
				.andExpect(status().isForbidden());

		mockMvc.perform(delete(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId)
						.header(HttpHeaders.AUTHORIZATION, bearer(member.accessToken())))
				.andExpect(status().isForbidden());

		// Member CAN view members list
		mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members")
						.header(HttpHeaders.AUTHORIZATION, bearer(member.accessToken())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data", hasSize(3)));

		// Owner promotes admin_u to ADMIN
		mockMvc.perform(put(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members/" + admin.userId() + "/role")
						.header(HttpHeaders.AUTHORIZATION, bearer(owner.accessToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"role\":\"ADMIN\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.role").value("ADMIN"));

		// Owner cannot assign OWNER role or change own role or send invalid role
		mockMvc.perform(put(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members/" + member.userId() + "/role")
						.header(HttpHeaders.AUTHORIZATION, bearer(owner.accessToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"role\":\"OWNER\"}"))
				.andExpect(status().isBadRequest());

		mockMvc.perform(put(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members/" + owner.userId() + "/role")
						.header(HttpHeaders.AUTHORIZATION, bearer(owner.accessToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"role\":\"ADMIN\"}"))
				.andExpect(status().isBadRequest());

		// Admin cannot change roles or delete workspace or remove owner
		mockMvc.perform(put(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members/" + member.userId() + "/role")
						.header(HttpHeaders.AUTHORIZATION, bearer(admin.accessToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"role\":\"ADMIN\"}"))
				.andExpect(status().isForbidden());

		mockMvc.perform(delete(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId)
						.header(HttpHeaders.AUTHORIZATION, bearer(admin.accessToken())))
				.andExpect(status().isForbidden());

		mockMvc.perform(delete(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members/" + owner.userId())
						.header(HttpHeaders.AUTHORIZATION, bearer(admin.accessToken())))
				.andExpect(status().isForbidden());

		// Admin CAN update workspace and add/remove a MEMBER
		mockMvc.perform(put(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId)
						.header(HttpHeaders.AUTHORIZATION, bearer(admin.accessToken()))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"name\":\"Team Sync v2\",\"description\":\"Updated by admin\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.name").value("Team Sync v2"))
				.andExpect(jsonPath("$.data.currentUserRole").value("ADMIN"));

		addMember(admin.accessToken(), workspaceId, extra.email());

		mockMvc.perform(delete(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members/" + extra.userId())
						.header(HttpHeaders.AUTHORIZATION, bearer(admin.accessToken())))
				.andExpect(status().isOk());

		// Removing nonexistent member -> 404
		mockMvc.perform(delete(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members/" + extra.userId())
						.header(HttpHeaders.AUTHORIZATION, bearer(owner.accessToken())))
				.andExpect(status().isNotFound());

		// Member and Admin can leave; Owner cannot leave
		mockMvc.perform(delete(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members/me")
						.header(HttpHeaders.AUTHORIZATION, bearer(member.accessToken())))
				.andExpect(status().isOk());

		mockMvc.perform(delete(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members/me")
						.header(HttpHeaders.AUTHORIZATION, bearer(admin.accessToken())))
				.andExpect(status().isOk());

		mockMvc.perform(delete(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members/me")
						.header(HttpHeaders.AUTHORIZATION, bearer(owner.accessToken())))
				.andExpect(status().isBadRequest());

		// Owner deletes workspace
		mockMvc.perform(delete(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId)
						.header(HttpHeaders.AUTHORIZATION, bearer(owner.accessToken())))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true));

		assertThat(workspaceRepository.findById(workspaceId)).isEmpty();
	}

	private AuthUserContext registerAndLogin(String username, String email) throws Exception {
		String registerBody = objectMapper.writeValueAsString(new LinkedHashMap<String, String>() {{
			put("username", username);
			put("email", email);
			put("password", "StrongPass123");
		}});
		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content(registerBody))
				.andExpect(status().isCreated());

		String loginBody = objectMapper.writeValueAsString(new LinkedHashMap<String, String>() {{
			put("email", email);
			put("password", "StrongPass123");
		}});
		MvcResult loginResult = mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content(loginBody))
				.andExpect(status().isOk())
				.andReturn();

		JsonNode root = objectMapper.readTree(loginResult.getResponse().getContentAsString());
		String accessToken = root.get("data").get("accessToken").asString();
		User saved = userRepository.findByEmail(email).orElseThrow();
		return new AuthUserContext(saved.getId(), saved.getEmail(), accessToken);
	}

	private String createWorkspace(String token, String name, String description) throws Exception {
		String body = objectMapper.writeValueAsString(new LinkedHashMap<String, String>() {{
			put("name", name);
			put("description", description);
		}});
		MvcResult result = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, bearer(token))
						.contentType(MediaType.APPLICATION_JSON)
						.content(body))
				.andExpect(status().isCreated())
				.andReturn();

		JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
		return root.get("data").get("id").asString();
	}

	private void addMember(String token, String workspaceId, String email) throws Exception {
		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members")
						.header(HttpHeaders.AUTHORIZATION, bearer(token))
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"" + email + "\"}"))
				.andExpect(status().isCreated());
	}

	private String bearer(String token) {
		return "Bearer " + token;
	}

	private record AuthUserContext(String userId, String email, String accessToken) {
	}
}
