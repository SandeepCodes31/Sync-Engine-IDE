package com.syncengine.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.cookie")
public record CookieProperties(
		@NotBlank String refreshName,
		boolean secure,
		@NotBlank String sameSite,
		@NotBlank String path) {
}
