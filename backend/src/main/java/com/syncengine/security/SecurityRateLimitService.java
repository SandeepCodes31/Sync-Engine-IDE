package com.syncengine.security;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.exception.RateLimitExceededException;
import com.syncengine.redis.config.RedisDistributedProperties;
import com.syncengine.redis.health.RedisHealthTracker;
import com.syncengine.util.DateTimeUtil;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * Enforces configurable security rate limits across authentication endpoints and sensitive REST
 * mutations. Uses Redis atomic counters when distributed Redis is enabled and healthy, falling
 * back cleanly to a bounded in-memory fixed-window map in single-node or degraded modes.
 */
@Service
public class SecurityRateLimitService {

	private static final Logger log = LoggerFactory.getLogger(SecurityRateLimitService.class);
	private static final int MAX_IN_MEMORY_BUCKETS = 10_000;

	private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
	private final ObjectProvider<RedisHealthTracker> redisHealthTrackerProvider;
	private final ObjectProvider<RedisDistributedProperties> redisPropertiesProvider;
	private final DateTimeUtil dateTimeUtil;

	private final int loginMaxAttempts;
	private final int loginWindowSeconds;
	private final int registerMaxAttempts;
	private final int registerWindowSeconds;
	private final int refreshMaxAttempts;
	private final int refreshWindowSeconds;
	private final int workspaceCreateMaxRequests;
	private final int workspaceCreateWindowSeconds;

	private final ConcurrentHashMap<String, WindowBucket> localBuckets = new ConcurrentHashMap<>();
	private ObjectProvider<SyncPerformanceMetrics> metricsProvider;

	@Autowired
	public SecurityRateLimitService(
			ObjectProvider<StringRedisTemplate> redisTemplateProvider,
			ObjectProvider<RedisHealthTracker> redisHealthTrackerProvider,
			ObjectProvider<RedisDistributedProperties> redisPropertiesProvider,
			DateTimeUtil dateTimeUtil,
			@Value("${app.security.login-max-attempts:25}") int loginMaxAttempts,
			@Value("${app.security.login-window-seconds:60}") int loginWindowSeconds,
			@Value("${app.security.register-max-attempts:25}") int registerMaxAttempts,
			@Value("${app.security.register-window-seconds:60}") int registerWindowSeconds,
			@Value("${app.security.refresh-max-attempts:40}") int refreshMaxAttempts,
			@Value("${app.security.refresh-window-seconds:60}") int refreshWindowSeconds,
			@Value("${app.security.workspace-create-max-requests:30}") int workspaceCreateMaxRequests,
			@Value("${app.security.workspace-create-window-seconds:60}") int workspaceCreateWindowSeconds) {
		this.redisTemplateProvider = redisTemplateProvider;
		this.redisHealthTrackerProvider = redisHealthTrackerProvider;
		this.redisPropertiesProvider = redisPropertiesProvider;
		this.dateTimeUtil = dateTimeUtil;
		this.loginMaxAttempts = Math.max(1, loginMaxAttempts);
		this.loginWindowSeconds = Math.max(1, loginWindowSeconds);
		this.registerMaxAttempts = Math.max(1, registerMaxAttempts);
		this.registerWindowSeconds = Math.max(1, registerWindowSeconds);
		this.refreshMaxAttempts = Math.max(1, refreshMaxAttempts);
		this.refreshWindowSeconds = Math.max(1, refreshWindowSeconds);
		this.workspaceCreateMaxRequests = Math.max(1, workspaceCreateMaxRequests);
		this.workspaceCreateWindowSeconds = Math.max(1, workspaceCreateWindowSeconds);
	}

	@Autowired(required = false)
	public void setSyncPerformanceMetricsProvider(ObjectProvider<SyncPerformanceMetrics> provider) {
		this.metricsProvider = provider;
	}

	public void checkLoginAllowed(HttpServletRequest request, String normalizedEmail) {
		String clientIp = extractClientIp(request);
		String accountHash = hashKeyPart(normalizedEmail != null ? normalizedEmail : "unknown");
		enforceLimit(
				"auth:login:ip:" + hashKeyPart(clientIp),
				loginMaxAttempts,
				loginWindowSeconds,
				"Too many authentication attempts. Please try again later.",
				"auth_login_ip");
		enforceLimit(
				"auth:login:acct:" + accountHash + ":" + hashKeyPart(clientIp),
				loginMaxAttempts,
				loginWindowSeconds,
				"Too many authentication attempts. Please try again later.",
				"auth_login_account");
	}

	public void checkRegisterAllowed(HttpServletRequest request) {
		String clientIp = extractClientIp(request);
		enforceLimit(
				"auth:register:ip:" + hashKeyPart(clientIp),
				registerMaxAttempts,
				registerWindowSeconds,
				"Too many registration attempts. Please try again later.",
				"auth_register");
	}

	public void checkRefreshAllowed(HttpServletRequest request) {
		String clientIp = extractClientIp(request);
		enforceLimit(
				"auth:refresh:ip:" + hashKeyPart(clientIp),
				refreshMaxAttempts,
				refreshWindowSeconds,
				"Too many token refresh requests. Please slow down.",
				"auth_refresh");
	}

