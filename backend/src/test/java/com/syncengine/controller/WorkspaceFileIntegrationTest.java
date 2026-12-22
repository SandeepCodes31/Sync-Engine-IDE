package com.syncengine.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.constants.ApiConstants;
import com.syncengine.model.User;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.repository.RefreshTokenRepository;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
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
class WorkspaceFileIntegrationTest {

	@Autowired
	private WebApplicationContext webApplicationContext;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	@Autowired
	private WorkspaceFileRepository workspaceFileRepository;

	@Autowired
	private RefreshTokenRepository refreshTokenRepository;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private ObjectMapper objectMapper;

	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		refreshTokenRepository.deleteAll();
		userRepository.deleteAll();
	}

	@Test
	void fileEndpointsRequireAuthentication() throws Exception {
		String workspaceId = new ObjectId().toHexString();
		mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/files"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.status").value(401));
	}

	@Test
	void memberCanCreateReadSaveRenameAndDeleteFilesAndFoldersWithPersistence() throws Exception {
		String ownerToken = registerAndLogin("file_owner", "owner_files@example.com", "StrongPass!1");
		String memberToken = registerAndLogin("file_member", "member_files@example.com", "StrongPass!2");
		String outsiderToken = registerAndLogin("file_outsider", "outsider_files@example.com", "StrongPass!3");

		String workspaceId = createWorkspace(ownerToken, "Editor Repo", "Collaborative files");
		addMember(ownerToken, workspaceId, "member_files@example.com");

		// Outsider cannot read tree or create file
		mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/files")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderToken))
				.andExpect(status().isForbidden());

		// Member creates folder /src
		MvcResult folderRes = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/folders")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("name", "src"))))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.name").value("src"))
				.andExpect(jsonPath("$.data.path").value("/src"))
				.andExpect(jsonPath("$.data.type").value("FOLDER"))
				.andReturn();
		String srcFolderId = objectMapper.readTree(folderRes.getResponse().getContentAsString())
				.path("data").path("id").asText();

		// Create file /src/Main.java
		Map<String, Object> filePayload = new LinkedHashMap<>();
		filePayload.put("name", "Main.java");
		filePayload.put("parentId", srcFolderId);
		filePayload.put("content", "public class Main {}");
		MvcResult fileRes = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/files")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(filePayload)))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.name").value("Main.java"))
				.andExpect(jsonPath("$.data.path").value("/src/Main.java"))
				.andExpect(jsonPath("$.data.language").value("java"))
				.andExpect(jsonPath("$.data.revision").value(0))
				.andReturn();
		String mainFileId = objectMapper.readTree(fileRes.getResponse().getContentAsString())
				.path("data").path("id").asText();

		// Tree reflects nested hierarchy
		mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/files")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data", hasSize(1)))
				.andExpect(jsonPath("$.data[0].name").value("src"))
				.andExpect(jsonPath("$.data[0].children", hasSize(1)))
				.andExpect(jsonPath("$.data[0].children[0].name").value("Main.java"));

		// Save content updates MongoDB and increments revision
		mockMvc.perform(put(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/files/" + mainFileId + "/content")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"content", "public class Main { public static void main(String[] args) {} }",
								"expectedRevision", 0))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.revision").value(1));

		// Stale revision save returns 409 Conflict
		mockMvc.perform(put(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/files/" + mainFileId + "/content")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"content", "stale overwrite",
								"expectedRevision", 0))))
				.andExpect(status().isConflict());

		// Rename folder /src -> /app cascades child path /app/Main.java
		mockMvc.perform(patch(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/files/" + srcFolderId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("name", "app"))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.path").value("/app"));

		WorkspaceFile updatedChild = workspaceFileRepository.findById(mainFileId).orElseThrow();
		assertThat(updatedChild.getPath()).isEqualTo("/app/Main.java");

		// Rename file Main.java -> app.ts updates language automatically
		mockMvc.perform(patch(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/files/" + mainFileId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("name", "app.ts"))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.path").value("/app/app.ts"))
				.andExpect(jsonPath("$.data.language").value("typescript"));

		// Delete folder removes folder and descendant
		mockMvc.perform(delete(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/files/" + srcFolderId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken))
				.andExpect(status().isOk());

		assertThat(workspaceFileRepository.findByWorkspaceIdOrderByTypeAscNameAsc(workspaceId)).isEmpty();
	}

	@Test
	void validatesPathTraversalDuplicateNamesAndCrossWorkspaceIsolation() throws Exception {
		String token = registerAndLogin("sec_owner", "sec_files@example.com", "StrongPass!4");
		String ws1 = createWorkspace(token, "WS One", "First");
		String ws2 = createWorkspace(token, "WS Two", "Second");

		// Path traversal blocked
		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + ws1 + "/files")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("name", "../secrets.txt"))))
				.andExpect(status().isBadRequest());

		// Slash in name blocked
		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + ws1 + "/folders")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("name", "a/b"))))
				.andExpect(status().isBadRequest());

		// Duplicate name in same folder blocked
		MvcResult created = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + ws1 + "/files")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("name", "README.md"))))
				.andExpect(status().isCreated())
				.andReturn();
		String ws1FileId = objectMapper.readTree(created.getResponse().getContentAsString())
				.path("data").path("id").asText();

		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + ws1 + "/files")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("name", "readme.md"))))
				.andExpect(status().isConflict());

		// Cross-workspace access via ws2 with ws1 fileId rejected
		mockMvc.perform(get(ApiConstants.WORKSPACES_BASE_PATH + "/" + ws2 + "/files/" + ws1FileId)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
				.andExpect(status().isNotFound());
	}

	@Test
	void supportsBatchFolderImportMoveAndDuplicateWithConflictAndCycleProtection() throws Exception {
		Instant now = Instant.now();
		User owner = userRepository.save(new User("import_owner", "import_owner@example.com", "hash", now, now, true));
		User outsider = userRepository.save(new User("import_outsider", "import_outsider@example.com", "hash", now, now, true));
		String token = jwtService.generateAccessToken(owner);
		String outsiderToken = jwtService.generateAccessToken(outsider);
		String wsId = createWorkspace(token, "Import Studio", "Folder import & organize");

		// 1. Import nested hierarchy: MyProject/src/main/App.java, MyProject/README.md
		MvcResult importRes = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + wsId + "/files/import")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"conflictStrategy", "RENAME",
								"entries", java.util.List.of(
										Map.of("relativePath", "MyProject/src/main/App.java", "content", "public class App {}"),
										Map.of("relativePath", "MyProject/README.md", "content", "# My Project"),
										Map.of("relativePath", "../evil.txt", "content", "bad"))))))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.importedFiles", hasSize(2)))
				.andExpect(jsonPath("$.data.createdFolders", hasSize(3)))
				.andExpect(jsonPath("$.data.errors", hasSize(1)))
				.andReturn();

		JsonNode importData = objectMapper.readTree(importRes.getResponse().getContentAsString()).path("data");
		String appFileId = importData.path("importedFiles").get(0).path("id").asText();
		String myProjectFolderId = importData.path("createdFolders").get(0).path("id").asText();
		String srcFolderId = importData.path("createdFolders").get(1).path("id").asText();

		// 2. Duplicate file -> creates "App (copy).java" cleanly
		MvcResult dupRes = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + wsId + "/files/" + appFileId + "/duplicate")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.name").value("App (copy).java"))
				.andReturn();
		String dupFileId = objectMapper.readTree(dupRes.getResponse().getContentAsString()).path("data").path("id").asText();

		// 3. Re-importing App.java with RENAME disambiguates -> App (1).java
		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + wsId + "/files/import")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"conflictStrategy", "RENAME",
								"entries", java.util.List.of(
										Map.of("relativePath", "MyProject/src/main/App.java", "content", "public class AppV2 {}"))))))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.importedFiles[0].name").value("App (1).java"));

		// 4. Move duplicated file to workspace root -> /App (copy).java
		mockMvc.perform(patch(ApiConstants.WORKSPACES_BASE_PATH + "/" + wsId + "/files/" + dupFileId + "/move")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.path").value("/App (copy).java"));

		// 5. Reject circular folder move (moving MyProject inside src)
		mockMvc.perform(patch(ApiConstants.WORKSPACES_BASE_PATH + "/" + wsId + "/files/" + myProjectFolderId + "/move")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("targetParentId", srcFolderId))))
				.andExpect(status().isBadRequest());

		// 6. Outsider import rejected -> 403
		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + wsId + "/files/import")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + outsiderToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"entries", java.util.List.of(Map.of("relativePath", "x.txt", "content", "1"))))))
				.andExpect(status().isForbidden());
	}

	private String registerAndLogin(String username, String email, String password) throws Exception {
		mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/register")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"username", username,
								"email", email,
								"password", password,
								"confirmPassword", password))))
				.andExpect(status().isCreated());

		MvcResult loginResult = mockMvc.perform(post(ApiConstants.AUTH_BASE_PATH + "/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"email", email,
								"password", password))))
				.andExpect(status().isOk())
				.andReturn();

		JsonNode json = objectMapper.readTree(loginResult.getResponse().getContentAsString());
		return json.path("data").path("accessToken").asText();
	}

	private String createWorkspace(String token, String name, String description) throws Exception {
		MvcResult result = mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH)
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of(
								"name", name,
								"description", description))))
				.andExpect(status().isCreated())
				.andReturn();
		return objectMapper.readTree(result.getResponse().getContentAsString())
				.path("data").path("id").asText();
	}

	private void addMember(String ownerToken, String workspaceId, String email) throws Exception {
		mockMvc.perform(post(ApiConstants.WORKSPACES_BASE_PATH + "/" + workspaceId + "/members")
						.header(HttpHeaders.AUTHORIZATION, "Bearer " + ownerToken)
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(Map.of("email", email))))
				.andExpect(status().isCreated());
	}
}
