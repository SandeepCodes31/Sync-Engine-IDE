package com.syncengine.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.syncengine.config.JwtProperties;
import com.syncengine.model.User;
import com.syncengine.util.DateTimeUtil;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;

class JwtServiceTest {

	private static final String TEST_SECRET =
			"unit-test-sync-engine-secret-key-with-at-least-32-bytes";

	@Test
	void generatesAndValidatesAccessToken() {
		Instant fixedNow = Instant.parse("2026-12-01T12:00:00Z");
		MutableClock clock = new MutableClock(fixedNow);
		JwtService jwtService = createJwtService(clock, 900_000L);

		User user = createSampleUser();
		String token = jwtService.generateAccessToken(user);

		assertThat(jwtService.isTokenValid(token)).isTrue();
		assertThat(jwtService.extractUserId(token)).isEqualTo("user-123");
	}

	@Test
	void rejectsExpiredAccessToken() {
		Instant issuedAt = Instant.parse("2026-12-01T12:00:00Z");
		MutableClock clock = new MutableClock(issuedAt);
		JwtService jwtService = createJwtService(clock, 60_000L);

		String token = jwtService.generateAccessToken(createSampleUser());
		assertThat(jwtService.isTokenValid(token)).isTrue();

		clock.advanceBy(Duration.ofSeconds(61));
		assertThat(jwtService.isTokenValid(token)).isFalse();
		assertThatThrownBy(() -> jwtService.extractUserId(token))
				.isInstanceOf(ExpiredJwtException.class);
	}

	@Test
	void rejectsTokenSignedWithDifferentSecret() {
		MutableClock clock = new MutableClock(Instant.parse("2026-12-01T12:00:00Z"));
		JwtService jwtService = createJwtService(clock, 900_000L);

		SecretKey otherKey = Keys.hmacShaKeyFor(
				"completely-different-secret-key-at-least-32-bytes".getBytes(StandardCharsets.UTF_8));
		String forgedToken = Jwts.builder()
				.subject("user-123")
				.issuedAt(java.util.Date.from(clock.instant()))
				.expiration(java.util.Date.from(clock.instant().plusSeconds(300)))
				.signWith(otherKey)
				.compact();

		assertThat(jwtService.isTokenValid(forgedToken)).isFalse();
	}

	@Test
	void rejectsMalformedToken() {
		MutableClock clock = new MutableClock(Instant.parse("2026-12-01T12:00:00Z"));
		JwtService jwtService = createJwtService(clock, 900_000L);

		assertThat(jwtService.isTokenValid("not.a.valid.jwt")).isFalse();
		assertThat(jwtService.isTokenValid("")).isFalse();
	}

	private JwtService createJwtService(Clock clock, long expirationMs) {
		SecretKey key = Keys.hmacShaKeyFor(TEST_SECRET.getBytes(StandardCharsets.UTF_8));
		JwtProperties props = new JwtProperties(TEST_SECRET, expirationMs, 604_800_000L);
		return new JwtService(key, props, new DateTimeUtil(clock));
	}

	private User createSampleUser() {
		Instant now = Instant.parse("2026-12-01T12:00:00Z");
		User user = new User("devuser", "dev@example.com", "hashed", now, now, true);
		user.setId("user-123");
		return user;
	}

	private static final class MutableClock extends Clock {
		private Instant current;

		private MutableClock(Instant initial) {
			this.current = initial;
		}

		private void advanceBy(Duration duration) {
			this.current = this.current.plus(duration);
		}

		@Override
		public ZoneOffset getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(java.time.ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return current;
		}
	}
}
