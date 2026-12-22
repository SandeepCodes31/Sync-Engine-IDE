package com.syncengine.service;

import com.syncengine.collaboration.metrics.SyncPerformanceMetrics;
import com.syncengine.config.AppProperties;
import com.syncengine.dto.response.DistributedSystemStatusResponse;
import com.syncengine.dto.response.SystemStatusResponse;
import com.syncengine.health.SystemHealthService;
import com.syncengine.redis.health.RedisHealthTracker;
import com.syncengine.util.DateTimeUtil;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

@Service
public class SystemService {

	private final AppProperties appProperties;
	private final SystemHealthService systemHealthService;
	private final DateTimeUtil dateTimeUtil;
	private final Environment environment;
	private ObjectProvider<RedisHealthTracker> redisHealthTrackerProvider;
	private ObjectProvider<SyncPerformanceMetrics> syncPerformanceMetricsProvider;

	public SystemService(
			AppProperties appProperties,
			SystemHealthService systemHealthService,
			DateTimeUtil dateTimeUtil,
			Environment environment) {
		this.appProperties = appProperties;
		this.systemHealthService = systemHealthService;
		this.dateTimeUtil = dateTimeUtil;
		this.environment = environment;
	}

	@Autowired(required = false)
	public void setRedisHealthTrackerProvider(ObjectProvider<RedisHealthTracker> provider) {
		this.redisHealthTrackerProvider = provider;
	}

	@Autowired(required = false)
	public void setSyncPerformanceMetricsProvider(ObjectProvider<SyncPerformanceMetrics> provider) {
		this.syncPerformanceMetricsProvider = provider;
	}

	public SyncPerformanceMetrics.Snapshot getSyncMetrics() {
		SyncPerformanceMetrics metrics = syncPerformanceMetricsProvider != null
				? syncPerformanceMetricsProvider.getIfAvailable()
				: null;
		return metrics != null ? metrics.snapshot() : new SyncPerformanceMetrics().snapshot();
	}

	public SystemStatusResponse getSystemStatus() {
		return new SystemStatusResponse(
				appProperties.name(),
				appProperties.version(),
				systemHealthService.getHealthStatus(),
				resolveActiveEnvironment(),
				dateTimeUtil.nowUtc());
	}

	public DistributedSystemStatusResponse getDistributedStatus() {
		RedisHealthTracker tracker = redisHealthTrackerProvider != null
				? redisHealthTrackerProvider.getIfAvailable()
				: null;
		if (tracker == null) {
			return new DistributedSystemStatusResponse(
					"standalone",
					"DISABLED",
					false,
					false,
					false,
					dateTimeUtil.nowUtc());
		}
		var snap = tracker.snapshot();
		return new DistributedSystemStatusResponse(
				snap.instanceId(),
				snap.distributedStatus().name(),
				snap.redisConnected(),
				snap.publisherAvailable(),
				snap.subscriberActive(),
				snap.lastStateChangeAt());
	}

	private String resolveActiveEnvironment() {
		String[] profiles = environment.getActiveProfiles();
		return profiles.length > 0 ? String.join(",", profiles) : "default";
	}
}
