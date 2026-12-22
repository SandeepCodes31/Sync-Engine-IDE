package com.syncengine.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.syncengine.model.User;
import com.syncengine.repository.UserRepository;
import com.syncengine.security.JwtService;
import com.syncengine.settings.repository.UserPreferencesRepository;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.gridfs.GridFsTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest
@ActiveProfiles("test")
class ProfilePhotoIntegrationTest {

	private static final byte[] SAMPLE_PNG = new byte[] {
		(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
		0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
	};

	private static final byte[] SAMPLE_JPEG = new byte[] {
		(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0,
		0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01
	};

	private static final byte[] SAMPLE_WEBP = new byte[] {
		'R', 'I', 'F', 'F', 0x24, 0x00, 0x00, 0x00,
		'W', 'E', 'B', 'P', 'V', 'P', '8', ' '
	};

	@Autowired
	private WebApplicationContext webApplicationContext;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private UserPreferencesRepository preferencesRepository;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private GridFsTemplate gridFsTemplate;

	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
				.apply(springSecurity())
				.build();
		gridFsTemplate.delete(Query.query(Criteria.where("metadata.purpose").is("profile_photo")));
		preferencesRepository.deleteAll();
		userRepository.deleteAll();
	}

	private User createUser(String username, String email) {
		Instant now = Instant.now();
		User user = new User(username, email, passwordEncoder.encode("Password123"), now, now, true);
		return userRepository.save(user);
	}

	@Test
	void uploadsUpdatesPersistsAndCleansUpProfilePhotosViaGridFsAndAuthMe() throws Exception {
		User alice = createUser("alice_photo", "alice-photo@example.com");
		User bob = createUser("bob_photo", "bob-photo@example.com");
		String aliceToken = jwtService.generateAccessToken(alice);
		String bobToken = jwtService.generateAccessToken(bob);

		MockMultipartFile pngFile = new MockMultipartFile(
				"file", "avatar.png", MediaType.IMAGE_PNG_VALUE, SAMPLE_PNG);

		mockMvc.perform(multipart("/api/v1/settings/profile/photo")
						.file(pngFile)
						.header("Authorization", "Bearer " + aliceToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.profile.profilePhotoUrl").isString());

		User afterFirstUpload = userRepository.findById(alice.getId()).orElseThrow();
		String firstFileId = afterFirstUpload.getProfilePhotoFileId();
		String firstPhotoUrl = afterFirstUpload.getProfilePhotoUrl();
		assertThat(firstFileId).isNotBlank();
		assertThat(firstPhotoUrl).isEqualTo("/api/v1/profile-photos/" + firstFileId);

		// Bob still has no photo
		User bobAfter = userRepository.findById(bob.getId()).orElseThrow();
		assertThat(bobAfter.getProfilePhotoUrl()).isNull();

		// Stored photo is reflected in /auth/me and /settings, and readable via /profile-photos/{id}
		mockMvc.perform(get("/api/v1/auth/me")
						.header("Authorization", "Bearer " + aliceToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.profilePhotoUrl").value(firstPhotoUrl));

		mockMvc.perform(get(firstPhotoUrl))
				.andExpect(status().isOk())
				.andExpect(content().contentType(MediaType.IMAGE_PNG))
				.andExpect(header().string("X-Content-Type-Options", "nosniff"))
				.andExpect(content().bytes(SAMPLE_PNG));

		// Update with JPEG photo -> updates URL and removes old GridFS file
		MockMultipartFile jpegFile = new MockMultipartFile(
				"file", "avatar.jpg", MediaType.IMAGE_JPEG_VALUE, SAMPLE_JPEG);

		mockMvc.perform(multipart("/api/v1/settings/profile/photo")
						.file(jpegFile)
						.header("Authorization", "Bearer " + aliceToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.profile.profilePhotoUrl").isString());

		User afterUpdate = userRepository.findById(alice.getId()).orElseThrow();
		String secondFileId = afterUpdate.getProfilePhotoFileId();
		assertThat(secondFileId).isNotEqualTo(firstFileId);

		// Old GridFS photo should have been deleted cleanly
		assertThat(gridFsTemplate.findOne(Query.query(Criteria.where("_id").is(new ObjectId(firstFileId)))))
				.isNull();
		// New JPEG serves cleanly
		mockMvc.perform(get(afterUpdate.getProfilePhotoUrl()))
				.andExpect(status().isOk())
				.andExpect(content().contentType(MediaType.IMAGE_JPEG))
				.andExpect(content().bytes(SAMPLE_JPEG));

		// Upload WebP for Bob, then delete it cleanly without affecting Alice
		MockMultipartFile webpFile = new MockMultipartFile(
				"file", "bob.webp", "image/webp", SAMPLE_WEBP);
		mockMvc.perform(multipart("/api/v1/settings/profile/photo")
						.file(webpFile)
						.header("Authorization", "Bearer " + bobToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.profile.profilePhotoUrl").isString());

		String bobFileId = userRepository.findById(bob.getId()).orElseThrow().getProfilePhotoFileId();
		mockMvc.perform(delete("/api/v1/settings/profile/photo")
						.header("Authorization", "Bearer " + bobToken))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.profile.profilePhotoUrl").doesNotExist());

		assertThat(gridFsTemplate.findOne(Query.query(Criteria.where("_id").is(new ObjectId(bobFileId)))))
				.isNull();
		assertThat(gridFsTemplate.findOne(Query.query(Criteria.where("_id").is(new ObjectId(secondFileId)))))
				.isNotNull();
	}

	@Test
	void rejectsUnauthorizedSpoofedOversizedAndUnsupportedUploads() throws Exception {
		User alice = createUser("alice_sec", "alice-sec@example.com");
		String aliceToken = jwtService.generateAccessToken(alice);

		MockMultipartFile validPng = new MockMultipartFile(
				"file", "avatar.png", MediaType.IMAGE_PNG_VALUE, SAMPLE_PNG);

		// Unauthenticated request -> 401
		mockMvc.perform(multipart("/api/v1/settings/profile/photo").file(validPng))
				.andExpect(status().isUnauthorized());

		// SVG payload disguised with .png extension and image/png content-type -> rejected by magic bytes
		MockMultipartFile spoofedPng = new MockMultipartFile(
				"file",
				"evil.png",
				MediaType.IMAGE_PNG_VALUE,
				"<svg onload=\"alert(1)\"></svg>".getBytes(StandardCharsets.UTF_8));
		mockMvc.perform(multipart("/api/v1/settings/profile/photo")
						.file(spoofedPng)
						.header("Authorization", "Bearer " + aliceToken))
				.andExpect(status().isBadRequest());

		// Unsupported extension (.svg) -> rejected
		MockMultipartFile svgFile = new MockMultipartFile(
				"file",
				"evil.svg",
				"image/svg+xml",
				"<svg></svg>".getBytes(StandardCharsets.UTF_8));
		mockMvc.perform(multipart("/api/v1/settings/profile/photo")
						.file(svgFile)
						.header("Authorization", "Bearer " + aliceToken))
				.andExpect(status().isBadRequest());

		// Oversized (> 2 MB) -> rejected
		byte[] oversized = new byte[(2 * 1024 * 1024) + 128];
		System.arraycopy(SAMPLE_PNG, 0, oversized, 0, SAMPLE_PNG.length);
		MockMultipartFile tooBig = new MockMultipartFile(
				"file", "huge.png", MediaType.IMAGE_PNG_VALUE, oversized);
		mockMvc.perform(multipart("/api/v1/settings/profile/photo")
						.file(tooBig)
						.header("Authorization", "Bearer " + aliceToken))
				.andExpect(status().isBadRequest());
	}
}
