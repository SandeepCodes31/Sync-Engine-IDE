package com.syncengine.mapper;

import com.syncengine.dto.response.WorkspaceMemberResponse;
import com.syncengine.dto.response.WorkspaceResponse;
import com.syncengine.dto.response.WorkspaceSummaryResponse;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class WorkspaceMapper {

	public WorkspaceMemberResponse toMemberResponse(WorkspaceMember member) {
		return new WorkspaceMemberResponse(
				member.getUserId(),
				member.getUsername(),
				member.getEmail(),
				member.getRole(),
				member.getJoinedAt());
	}

	public WorkspaceSummaryResponse toSummaryResponse(Workspace workspace, WorkspaceRole currentUserRole) {
		return new WorkspaceSummaryResponse(
				workspace.getId(),
				workspace.getName(),
				workspace.getDescription(),
				workspace.getOwnerId(),
				currentUserRole,
				workspace.getMembers().size(),
				workspace.getCreatedAt(),
				workspace.getUpdatedAt());
	}

	public WorkspaceResponse toResponse(Workspace workspace, WorkspaceRole currentUserRole) {
		List<WorkspaceMemberResponse> members = workspace.getMembers().stream()
				.map(this::toMemberResponse)
				.toList();
		return new WorkspaceResponse(
				workspace.getId(),
				workspace.getName(),
				workspace.getDescription(),
				workspace.getOwnerId(),
				currentUserRole,
				members.size(),
				members,
				workspace.getCreatedAt(),
				workspace.getUpdatedAt());
	}
}
