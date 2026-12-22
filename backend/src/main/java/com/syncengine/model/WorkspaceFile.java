package com.syncengine.model;

import java.time.Instant;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "workspace_files")
@CompoundIndexes({
	@CompoundIndex(
			name = "uniq_workspace_parent_name",
			def = "{'workspaceId': 1, 'parentId': 1, 'name': 1}",
			unique = true),
	@CompoundIndex(
			name = "uniq_workspace_path",
			def = "{'workspaceId': 1, 'path': 1}",
			unique = true),
	@CompoundIndex(
			name = "idx_workspace_type_name",
			def = "{'workspaceId': 1, 'type': 1, 'name': 1}")
})
public class WorkspaceFile {

	@Id
	private String id;

	@Indexed
	private String workspaceId;

	private String name;
	private String path;
	private String parentId;
	private WorkspaceFileType type;
	private String language;
	private String content;
	private long revision;
	private String createdBy;
	private String lastModifiedBy;
	private Instant createdAt;
	private Instant updatedAt;

	public WorkspaceFile() {
	}

	public WorkspaceFile(
			String workspaceId,
			String name,
			String path,
			String parentId,
			WorkspaceFileType type,
			String language,
			String content,
			long revision,
			String createdBy,
			String lastModifiedBy,
			Instant createdAt,
			Instant updatedAt) {
		this.workspaceId = workspaceId;
		this.name = name;
		this.path = path;
		this.parentId = parentId;
		this.type = type;
		this.language = language;
		this.content = content;
		this.revision = revision;
		this.createdBy = createdBy;
		this.lastModifiedBy = lastModifiedBy;
		this.createdAt = createdAt;
		this.updatedAt = updatedAt;
	}

	public String getId() {
		return id;
	}

	public void setId(String id) {
		this.id = id;
	}

	public String getWorkspaceId() {
		return workspaceId;
	}

	public void setWorkspaceId(String workspaceId) {
		this.workspaceId = workspaceId;
	}

	public String getName() {
		return name;
	}

	public void setName(String name) {
		this.name = name;
	}

	public String getPath() {
		return path;
	}

	public void setPath(String path) {
		this.path = path;
	}

	public String getParentId() {
		return parentId;
	}

	public void setParentId(String parentId) {
		this.parentId = parentId;
	}

	public WorkspaceFileType getType() {
		return type;
	}

	public void setType(WorkspaceFileType type) {
		this.type = type;
	}

	public String getLanguage() {
		return language;
	}

	public void setLanguage(String language) {
		this.language = language;
	}

	public String getContent() {
		return content;
	}

	public void setContent(String content) {
		this.content = content;
	}

	public long getRevision() {
		return revision;
	}

	public void setRevision(long revision) {
		this.revision = revision;
	}

	public String getCreatedBy() {
		return createdBy;
	}

	public void setCreatedBy(String createdBy) {
		this.createdBy = createdBy;
	}

	public String getLastModifiedBy() {
		return lastModifiedBy;
	}

	public void setLastModifiedBy(String lastModifiedBy) {
		this.lastModifiedBy = lastModifiedBy;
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
