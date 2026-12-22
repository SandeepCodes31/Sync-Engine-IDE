package com.syncengine.model;

import java.time.Instant;
import org.springframework.data.mongodb.core.index.Indexed;

public class WorkspaceMember {

	@Indexed
	private String userId;

	private String username;
	private String email;
	private WorkspaceRole role;
	private Instant joinedAt;

	public WorkspaceMember() {
	}

	public WorkspaceMember(
			String userId,
			String username,
			String email,
			WorkspaceRole role,
			Instant joinedAt) {
		this.userId = userId;
		this.username = username;
		this.email = email;
		this.role = role;
		this.joinedAt = joinedAt;
	}

	public String getUserId() {
		return userId;
	}

	public void setUserId(String userId) {
		this.userId = userId;
	}

	public String getUsername() {
		return username;
	}

	public void setUsername(String username) {
		this.username = username;
	}

	public String getEmail() {
		return email;
	}

	public void setEmail(String email) {
		this.email = email;
	}

	public WorkspaceRole getRole() {
		return role;
	}

	public void setRole(WorkspaceRole role) {
		this.role = role;
	}

	public Instant getJoinedAt() {
		return joinedAt;
	}

	public void setJoinedAt(Instant joinedAt) {
		this.joinedAt = joinedAt;
	}
}
