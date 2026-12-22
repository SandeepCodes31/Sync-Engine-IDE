package com.syncengine.security;

import com.syncengine.config.JwtProperties;
import com.syncengine.model.User;
import com.syncengine.util.DateTimeUtil;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.JwtParserBuilder;
import io.jsonwebtoken.Jwts;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

	private static final String ACCESS_TOKEN_USE = "access";

	private final SecretKey signingKey;
	private final JwtProperties jwtProperties;
	private final DateTimeUtil dateTimeUtil;
	private final String issuer;
	private final String audience;

	public JwtService(
			SecretKey signingKey,
			JwtProperties jwtProperties,
			DateTimeUtil dateTimeUtil) {
		this(signingKey, jwtProperties, dateTimeUtil, "sync-engine", "sync-engine-client");
	}

	@Autowired
	public JwtService(
			SecretKey signingKey,
			JwtProperties jwtProperties,
			DateTimeUtil dateTimeUtil,
			@Value("${app.jwt.issuer:sync-engine}") String issuer,
			@Value("${app.jwt.audience:sync-engine-client}") String audience) {
		this.signingKey = signingKey;
		this.jwtProperties = jwtProperties;
		this.dateTimeUtil = dateTimeUtil;
		this.issuer = issuer == null ? "" : issuer.trim();
		this.audience = audience == null ? "" : audience.trim();
	}

	public String generateAccessToken(User user) {
		Instant now = dateTimeUtil.nowUtc();
		Instant expiration = now.plusMillis(jwtProperties.accessTokenExpirationMs());

		var builder = Jwts.builder()
				.id(UUID.randomUUID().toString())
				.subject(user.getId())
				.claim("username", user.getUsername())
				.claim("tokenUse", ACCESS_TOKEN_USE)
				.claim("tv", user.getTokenVersion())
				.issuedAt(Date.from(now))
				.expiration(Date.from(expiration))
				.signWith(signingKey);
		if (!issuer.isBlank()) {
			builder.issuer(issuer);
		}
		if (!audience.isBlank()) {
			builder.audience().add(audience).and();
		}
		return builder.compact();
	}

	public String extractUserId(String token) {
		Claims claims = parseClaims(token);
		return claims.getSubject();
	}

	public int extractTokenVersion(String token) {
		Claims claims = parseClaims(token);
		Object raw = claims.get("tv");
		return raw instanceof Number number ? number.intValue() : 0;
	}

	public boolean isTokenValid(String token) {
		try {
			Claims claims = parseClaims(token);
			return claims.getSubject() != null
					&& !claims.getSubject().isBlank()
					&& ACCESS_TOKEN_USE.equals(claims.get("tokenUse", String.class))
					&& claims.getExpiration() != null
					&& claims.getExpiration().after(Date.from(dateTimeUtil.nowUtc()));
		} catch (JwtException | IllegalArgumentException ex) {
			return false;
		}
	}

	public long getAccessTokenExpirationSeconds() {
		return jwtProperties.accessTokenExpirationMs() / 1000L;
	}

	private Claims parseClaims(String token) {
		JwtParserBuilder parser = Jwts.parser()
				.verifyWith(signingKey)
				.clock(() -> Date.from(dateTimeUtil.nowUtc()));
		if (!issuer.isBlank()) {
			parser.requireIssuer(issuer);
		}
		if (!audience.isBlank()) {
			parser.requireAudience(audience);
		}
		return parser.build()
				.parseSignedClaims(token)
				.getPayload();
	}
}
