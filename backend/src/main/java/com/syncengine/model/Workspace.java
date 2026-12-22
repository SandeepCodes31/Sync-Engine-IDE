package com.syncengine.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "workspaces")
@CompoundIndexes({
	@CompoundIndex(
			name = "idx_ws_members_user_updated",
			def = "{'members.userId': 1, 'updatedAt': -1}")
})
public class Workspace {

	@Id
	private String id;

	private String name;
	private String description;

	@Indexed
	private String ownerId;

	private List<WorkspaceMember> members = new ArrayList<>();
	private Instant createdAt;
	private Instant updatedAt;

	public Workspace() {
	}

	public Workspace(
			String name,
			String description,
			String ownerId,
			List<WorkspaceMember> members,
			Instant createdAt,
			Instant updatedAt) {
		this.name = name;
		this.description = description;
		this.ownerId = ownerId;
		this.members = members != null ? new ArrayList<>(members) : new ArrayList<>();
		this.createdAt = createdAt;
		this.updatedAt = updatedAt;
	}

	public Optional<WorkspaceMember> findMemberByUserId(String userId) {
		if (userId == null) {
			return Optional.empty();
		}
		return members.stream()
				.filter(member -> userId.equals(member.getUserId()))
				.findFirst();
	}

	public boolean hasMember(String userId) {
		return findMemberByUserId(userId).isPresent();
	}

	public String getId() {
		return id;
	}

	public void setId(String id) {
		this.id = id;
	}

	public String getName() {
		return name;
	}

	public void setName(String name) {
		this.name = name;
	}

	public String getDescription() {
		return description;
	}

	public void setDescription(String description) {
		this.description = description;
	}

	public String getOwnerId() {
		return ownerId;
	}

	public void setOwnerId(String ownerId) {
		this.ownerId = ownerId;
	}

	public List<WorkspaceMember> getMembers() {
		return members;
	}

	public void setMembers(List<WorkspaceMember> members) {
		this.members = members != null ? new ArrayList<>(members) : new ArrayList<>();
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public void setCreatedAt(Instant createdAt) {
		this.createdAt = createdAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	public void setUpdatedAt(Instant updatedAt) {
		this.updatedAt = updatedAt;
	}
}
