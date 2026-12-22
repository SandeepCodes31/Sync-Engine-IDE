package com.syncengine.service;

import com.syncengine.config.CookieProperties;
import com.syncengine.config.JwtProperties;
import com.syncengine.exception.InvalidTokenException;
import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.model.RefreshToken;
import com.syncengine.repository.RefreshTokenRepository;
import com.syncengine.util.DateTimeUtil;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

@Service
public class TokenService {

	private static final Logger log = LoggerFactory.getLogger(TokenService.class);
	private static final int TOKEN_BYTE_LENGTH = 32;

	private final RefreshTokenRepository refreshTokenRepository;
	private final MongoTemplate mongoTemplate;
	private final JwtProperties jwtProperties;
	private final CookieProperties cookieProperties;
	private final DateTimeUtil dateTimeUtil;
	private final SecureRandom secureRandom = new SecureRandom();

	public TokenService(
			RefreshTokenRepository refreshTokenRepository,
			MongoTemplate mongoTemplate,
			JwtProperties jwtProperties,
			CookieProperties cookieProperties,
			DateTimeUtil dateTimeUtil) {
		this.refreshTokenRepository = refreshTokenRepository;
		this.mongoTemplate = mongoTemplate;
		this.jwtProperties = jwtProperties;
		this.cookieProperties = cookieProperties;
		this.dateTimeUtil = dateTimeUtil;
	}

	public String createRefreshToken(String userId) {
		return createRefreshToken(userId, null, null);
	}

	public String createRefreshToken(String userId, String deviceSummary, String ipAddressMasked) {
		return createRefreshTokenForSession(userId, UUID.randomUUID().toString(), deviceSummary, ipAddressMasked);
	}

	private String createRefreshTokenForSession(
			String userId,
			String sessionId,
			String deviceSummary,
			String ipAddressMasked) {
		String rawToken = generateOpaqueToken();
		String tokenHash = hashToken(rawToken);
		Instant now = dateTimeUtil.nowUtc();
		Instant expiresAt = now.plusMillis(jwtProperties.refreshTokenExpirationMs());

		RefreshToken entity = new RefreshToken(tokenHash, userId, expiresAt, false, null, now);
		entity.setSessionId(sessionId != null && !sessionId.isBlank() ? sessionId : UUID.randomUUID().toString());
		entity.setDeviceSummary(sanitizeDeviceSummary(deviceSummary));
		entity.setIpAddressMasked(sanitizeMaskedIp(ipAddressMasked));
		entity.setLastUsedAt(now);
		refreshTokenRepository.save(entity);
		return rawToken;
	}

	public RotatedRefreshToken rotateRefreshToken(String rawToken) {
		return rotateRefreshToken(rawToken, null, null);
	}

	public RotatedRefreshToken rotateRefreshToken(
			String rawToken,
			String deviceSummary,
			String ipAddressMasked) {
		if (rawToken == null || rawToken.isBlank()) {
			throw new InvalidTokenException("Refresh token is missing");
		}

		String tokenHash = hashToken(rawToken);
		RefreshToken existing = refreshTokenRepository.findByTokenHash(tokenHash)
				.orElseThrow(() -> new InvalidTokenException("Invalid refresh token"));

		Instant now = dateTimeUtil.nowUtc();

		if (existing.isRevoked()) {
			log.warn("Detected reuse of revoked refresh token for user {}", existing.getUserId());
			revokeAllActiveUserTokens(existing.getUserId(), now);
			throw new InvalidTokenException("Refresh token has been revoked");
		}

		if (existing.getExpiresAt().isBefore(now)) {
			existing.setRevoked(true);
			existing.setRevokedAt(now);
			refreshTokenRepository.save(existing);
			throw new InvalidTokenException("Refresh token has expired");
		}

		// Atomic conditional update prevents concurrent rotation race conditions
		Query query = Query.query(
				Criteria.where("_id").is(existing.getId()).and("revoked").is(false));
		Update update = new Update()
				.set("revoked", true)
				.set("revokedAt", now);
		RefreshToken revokedToken = mongoTemplate.findAndModify(
				query,
				update,
				FindAndModifyOptions.options().returnNew(true),
				RefreshToken.class);

		if (revokedToken == null) {
			revokeAllActiveUserTokens(existing.getUserId(), now);
			throw new InvalidTokenException("Refresh token has already been used");
		}

		String nextSessionId = existing.getSessionId() != null && !existing.getSessionId().isBlank()
				? existing.getSessionId()
				: UUID.randomUUID().toString();
		String nextDevice = (deviceSummary != null && !deviceSummary.isBlank())
				? deviceSummary
				: existing.getDeviceSummary();
		String nextIp = (ipAddressMasked != null && !ipAddressMasked.isBlank())
				? ipAddressMasked
				: existing.getIpAddressMasked();
		String nextRawToken = createRefreshTokenForSession(
				existing.getUserId(), nextSessionId, nextDevice, nextIp);
		return new RotatedRefreshToken(existing.getUserId(), nextRawToken);
	}

