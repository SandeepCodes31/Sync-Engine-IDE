package com.syncengine.config;

import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.jwt")
public record JwtProperties(
		String secret,
		@Positive long accessTokenExpirationMs,
		@Positive long refreshTokenExpirationMs) {
}
