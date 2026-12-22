package com.syncengine.settings.service;

import com.mongodb.client.gridfs.model.GridFSFile;
import com.syncengine.constants.ApiConstants;
import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.model.User;
import com.syncengine.repository.UserRepository;
import com.syncengine.service.UserService;
import com.syncengine.settings.dto.SettingsDtos.SettingsBundleResponse;
import com.syncengine.settings.model.UserPreferencesEntity;
import com.syncengine.util.DateTimeUtil;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.Set;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.gridfs.GridFsResource;
import org.springframework.data.mongodb.gridfs.GridFsTemplate;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * Validates, stores, serves, and replaces authenticated user profile photos via MongoDB GridFS
 * without bloating user documents with binary payloads.
 */
@Service
public class ProfilePhotoService {

	public static final long MAX_PHOTO_BYTES = 2L * 1024L * 1024L;

	private static final String PURPOSE_KEY = "purpose";
	private static final String PURPOSE_PROFILE_PHOTO = "profile_photo";
	private static final Set<String> ALLOWED_EXTENSIONS = Set.of("jpg", "jpeg", "png", "webp");
	private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
			MediaType.IMAGE_JPEG_VALUE,
			"image/jpg",
			MediaType.IMAGE_PNG_VALUE,
			"image/webp");

	private final GridFsTemplate gridFsTemplate;
	private final UserService userService;
	private final UserRepository userRepository;
	private final UserPreferencesService preferencesService;
	private final SettingsRealtimePublisher realtimePublisher;
	private final DateTimeUtil dateTimeUtil;

	public ProfilePhotoService(
			GridFsTemplate gridFsTemplate,
			UserService userService,
			UserRepository userRepository,
			UserPreferencesService preferencesService,
			SettingsRealtimePublisher realtimePublisher,
			DateTimeUtil dateTimeUtil) {
		this.gridFsTemplate = gridFsTemplate;
		this.userService = userService;
		this.userRepository = userRepository;
		this.preferencesService = preferencesService;
		this.realtimePublisher = realtimePublisher;
		this.dateTimeUtil = dateTimeUtil;
	}

	public record PhotoStream(GridFsResource resource, MediaType mediaType, long contentLength) {
	}

	public SettingsBundleResponse uploadProfilePhoto(String userId, MultipartFile file) {
		if (file == null || file.isEmpty()) {
			throw new IllegalArgumentException("Please select an image file to upload");
		}
		if (file.getSize() > MAX_PHOTO_BYTES) {
			throw new IllegalArgumentException("Profile photo must not exceed 2 MB");
		}

		validateFileExtension(file.getOriginalFilename());
		String claimedContentType = normalizeMimeType(file.getContentType());
		if (claimedContentType != null && !ALLOWED_CONTENT_TYPES.contains(claimedContentType)) {
			throw new IllegalArgumentException("Only JPG, JPEG, PNG, and WebP images are supported");
		}

		byte[] bytes = readValidatedBytes(file);
		String detectedContentType = detectImageMimeType(bytes);
		if (detectedContentType == null) {
			throw new IllegalArgumentException("Uploaded file is not a valid JPG, PNG, or WebP image");
		}
		if (claimedContentType != null && !isCompatibleMime(claimedContentType, detectedContentType)) {
			throw new IllegalArgumentException("File content does not match the declared image format");
		}

		User user = userService.getActiveUserById(userId);
		String previousFileId = user.getProfilePhotoFileId();

		Document metadata = new Document();
		metadata.put("userId", userId);
		metadata.put(PURPOSE_KEY, PURPOSE_PROFILE_PHOTO);
		metadata.put("contentType", detectedContentType);
		metadata.put("uploadedAt", dateTimeUtil.nowUtc().toString());

		String extension = extensionForMime(detectedContentType);
		String safeName = "avatar-" + userId + "." + extension;

		ObjectId storedId = gridFsTemplate.store(
				new ByteArrayInputStream(bytes),
				safeName,
				detectedContentType,
				metadata);
		String newFileId = storedId.toHexString();
		String newPhotoUrl = ApiConstants.API_V1_BASE + "/profile-photos/" + newFileId;

		user.setProfilePhotoFileId(newFileId);
		user.setProfilePhotoUrl(newPhotoUrl);
		user.setUpdatedAt(dateTimeUtil.nowUtc());
		User savedUser = userRepository.save(user);

		deleteUnreferencedPhoto(previousFileId, newFileId, user.getId());

		UserPreferencesEntity prefs = preferencesService.getOrCreatePreferences(userId);
		realtimePublisher.publishSettingsUpdated(userId, "profile");
		return SettingsBundleResponse.from(savedUser, prefs);
	}

	public SettingsBundleResponse removeProfilePhoto(String userId) {
		User user = userService.getActiveUserById(userId);
		String previousFileId = user.getProfilePhotoFileId();

		user.setProfilePhotoFileId(null);
		user.setProfilePhotoUrl(null);
		user.setUpdatedAt(dateTimeUtil.nowUtc());
		User savedUser = userRepository.save(user);

		deleteUnreferencedPhoto(previousFileId, null, user.getId());

		UserPreferencesEntity prefs = preferencesService.getOrCreatePreferences(userId);
		realtimePublisher.publishSettingsUpdated(userId, "profile");
		return SettingsBundleResponse.from(savedUser, prefs);
	}

	public PhotoStream loadProfilePhoto(String photoId) {
		if (photoId == null || !ObjectId.isValid(photoId)) {
			throw new ResourceNotFoundException("Profile photo not found");
		}
		Query query = Query.query(Criteria.where("_id").is(new ObjectId(photoId))
				.and("metadata." + PURPOSE_KEY).is(PURPOSE_PROFILE_PHOTO));
		GridFSFile gridFile = gridFsTemplate.findOne(query);
		if (gridFile == null) {
			throw new ResourceNotFoundException("Profile photo not found");
		}
		GridFsResource resource = gridFsTemplate.getResource(gridFile);
		String contentType = gridFile.getMetadata() != null
				? gridFile.getMetadata().getString("_contentType")
				: null;
		if (contentType == null && gridFile.getMetadata() != null) {
			contentType = gridFile.getMetadata().getString("contentType");
		}
		MediaType mediaType = MediaType.APPLICATION_OCTET_STREAM;
		if (contentType != null && ALLOWED_CONTENT_TYPES.contains(contentType)) {
			mediaType = MediaType.parseMediaType(contentType);
		}
		return new PhotoStream(resource, mediaType, gridFile.getLength());
	}

	private void deleteUnreferencedPhoto(String previousFileId, String currentFileId, String userId) {
		if (previousFileId == null || previousFileId.isBlank() || previousFileId.equals(currentFileId)) {
			return;
		}
		if (!ObjectId.isValid(previousFileId)) {
			return;
		}
		if (userRepository.existsByProfilePhotoFileIdAndIdNot(previousFileId, userId)) {
			return;
		}
		gridFsTemplate.delete(Query.query(Criteria.where("_id").is(new ObjectId(previousFileId))));
	}

	private byte[] readValidatedBytes(MultipartFile file) {
		try {
			byte[] bytes = file.getBytes();
			if (bytes.length == 0) {
				throw new IllegalArgumentException("Please select a non-empty image file");
			}
			if (bytes.length > MAX_PHOTO_BYTES) {
				throw new IllegalArgumentException("Profile photo must not exceed 2 MB");
			}
			return bytes;
		} catch (IOException ex) {
			throw new IllegalArgumentException("Unable to read uploaded profile photo");
		}
	}

	private static void validateFileExtension(String originalFilename) {
		if (originalFilename == null || originalFilename.isBlank()) {
			return;
		}
		int dotIndex = originalFilename.lastIndexOf('.');
		if (dotIndex < 0 || dotIndex == originalFilename.length() - 1) {
			throw new IllegalArgumentException("Only JPG, JPEG, PNG, and WebP images are supported");
		}
		String ext = originalFilename.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
		if (!ALLOWED_EXTENSIONS.contains(ext)) {
			throw new IllegalArgumentException("Only JPG, JPEG, PNG, and WebP images are supported");
		}
	}

	private static String normalizeMimeType(String rawContentType) {
		if (rawContentType == null || rawContentType.isBlank()) {
			return null;
		}
		int semicolon = rawContentType.indexOf(';');
		String base = semicolon >= 0 ? rawContentType.substring(0, semicolon) : rawContentType;
		String normalized = base.trim().toLowerCase(Locale.ROOT);
		return "image/jpg".equals(normalized) ? MediaType.IMAGE_JPEG_VALUE : normalized;
	}

	private static boolean isCompatibleMime(String claimed, String detected) {
		String normalizedClaimed = normalizeMimeType(claimed);
		return detected.equals(normalizedClaimed);
	}

	private static String detectImageMimeType(byte[] bytes) {
		if (bytes.length >= 3
				&& (bytes[0] & 0xFF) == 0xFF
				&& (bytes[1] & 0xFF) == 0xD8
				&& (bytes[2] & 0xFF) == 0xFF) {
			return MediaType.IMAGE_JPEG_VALUE;
		}
		if (bytes.length >= 8
				&& (bytes[0] & 0xFF) == 0x89
				&& bytes[1] == 0x50
				&& bytes[2] == 0x4E
				&& bytes[3] == 0x47
				&& bytes[4] == 0x0D
				&& bytes[5] == 0x0A
				&& bytes[6] == 0x1A
				&& bytes[7] == 0x0A) {
			return MediaType.IMAGE_PNG_VALUE;
		}
		if (bytes.length >= 12
				&& bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
				&& bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
			return "image/webp";
		}
		return null;
	}

	private static String extensionForMime(String mime) {
		return switch (mime) {
			case MediaType.IMAGE_PNG_VALUE -> "png";
			case "image/webp" -> "webp";
			default -> "jpg";
		};
	}
}
