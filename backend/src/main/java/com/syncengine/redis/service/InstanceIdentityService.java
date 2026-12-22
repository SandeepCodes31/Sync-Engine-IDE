package com.syncengine.redis.service;

import com.syncengine.redis.config.RedisDistributedProperties;
import java.net.InetAddress;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Provides a stable unique identifier for the running backend JVM instance so distributed
 * events, ephemeral Redis leases, and self-origin filtering remain unambiguous across restarts
 * and multi-instance deployments.
 */
@Service
public class InstanceIdentityService {

	private final String instanceId;

	public InstanceIdentityService(RedisDistributedProperties properties) {
		String configured = properties.instanceId();
		if (configured != null && !configured.isBlank()) {
			this.instanceId = configured.trim().replaceAll("[^a-zA-Z0-9._-]", "-");
		} else {
			this.instanceId = resolveHostPrefix() + "-" + UUID.randomUUID().toString().substring(0, 8);
		}
	}

	public String getInstanceId() {
		return instanceId;
	}

	private static String resolveHostPrefix() {
		try {
			String host = InetAddress.getLocalHost().getHostName();
			if (host != null && !host.isBlank()) {
				return "inst-" + host.toLowerCase().replaceAll("[^a-z0-9-]", "");
			}
		} catch (Exception ignored) {
			// Fall back safely when DNS hostname lookup is unavailable
		}
		return "inst-local";
	}
}