	public void checkWorkspaceCreateAllowed(String userId) {
		enforceLimit(
				"workspace:create:user:" + userId,
				workspaceCreateMaxRequests,
				workspaceCreateWindowSeconds,
				"Workspace creation rate limit exceeded. Please slow down.",
				"workspace_create");
	}

	public void checkPasswordChangeAllowed(HttpServletRequest request, String userId) {
		String clientIp = extractClientIp(request);
		enforceLimit(
				"settings:password:user:" + userId + ":" + hashKeyPart(clientIp),
				loginMaxAttempts,
				loginWindowSeconds,
				"Too many password change attempts. Please try again later.",
				"settings_password_change");
	}

	public void checkInvitationCreateAllowed(String userId) {
		enforceLimit(
				"sharing:invite:create:user:" + userId,
				25,
				60,
				"Too many workspace invitations or link requests. Please slow down.",
				"sharing_invitation_create");
	}

	public void checkInvitationTokenAllowed(HttpServletRequest request, String actorKey) {
		String clientIp = extractClientIp(request);
		enforceLimit(
				"sharing:invite:token:" + hashKeyPart(clientIp + ":" + (actorKey == null ? "anon" : actorKey)),
				30,
				60,
				"Too many invitation link attempts. Please try again shortly.",
				"sharing_invitation_token");
	}

	private void enforceLimit(
			String bucketKey,
			int maxRequests,
			int windowSeconds,
			String errorMessage,
			String eventTag) {
		Boolean redisAllowed = tryRedisIncrement(bucketKey, maxRequests, windowSeconds);
		boolean allowed = redisAllowed != null
				? redisAllowed
				: checkLocalBucket(bucketKey, maxRequests, windowSeconds);
		if (!allowed) {
			SyncPerformanceMetrics metrics = metricsProvider != null ? metricsProvider.getIfAvailable() : null;
			if (metrics != null) {
				metrics.recordRateLimitViolation();
			}
			log.warn("Security rate limit exceeded category={} bucket={}", eventTag, bucketKey);
			throw new RateLimitExceededException(errorMessage);
		}
	}

	private Boolean tryRedisIncrement(String bucketKey, int maxRequests, int windowSeconds) {
		RedisDistributedProperties props =
				redisPropertiesProvider != null ? redisPropertiesProvider.getIfAvailable() : null;
		RedisHealthTracker tracker =
				redisHealthTrackerProvider != null ? redisHealthTrackerProvider.getIfAvailable() : null;
		StringRedisTemplate redis =
				redisTemplateProvider != null ? redisTemplateProvider.getIfAvailable() : null;

		if (props == null || !props.enabled() || redis == null) {
			return null;
		}
		if (tracker != null && !tracker.snapshot().redisConnected()) {
			return null;
		}

		long windowBucket = dateTimeUtil.nowUtc().getEpochSecond() / windowSeconds;
		String key = props.keyPrefix() + ":ratelimit:" + bucketKey + ":" + windowBucket;
		try {
			Long count = redis.opsForValue().increment(key);
			if (count != null && count == 1L) {
				redis.expire(key, Duration.ofSeconds(windowSeconds + 1L));
			}
			return count == null || count <= maxRequests;
		} catch (Exception ex) {
			log.debug("Redis rate-limit fallback activated for {}: {}", bucketKey, ex.getMessage());
			return null;
		}
	}

	private boolean checkLocalBucket(String bucketKey, int maxRequests, int windowSeconds) {
		Instant now = dateTimeUtil.nowUtc();
		long nowMs = now.toEpochMilli();
		long windowMs = windowSeconds * 1000L;

		if (localBuckets.size() >= MAX_IN_MEMORY_BUCKETS) {
			evictExpiredLocalBuckets(nowMs);
		}

		WindowBucket bucket = localBuckets.compute(bucketKey, (ignored, current) -> {
			if (current == null || nowMs - current.windowStartMs() >= windowMs) {
				return new WindowBucket(nowMs, new AtomicInteger(0));
			}
			return current;
		});

		return bucket.counter().incrementAndGet() <= maxRequests;
	}

	private void evictExpiredLocalBuckets(long nowMs) {
		long maxRetentionMs = 120_000L;
		Iterator<Map.Entry<String, WindowBucket>> it = localBuckets.entrySet().iterator();
		while (it.hasNext()) {
			Map.Entry<String, WindowBucket> entry = it.next();
			if (nowMs - entry.getValue().windowStartMs() > maxRetentionMs) {
				it.remove();
			}
		}
		if (localBuckets.size() >= MAX_IN_MEMORY_BUCKETS) {
			int removed = 0;
			Iterator<Map.Entry<String, WindowBucket>> capIt = localBuckets.entrySet().iterator();
			while (capIt.hasNext() && removed < MAX_IN_MEMORY_BUCKETS / 4) {
				capIt.next();
				capIt.remove();
				removed++;
			}
		}
	}

	private static String extractClientIp(HttpServletRequest request) {
		if (request == null || request.getRemoteAddr() == null || request.getRemoteAddr().isBlank()) {
			return "unknown";
		}
		return request.getRemoteAddr().trim();
	}

	private static String hashKeyPart(String raw) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] bytes = digest.digest(raw.toLowerCase().getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(bytes, 0, 8);
		} catch (NoSuchAlgorithmException ex) {
			return Integer.toHexString(raw.hashCode());
		}
	}

	private record WindowBucket(long windowStartMs, AtomicInteger counter) {
	}
}
