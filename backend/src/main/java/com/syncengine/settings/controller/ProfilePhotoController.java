package com.syncengine.settings.controller;

import com.syncengine.constants.ApiConstants;
import com.syncengine.dto.response.ApiResponse;
import com.syncengine.security.SecurityUtils;
import com.syncengine.settings.dto.SettingsDtos.SettingsBundleResponse;
import com.syncengine.settings.service.ProfilePhotoService;
import com.syncengine.settings.service.ProfilePhotoService.PhotoStream;
import com.syncengine.util.DateTimeUtil;
import java.util.concurrent.TimeUnit;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping(ApiConstants.API_V1_BASE)
public class ProfilePhotoController {

	private final ProfilePhotoService profilePhotoService;
	private final DateTimeUtil dateTimeUtil;

	public ProfilePhotoController(
			ProfilePhotoService profilePhotoService,
			DateTimeUtil dateTimeUtil) {
		this.profilePhotoService = profilePhotoService;
		this.dateTimeUtil = dateTimeUtil;
	}

	@PostMapping(value = "/settings/profile/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public ResponseEntity<ApiResponse<SettingsBundleResponse>> uploadProfilePhoto(
			@RequestParam("file") MultipartFile file) {
		SettingsBundleResponse updated = profilePhotoService.uploadProfilePhoto(
				SecurityUtils.getCurrentUserId(), file);
		return ResponseEntity.ok(ApiResponse.success(
				"Profile photo uploaded successfully", updated, dateTimeUtil.nowUtc()));
	}

	@DeleteMapping("/settings/profile/photo")
	public ResponseEntity<ApiResponse<SettingsBundleResponse>> removeProfilePhoto() {
		SettingsBundleResponse updated = profilePhotoService.removeProfilePhoto(
				SecurityUtils.getCurrentUserId());
		return ResponseEntity.ok(ApiResponse.success(
				"Profile photo removed successfully", updated, dateTimeUtil.nowUtc()));
	}

	@GetMapping("/profile-photos/{photoId}")
	public ResponseEntity<InputStreamResource> getProfilePhoto(@PathVariable String photoId)
			throws java.io.IOException {
		PhotoStream stream = profilePhotoService.loadProfilePhoto(photoId);
		return ResponseEntity.ok()
				.contentType(stream.mediaType())
				.contentLength(stream.contentLength())
				.cacheControl(CacheControl.maxAge(365, TimeUnit.DAYS).cachePublic().immutable())
				.header("X-Content-Type-Options", "nosniff")
				.body(new InputStreamResource(stream.resource().getInputStream()));
	}
}
