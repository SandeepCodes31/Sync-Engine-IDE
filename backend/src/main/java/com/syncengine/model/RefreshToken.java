package com.syncengine.model;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "refresh_tokens")
public class RefreshToken {

	@Id
	private String id;

	@Indexed(unique = true)
	private String tokenHash;

	@Indexed
	private String userId;

	@Indexed
	private String sessionId;

	private String deviceSummary;
	private String ipAddressMasked;
	private Instant lastUsedAt;

	private Instant expiresAt;
	private boolean revoked;
	private Instant revokedAt;
	private Instant createdAt;

	public RefreshToken() {
	}

	public RefreshToken(
			String tokenHash,
			String userId,
			Instant expiresAt,
			boolean revoked,
			Instant revokedAt,
			Instant createdAt) {
		this.tokenHash = tokenHash;
		this.userId = userId;
		this.expiresAt = expiresAt;
		this.revoked = revoked;
		this.revokedAt = revokedAt;
		this.createdAt = createdAt;
	}

	public String getId() {
		return id;
	}

	public void setId(String id) {
		this.id = id;
	}

	public String getTokenHash() {
		return tokenHash;
	}

	public void setTokenHash(String tokenHash) {
		this.tokenHash = tokenHash;
	}

	public String getUserId() {
		return userId;
	}

	public void setUserId(String userId) {
		this.userId = userId;
	}

	public Instant getExpiresAt() {
		return expiresAt;
	}

	public void setExpiresAt(Instant expiresAt) {
		this.expiresAt = expiresAt;
	}

	public boolean isRevoked() {
		return revoked;
	}

	public void setRevoked(boolean revoked) {
		this.revoked = revoked;
	}

	public Instant getRevokedAt() {
		return revokedAt;
	}

	public void setRevokedAt(Instant revokedAt) {
		this.revokedAt = revokedAt;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public void setCreatedAt(Instant createdAt) {
		this.createdAt = createdAt;
	}

	public String getSessionId() {
		return sessionId;
	}

	public void setSessionId(String sessionId) {
		this.sessionId = sessionId;
	}

	public String getDeviceSummary() {
		return deviceSummary;
	}

	public void setDeviceSummary(String deviceSummary) {
		this.deviceSummary = deviceSummary;
	}

	public String getIpAddressMasked() {
		return ipAddressMasked;
	}

	public void setIpAddressMasked(String ipAddressMasked) {
		this.ipAddressMasked = ipAddressMasked;
	}

	public Instant getLastUsedAt() {
		return lastUsedAt;
	}

	public void setLastUsedAt(Instant lastUsedAt) {
		this.lastUsedAt = lastUsedAt;
	}
}
