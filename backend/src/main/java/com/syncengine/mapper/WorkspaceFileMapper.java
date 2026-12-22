package com.syncengine.mapper;

import com.syncengine.dto.response.WorkspaceFileResponse;
import com.syncengine.dto.response.WorkspaceFileTreeNodeResponse;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class WorkspaceFileMapper {

	private static final Comparator<WorkspaceFile> TREE_SORT_ORDER = Comparator
			.comparing((WorkspaceFile item) -> item.getType() == WorkspaceFileType.FOLDER ? 0 : 1)
			.thenComparing(item -> item.getName().toLowerCase());

	public WorkspaceFileResponse toResponse(WorkspaceFile file) {
		return new WorkspaceFileResponse(
				file.getId(),
				file.getWorkspaceId(),
				file.getParentId(),
				file.getName(),
				file.getPath(),
				file.getType(),
				file.getLanguage(),
				file.getType() == WorkspaceFileType.FILE ? file.getContent() : null,
				file.getRevision(),
				file.getCreatedBy(),
				file.getLastModifiedBy(),
				file.getCreatedAt(),
				file.getUpdatedAt());
	}

	public List<WorkspaceFileTreeNodeResponse> toTree(List<WorkspaceFile> items) {
		List<WorkspaceFile> sorted = items.stream()
				.sorted(TREE_SORT_ORDER)
				.toList();

		Map<String, List<WorkspaceFile>> childrenByParent = new LinkedHashMap<>();
		for (WorkspaceFile item : sorted) {
			String key = item.getParentId();
			childrenByParent.computeIfAbsent(key, ignored -> new ArrayList<>()).add(item);
		}

		return buildNodes(null, childrenByParent);
	}

	private List<WorkspaceFileTreeNodeResponse> buildNodes(
			String parentId,
			Map<String, List<WorkspaceFile>> childrenByParent) {
		List<WorkspaceFile> directChildren = childrenByParent.getOrDefault(parentId, List.of());
		List<WorkspaceFileTreeNodeResponse> nodes = new ArrayList<>(directChildren.size());
		for (WorkspaceFile child : directChildren) {
			List<WorkspaceFileTreeNodeResponse> nestedChildren = child.getType() == WorkspaceFileType.FOLDER
					? buildNodes(child.getId(), childrenByParent)
					: List.of();
			nodes.add(new WorkspaceFileTreeNodeResponse(
					child.getId(),
					child.getWorkspaceId(),
					child.getParentId(),
					child.getName(),
					child.getPath(),
					child.getType(),
					child.getLanguage(),
					child.getRevision(),
					child.getCreatedBy(),
					child.getLastModifiedBy(),
					child.getCreatedAt(),
					child.getUpdatedAt(),
					nestedChildren));
		}
		return nodes;
	}
}
