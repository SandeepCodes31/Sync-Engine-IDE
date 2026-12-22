package com.syncengine.service;

import com.syncengine.exception.ResourceNotFoundException;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.repository.WorkspaceRepository;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import org.bson.types.ObjectId;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

@Service
public class WorkspaceAuthorizationService {

	private static final long WORKSPACE_CACHE_TTL_MS = 3_000L;
	private static final int MAX_CACHED_WORKSPACES = 4096;

	private final WorkspaceRepository workspaceRepository;
	private final ConcurrentHashMap<String, CachedWorkspace> workspaceCache = new ConcurrentHashMap<>();

	public WorkspaceAuthorizationService(WorkspaceRepository workspaceRepository) {
		this.workspaceRepository = workspaceRepository;
	}

	public void validateWorkspaceId(String workspaceId) {
		validateObjectId(workspaceId, "Invalid workspace ID format");
	}

	public void validateObjectId(String id, String errorMessage) {
		if (id == null || !ObjectId.isValid(id)) {
			throw new IllegalArgumentException(errorMessage);
		}
	}

	public Workspace requireWorkspaceMember(String workspaceId, String userId) {
		validateWorkspaceId(workspaceId);
		Workspace workspace = loadWorkspaceCached(workspaceId, false);
		if (workspace.findMemberByUserId(userId).isPresent()) {
			return workspace;
		}
		// Cache miss for newly added member (e.g. another instance or direct repository write): refresh once before denying.
		Workspace fresh = loadWorkspaceCached(workspaceId, true);
		requireMember(fresh, userId);
		return fresh;
	}

	public void evictWorkspace(String workspaceId) {
		if (workspaceId != null) {
			workspaceCache.remove(workspaceId);
		}
	}

	public void clearCache() {
		workspaceCache.clear();
	}

	private Workspace loadWorkspaceCached(String workspaceId, boolean forceRefresh) {
		long nowMs = System.currentTimeMillis();
		if (!forceRefresh) {
			CachedWorkspace cached = workspaceCache.get(workspaceId);
			if (cached != null && (nowMs - cached.cachedAtMs()) < WORKSPACE_CACHE_TTL_MS) {
				return cached.workspace();
			}
		}
		Workspace fresh = workspaceRepository.findById(workspaceId)
				.orElseThrow(() -> {
					workspaceCache.remove(workspaceId);
					return new ResourceNotFoundException("Workspace was not found");
				});
		if (workspaceCache.size() >= MAX_CACHED_WORKSPACES) {
			workspaceCache.clear();
		}
		workspaceCache.put(workspaceId, new CachedWorkspace(fresh, nowMs));
		return fresh;
	}

	private record CachedWorkspace(Workspace workspace, long cachedAtMs) {
	}

	public WorkspaceMember requireMember(Workspace workspace, String userId) {
		return workspace.findMemberByUserId(userId)
				.orElseThrow(() -> new AccessDeniedException("You do not have access to this workspace"));
	}

	public WorkspaceMember requireAnyRole(
			Workspace workspace,
			String userId,
			WorkspaceRole... allowedRoles) {
		WorkspaceMember member = requireMember(workspace, userId);
		boolean allowed = Arrays.stream(allowedRoles)
				.anyMatch(role -> role == member.getRole());
		if (!allowed) {
			throw new AccessDeniedException("You do not have permission to perform this action");
		}
		return member;
	}

	public WorkspaceMember requireEditorAccess(String workspaceId, String userId) {
		Workspace workspace = requireWorkspaceMember(workspaceId, userId);
		WorkspaceMember member = requireMember(workspace, userId);
		if (member.getRole() == WorkspaceRole.VIEWER) {
			throw new AccessDeniedException("Viewers have read-only access to this workspace");
		}
		return member;
	}

	public WorkspaceMember requireOwner(Workspace workspace, String userId) {
		WorkspaceMember member = requireMember(workspace, userId);
		if (member.getRole() != WorkspaceRole.OWNER) {
			throw new AccessDeniedException("Only the workspace owner can perform this action");
		}
		return member;
	}

	public void validateMemberRemoval(WorkspaceMember actor, WorkspaceMember target) {
		if (actor.getRole() == WorkspaceRole.MEMBER || actor.getRole() == WorkspaceRole.VIEWER) {
			throw new AccessDeniedException("Only workspace owners and admins can remove members");
		}
		if (target.getRole() == WorkspaceRole.OWNER) {
			throw new AccessDeniedException("The workspace owner cannot be removed");
		}
		if (actor.getUserId().equals(target.getUserId())) {
			throw new IllegalArgumentException("Use the leave workspace endpoint to remove yourself");
		}
		if (actor.getRole() == WorkspaceRole.ADMIN
				&& target.getRole() != WorkspaceRole.MEMBER
				&& target.getRole() != WorkspaceRole.VIEWER) {
			throw new AccessDeniedException("Admins can only remove standard members or viewers");
		}
	}

	public WorkspaceRole parseAssignableRole(String rawRole) {
		if (rawRole == null || rawRole.isBlank()) {
			throw new IllegalArgumentException("Role is required");
		}
		String normalized = rawRole.trim().toUpperCase(Locale.ROOT);
		if ("EDITOR".equals(normalized)) {
			return WorkspaceRole.MEMBER;
		}
		WorkspaceRole parsed;
		try {
			parsed = WorkspaceRole.valueOf(normalized);
		} catch (IllegalArgumentException ex) {
			throw new IllegalArgumentException("Invalid workspace role. Allowed values: ADMIN, MEMBER, VIEWER");
		}
		if (parsed == WorkspaceRole.OWNER) {
			throw new IllegalArgumentException("OWNER role cannot be assigned through this endpoint");
		}
		return parsed;
	}
}