	public List<ActiveSessionInfo> listActiveSessions(String userId, String currentRawRefreshToken) {
		Instant now = dateTimeUtil.nowUtc();
		String currentHash = (currentRawRefreshToken != null && !currentRawRefreshToken.isBlank())
				? hashToken(currentRawRefreshToken)
				: null;
		String currentSessionId = resolveSessionIdByHash(currentHash, userId).orElse(null);

		List<RefreshToken> active = refreshTokenRepository.findAllByUserIdAndRevokedFalse(userId).stream()
				.filter(t -> t.getExpiresAt() == null || !t.getExpiresAt().isBefore(now))
				.sorted(Comparator.comparing(
						(RefreshToken t) -> t.getLastUsedAt() != null ? t.getLastUsedAt() : t.getCreatedAt(),
						Comparator.nullsLast(Comparator.reverseOrder())))
				.toList();

		Map<String, ActiveSessionInfo> deduplicated = new LinkedHashMap<>();
		for (RefreshToken token : active) {
			String effectiveSessionId = (token.getSessionId() != null && !token.getSessionId().isBlank())
					? token.getSessionId()
					: token.getId();
			boolean isCurrent = (currentHash != null && currentHash.equals(token.getTokenHash()))
					|| (currentSessionId != null && currentSessionId.equals(effectiveSessionId));
			Instant lastUsed = token.getLastUsedAt() != null ? token.getLastUsedAt() : token.getCreatedAt();
			deduplicated.putIfAbsent(effectiveSessionId, new ActiveSessionInfo(
					effectiveSessionId,
					sanitizeDeviceSummary(token.getDeviceSummary()),
					sanitizeMaskedIp(token.getIpAddressMasked()),
					token.getCreatedAt(),
					lastUsed,
					token.getExpiresAt(),
					isCurrent));
		}

		return deduplicated.values().stream()
				.sorted(Comparator.comparing(ActiveSessionInfo::current).reversed()
						.thenComparing(ActiveSessionInfo::lastUsedAt, Comparator.nullsLast(Comparator.reverseOrder())))
				.toList();
	}

	public int revokeSession(String userId, String sessionId, String currentRawRefreshToken) {
		if (sessionId == null || sessionId.isBlank()) {
			throw new IllegalArgumentException("Session ID is required");
		}
		Instant now = dateTimeUtil.nowUtc();
		List<RefreshToken> active = refreshTokenRepository.findAllByUserIdAndRevokedFalse(userId);
		List<RefreshToken> toRevoke = active.stream()
				.filter(t -> sessionId.equals(t.getSessionId()) || sessionId.equals(t.getId()))
				.toList();
		if (toRevoke.isEmpty()) {
			throw new ResourceNotFoundException("Active session was not found");
		}
		for (RefreshToken token : toRevoke) {
			token.setRevoked(true);
			token.setRevokedAt(now);
		}
		refreshTokenRepository.saveAll(toRevoke);
		return toRevoke.size();
	}

	public int revokeOtherSessions(String userId, String currentRawRefreshToken) {
		Instant now = dateTimeUtil.nowUtc();
		String currentHash = (currentRawRefreshToken != null && !currentRawRefreshToken.isBlank())
				? hashToken(currentRawRefreshToken)
				: null;
		String currentSessionId = resolveSessionIdByHash(currentHash, userId).orElse(null);

		List<RefreshToken> active = refreshTokenRepository.findAllByUserIdAndRevokedFalse(userId);
		List<RefreshToken> others = active.stream()
				.filter(t -> {
					boolean sameHash = currentHash != null && currentHash.equals(t.getTokenHash());
					boolean sameSession = currentSessionId != null && currentSessionId.equals(t.getSessionId());
					return !(sameHash || sameSession);
				})
				.toList();
		if (others.isEmpty()) {
			return 0;
		}
		for (RefreshToken token : others) {
			token.setRevoked(true);
			token.setRevokedAt(now);
		}
		refreshTokenRepository.saveAll(others);
		return others.size();
	}

	public void revokeAllActiveUserTokens(String userId) {
		revokeAllActiveUserTokens(userId, dateTimeUtil.nowUtc());
	}

	private Optional<String> resolveSessionIdByHash(String tokenHash, String expectedUserId) {
		if (tokenHash == null || tokenHash.isBlank()) {
			return Optional.empty();
		}
		return refreshTokenRepository.findByTokenHash(tokenHash)
				.filter(t -> expectedUserId.equals(t.getUserId()) && !t.isRevoked())
				.map(t -> (t.getSessionId() != null && !t.getSessionId().isBlank()) ? t.getSessionId() : t.getId());
	}

