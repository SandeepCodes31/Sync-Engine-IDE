package com.syncengine.search.service;

import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.search.dto.GlobalSearchResponse;
import com.syncengine.search.dto.GlobalSearchResponse.CollaboratorSearchResult;
import com.syncengine.search.dto.GlobalSearchResponse.FileSearchResult;
import com.syncengine.search.dto.GlobalSearchResponse.FolderSearchResult;
import com.syncengine.search.dto.GlobalSearchResponse.WorkspaceSearchResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

/**
 * Executes permission-scoped search across workspaces, files, folders, and workspace collaborators
 * strictly limited to workspaces where the authenticated caller holds active membership.
 */
@Service
public class GlobalSearchService {

	private static final int DEFAULT_LIMIT = 8;
	private static final int MAX_LIMIT = 20;
	private static final int MAX_QUERY_LENGTH = 100;

	private final WorkspaceRepository workspaceRepository;
	private final MongoTemplate mongoTemplate;

	public GlobalSearchService(
			WorkspaceRepository workspaceRepository,
			MongoTemplate mongoTemplate) {
		this.workspaceRepository = workspaceRepository;
		this.mongoTemplate = mongoTemplate;
	}

	public GlobalSearchResponse search(String actorUserId, String rawQuery, int requestedLimit) {
		String normalizedQuery = rawQuery == null ? "" : rawQuery.trim();
		if (normalizedQuery.length() > MAX_QUERY_LENGTH) {
			normalizedQuery = normalizedQuery.substring(0, MAX_QUERY_LENGTH);
		}
		if (normalizedQuery.isEmpty() || actorUserId == null || actorUserId.isBlank()) {
			return new GlobalSearchResponse(normalizedQuery, List.of(), List.of(), List.of(), List.of(), 0);
		}

		int limit = requestedLimit <= 0 ? DEFAULT_LIMIT : Math.min(MAX_LIMIT, requestedLimit);
		String lowerQuery = normalizedQuery.toLowerCase(Locale.ROOT);

		List<Workspace> accessibleWorkspaces =
				workspaceRepository.findByMembersUserIdOrderByUpdatedAtDesc(actorUserId);
		if (accessibleWorkspaces.isEmpty()) {
			return new GlobalSearchResponse(normalizedQuery, List.of(), List.of(), List.of(), List.of(), 0);
		}

		Map<String, String> workspaceNames = new LinkedHashMap<>();
		List<String> workspaceIds = new ArrayList<>(accessibleWorkspaces.size());
		List<WorkspaceSearchResult> workspaceResults = new ArrayList<>();
		List<CollaboratorSearchResult> collaboratorResults = new ArrayList<>();
		Set<String> seenCollaborators = new LinkedHashSet<>();

		for (Workspace ws : accessibleWorkspaces) {
			workspaceIds.add(ws.getId());
			workspaceNames.put(ws.getId(), ws.getName());

			String role = ws.findMemberByUserId(actorUserId)
					.map(m -> m.getRole().name())
					.orElse("MEMBER");

			if (workspaceResults.size() < limit
					&& (containsIgnoreCase(ws.getName(), lowerQuery)
							|| containsIgnoreCase(ws.getDescription(), lowerQuery))) {
				workspaceResults.add(new WorkspaceSearchResult(
						ws.getId(),
						ws.getName(),
						ws.getDescription() != null ? ws.getDescription() : "",
						role,
						ws.getMembers().size(),
						ws.getUpdatedAt()));
			}

			if (collaboratorResults.size() < limit) {
				for (WorkspaceMember member : ws.getMembers()) {
					if (member.getUserId() == null || member.getUsername() == null) {
						continue;
					}
					if (!containsIgnoreCase(member.getUsername(), lowerQuery)) {
						continue;
					}
					String dedupeKey = member.getUserId() + ":" + ws.getId();
					if (seenCollaborators.add(dedupeKey)) {
						collaboratorResults.add(new CollaboratorSearchResult(
								member.getUserId(),
								member.getUsername(),
								ws.getId(),
								ws.getName(),
								member.getRole().name()));
						if (collaboratorResults.size() >= limit) {
							break;
						}
					}
				}
			}
		}

		String safeRegex = Pattern.quote(normalizedQuery);
		List<FileSearchResult> fileResults = findMatchingEntries(
				workspaceIds, safeRegex, WorkspaceFileType.FILE, limit)
				.stream()
				.map(f -> new FileSearchResult(
						f.getId(),
						f.getWorkspaceId(),
						workspaceNames.getOrDefault(f.getWorkspaceId(), "Workspace"),
						f.getName(),
						f.getPath(),
						f.getLanguage(),
						f.getUpdatedAt()))
				.toList();

		List<FolderSearchResult> folderResults = findMatchingEntries(
				workspaceIds, safeRegex, WorkspaceFileType.FOLDER, limit)
				.stream()
				.map(f -> new FolderSearchResult(
						f.getId(),
						f.getWorkspaceId(),
						workspaceNames.getOrDefault(f.getWorkspaceId(), "Workspace"),
						f.getName(),
						f.getPath(),
						f.getUpdatedAt()))
				.toList();

		int totalResults = workspaceResults.size()
				+ fileResults.size()
				+ folderResults.size()
				+ collaboratorResults.size();

		return new GlobalSearchResponse(
				normalizedQuery,
				workspaceResults,
				fileResults,
				folderResults,
				collaboratorResults,
				totalResults);
	}

	private List<WorkspaceFile> findMatchingEntries(
			List<String> workspaceIds,
			String escapedRegex,
			WorkspaceFileType type,
			int limit) {
		Criteria criteria = new Criteria().andOperator(
				Criteria.where("workspaceId").in(workspaceIds),
				Criteria.where("type").is(type),
				new Criteria().orOperator(
						Criteria.where("name").regex(escapedRegex, "i"),
						Criteria.where("path").regex(escapedRegex, "i")));
		Query query = Query.query(criteria)
				.with(Sort.by(Sort.Order.desc("updatedAt")))
				.limit(limit);
		query.fields()
				.include("_id")
				.include("workspaceId")
				.include("name")
				.include("path")
				.include("type")
				.include("language")
				.include("updatedAt");
		return mongoTemplate.find(query, WorkspaceFile.class);
	}

	private static boolean containsIgnoreCase(String value, String lowerNeedle) {
		return value != null && value.toLowerCase(Locale.ROOT).contains(lowerNeedle);
	}
}
