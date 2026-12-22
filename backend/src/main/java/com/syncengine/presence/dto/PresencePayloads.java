package com.syncengine.presence.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.syncengine.presence.model.CrdtAnchor;
import com.syncengine.presence.model.PresenceStatus;
import java.time.Instant;
import java.util.List;

/**
 * Structured client-to-server and server-to-client Phase 11 presence, cursor, and selection DTOs.
 */
public final class PresencePayloads {

	private PresencePayloads() {
	}

	@JsonIgnoreProperties(ignoreUnknown = false)
	public record PresenceJoinRequest(
			String roomId,
			String activeDocumentId) {
	}

	@JsonIgnoreProperties(ignoreUnknown = false)
	public record PresenceLeaveRequest(
			String roomId) {
	}

	@JsonIgnoreProperties(ignoreUnknown = false)
	public record PresenceActivityRequest(
			PresenceStatus status,
			String activeDocumentId) {
	}

	@JsonIgnoreProperties(ignoreUnknown = false)
	public record DocumentViewRequest(
			String documentId) {
	}

	@JsonIgnoreProperties(ignoreUnknown = false)
	public record CursorUpdateRequest(
			String documentId,
			CrdtAnchor anchor,
			Integer lineNumber,
			Integer column) {
	}

	@JsonIgnoreProperties(ignoreUnknown = false)
	public record SelectionUpdateRequest(
			String documentId,
			CrdtAnchor anchor,
			CrdtAnchor head,
			Boolean empty) {
	}

	public record CollaboratorPresenceView(
			String userId,
			String displayName,
			String cursorColor,
			PresenceStatus status,
			int connectionCount,
			List<String> activeDocumentIds,
			Instant lastActivityAt) {
	}

	public record DocumentViewerView(
			String userId,
			String displayName,
			String cursorColor,
			PresenceStatus status,
			int connectionCount) {
	}

	public record PresenceSnapshotEvent(
			String workspaceId,
			List<CollaboratorPresenceView> collaborators) {
	}

	public record UserPresenceChangedEvent(
			String workspaceId,
			CollaboratorPresenceView collaborator,
			List<CollaboratorPresenceView> collaborators) {
	}

	public record UserLeftEvent(
			String workspaceId,
			String userId,
			String connectionId,
			boolean userFullyOfflineInRoom,
			List<CollaboratorPresenceView> collaborators) {
	}

	public record DocumentViewersUpdatedEvent(
			String workspaceId,
			String documentId,
			List<DocumentViewerView> viewers) {
	}

	public record CursorBroadcastEvent(
			String workspaceId,
			String documentId,
			String connectionId,
			String userId,
			String displayName,
			String cursorColor,
			CrdtAnchor anchor,
			int lineNumber,
			int column,
			boolean active,
			Instant updatedAt) {
	}

	public record SelectionBroadcastEvent(
			String workspaceId,
			String documentId,
			String connectionId,
			String userId,
			String displayName,
			String cursorColor,
			CrdtAnchor anchor,
			CrdtAnchor head,
			boolean empty,
			boolean active,
			Instant updatedAt) {
	}
}