	private static String sanitizeDeviceSummary(String raw) {
		if (raw == null || raw.isBlank()) {
			return "Web browser session";
		}
		String trimmed = raw.trim();
		return trimmed.length() > 80 ? trimmed.substring(0, 80) : trimmed;
	}

	private static String sanitizeMaskedIp(String raw) {
		if (raw == null || raw.isBlank()) {
			return "unknown";
		}
		String trimmed = raw.trim();
		return trimmed.length() > 48 ? trimmed.substring(0, 48) : trimmed;
	}

	public static String extractDeviceSummary(HttpServletRequest request) {
		if (request == null) {
			return "Web browser session";
		}
		String ua = request.getHeader("User-Agent");
		if (ua == null || ua.isBlank()) {
			return "Web browser session";
		}
		String lower = ua.toLowerCase();
		String browser = "Browser";
		if (lower.contains("edg/")) {
			browser = "Microsoft Edge";
		} else if (lower.contains("chrome/") && !lower.contains("edg/")) {
			browser = "Chrome";
		} else if (lower.contains("firefox/")) {
			browser = "Firefox";
		} else if (lower.contains("safari/") && !lower.contains("chrome/")) {
			browser = "Safari";
		} else if (lower.contains("curl")) {
			browser = "API Client";
		}

		String os = "Unknown OS";
		if (lower.contains("windows")) {
			os = "Windows";
		} else if (lower.contains("mac os") || lower.contains("macintosh")) {
			os = "macOS";
		} else if (lower.contains("android")) {
			os = "Android";
		} else if (lower.contains("iphone") || lower.contains("ipad")) {
			os = "iOS";
		} else if (lower.contains("linux")) {
			os = "Linux";
		}
		return browser + " on " + os;
	}

	public static String extractMaskedIp(HttpServletRequest request) {
		if (request == null || request.getRemoteAddr() == null || request.getRemoteAddr().isBlank()) {
			return "unknown";
		}
		String addr = request.getRemoteAddr().trim();
		if (addr.contains(".")) {
			String[] parts = addr.split("\\.");
			if (parts.length == 4) {
				return parts[0] + "." + parts[1] + "." + parts[2] + ".***";
			}
		}
		if (addr.contains(":")) {
			if ("::1".equals(addr) || "0:0:0:0:0:0:0:1".equals(addr)) {
				return "localhost";
			}
			int firstColon = addr.indexOf(':');
			int secondColon = addr.indexOf(':', firstColon + 1);
			if (secondColon > 0) {
				return addr.substring(0, secondColon) + ":****";
			}
		}
		return "masked";
	}

	public void revokeRefreshTokenIfPresent(String rawToken) {
		if (rawToken == null || rawToken.isBlank()) {
			return;
		}
		String tokenHash = hashToken(rawToken);
		refreshTokenRepository.findByTokenHash(tokenHash).ifPresent(token -> {
			if (!token.isRevoked()) {
				token.setRevoked(true);
				token.setRevokedAt(dateTimeUtil.nowUtc());
				refreshTokenRepository.save(token);
			}
		});
	}

	public ResponseCookie buildRefreshCookie(String rawToken) {
		return ResponseCookie.from(cookieProperties.refreshName(), rawToken)
				.httpOnly(true)
				.secure(cookieProperties.secure())
				.sameSite(cookieProperties.sameSite())
				.path(cookieProperties.path())
				.maxAge(Duration.ofMillis(jwtProperties.refreshTokenExpirationMs()))
				.build();
	}

	public ResponseCookie buildClearRefreshCookie() {
		return ResponseCookie.from(cookieProperties.refreshName(), "")
				.httpOnly(true)
				.secure(cookieProperties.secure())
				.sameSite(cookieProperties.sameSite())
				.path(cookieProperties.path())
				.maxAge(0)
				.build();
	}

	public String hashToken(String rawToken) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] hashBytes = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
			return Base64.getUrlEncoder().withoutPadding().encodeToString(hashBytes);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
		}
	}

	private void revokeAllActiveUserTokens(String userId, Instant now) {
		List<RefreshToken> activeTokens = refreshTokenRepository.findAllByUserIdAndRevokedFalse(userId);
		if (activeTokens.isEmpty()) {
			return;
		}
		for (RefreshToken active : activeTokens) {
			active.setRevoked(true);
			active.setRevokedAt(now);
		}
		refreshTokenRepository.saveAll(activeTokens);
	}

	private String generateOpaqueToken() {
		byte[] randomBytes = new byte[TOKEN_BYTE_LENGTH];
		secureRandom.nextBytes(randomBytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
	}

	public record RotatedRefreshToken(String userId, String newRawToken) {
	}

	public record ActiveSessionInfo(
			String sessionId,
			String deviceSummary,
			String ipAddressMasked,
			Instant createdAt,
			Instant lastUsedAt,
			Instant expiresAt,
			boolean current) {
	}
}
