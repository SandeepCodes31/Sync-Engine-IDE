package com.syncengine.config;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import javax.crypto.SecretKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration
public class JwtConfig {

	private static final Logger log = LoggerFactory.getLogger(JwtConfig.class);
	private static final int MIN_SECRET_BYTES = 32;

	@Bean
	public SecretKey jwtSigningKey(JwtProperties jwtProperties, Environment environment) {
		String secret = jwtProperties.secret();
		if (secret == null || secret.isBlank()) {
			boolean allowEphemeralKey = Arrays.stream(environment.getActiveProfiles())
					.anyMatch(profile -> profile.equalsIgnoreCase("dev") || profile.equalsIgnoreCase("test"));
			if (!allowEphemeralKey) {
				throw new IllegalStateException(
						"JWT_SECRET must be configured with at least 32 bytes outside dev/test profiles");
			}
			log.warn("JWT_SECRET is not set; generating an ephemeral HMAC-SHA256 signing key for local dev/test");
			return Jwts.SIG.HS256.key().build();
		}

		byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
		if (keyBytes.length < MIN_SECRET_BYTES) {
			throw new IllegalStateException(
					"JWT_SECRET must be at least 32 bytes (256 bits) for HS256 signing");
		}
		return Keys.hmacShaKeyFor(keyBytes);
	}
}
