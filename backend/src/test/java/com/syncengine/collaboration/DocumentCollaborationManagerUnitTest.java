package com.syncengine.collaboration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.collaboration.session.CollaborativeDocumentSession.OperationApplicationOutcome;
import com.syncengine.collaboration.session.CollaborativeDocumentSession.SyncSnapshotData;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.ElementId;
import com.syncengine.crdt.model.OperationStatus;
import com.syncengine.crdt.serializer.DocumentSerializer;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.service.WorkspaceAuthorizationService;
import com.syncengine.websocket.config.WebSocketProperties;
import com.syncengine.websocket.exception.WebSocketProtocolException;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.session.InMemoryConnectionRegistry;
import java.time.Instant;
import java.util.Optional;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class DocumentCollaborationManagerUnitTest {

	private RoomManager roomManager;
	private WorkspaceAuthorizationService authorizationService;
	private WorkspaceFileRepository fileRepository;
	private DocumentCollaborationManager manager;
	private InMemoryConnectionRegistry registry;

	private String wsId;
	private String fileId;
	private String folderId;

	@BeforeEach
	void setUp() {
		WebSocketProperties props = new WebSocketProperties(10, 20, 65536, 15000, 45000, 10, 120, 500);
		registry = new InMemoryConnectionRegistry(props);
		authorizationService = mock(WorkspaceAuthorizationService.class);
		roomManager = new RoomManager(registry, authorizationService, props);
		fileRepository = mock(WorkspaceFileRepository.class);
		DocumentSerializer serializer = new DocumentSerializer(new ObjectMapper());
		manager = new DocumentCollaborationManager(roomManager, fileRepository, serializer);

		wsId = new ObjectId().toHexString();
		fileId = new ObjectId().toHexString();
		folderId = new ObjectId().toHexString();

		Instant now = Instant.now();
		when(authorizationService.requireWorkspaceMember(wsId, "u1")).thenReturn(new Workspace());
		when(authorizationService.requireWorkspaceMember(wsId, "u2")).thenReturn(new Workspace());

		WorkspaceFile codeFile = new WorkspaceFile(
				wsId, "App.ts", "/App.ts", null, WorkspaceFileType.FILE, "typescript",
				"ABC", 1L, "u1", "u1", now, now);
		codeFile.setId(fileId);
		WorkspaceFile folder = new WorkspaceFile(
				wsId, "src", "/src", null, WorkspaceFileType.FOLDER, null,
				null, 0L, "u1", "u1", now, now);
		folder.setId(folderId);

		when(fileRepository.findByIdAndWorkspaceId(fileId, wsId)).thenReturn(Optional.of(codeFile));
		when(fileRepository.findByIdAndWorkspaceId(folderId, wsId)).thenReturn(Optional.of(folder));

		registry.register("conn-1", "u1", "u1@example.com", "alice", now);
		registry.register("conn-2", "u2", "u2@example.com", "bob", now);
		roomManager.joinRoom("conn-1", "u1", wsId);
		roomManager.joinRoom("conn-2", "u2", wsId);
	}

	@Test
	void enforcesRoomMembershipFolderRejectionAndSpoofingChecks() {
		// Folders cannot open as documents
		assertThatThrownBy(() -> manager.subscribeAndSync("conn-1", "u1", wsId, folderId, "conn-1"))
				.isInstanceOf(WebSocketProtocolException.class)
				.hasMessageContaining("Folders cannot be opened");

		// Connection outside room rejected
		Instant now = Instant.now();
		registry.register("conn-out", "u3", "u3@example.com", "outsider", now);
		assertThatThrownBy(() -> manager.subscribeAndSync("conn-out", "u3", wsId, fileId, "conn-out"))
				.isInstanceOf(WebSocketProtocolException.class)
				.hasMessageContaining("Join workspace room");

		SyncSnapshotData snap1 = manager.subscribeAndSync("conn-1", "u1", wsId, fileId, "conn-1");
		SyncSnapshotData snap2 = manager.subscribeAndSync("conn-2", "u2", wsId, fileId, "conn-2");
		assertThat(snap1.participantCount()).isEqualTo(1);
		assertThat(snap2.participantCount()).isEqualTo(2);

		// Spoofed replicaId (conn-2 trying to claim conn-1's ElementId) rejected
		CrdtOperation spoofed = CrdtOperation.insert(
				"conn-1:99", fileId, new ElementId(99, "conn-1"), null, "!");
		assertThatThrownBy(() -> manager.processClientOperation("conn-2", wsId, fileId, spoofed))
				.isInstanceOf(WebSocketProtocolException.class)
				.hasMessageContaining("does not match authenticated connection replica");
	}

	@Test
	void appliesValidOperationsDeduplicatesRepeatsAndCleansUpParticipants() {
		manager.subscribeAndSync("conn-1", "u1", wsId, fileId, "conn-1");
		manager.subscribeAndSync("conn-2", "u2", wsId, fileId, "conn-2");

		CrdtOperation insert = CrdtOperation.insert(
				"conn-1:10", fileId, new ElementId(10, "conn-1"), null, ">");
		OperationApplicationOutcome applied = manager.processClientOperation("conn-1", wsId, fileId, insert);
		assertThat(applied.status()).isEqualTo(OperationStatus.APPLIED);
		assertThat(applied.targetConnectionIds()).containsExactly("conn-2");
		assertThat(manager.getAuthoritativeVisibleText(wsId, fileId)).contains(">ABC");

		// Re-applying same operation is idempotently detected and not re-broadcast
		OperationApplicationOutcome dup = manager.processClientOperation("conn-1", wsId, fileId, insert);
		assertThat(dup.status()).isEqualTo(OperationStatus.DUPLICATE_IGNORED);
		assertThat(dup.appliedOperations()).isEmpty();

		manager.unsubscribeDocument("conn-2", wsId, fileId);
		CrdtOperation second = CrdtOperation.insert(
				"conn-1:11", fileId, new ElementId(11, "conn-1"), new ElementId(10, "conn-1"), ">");
		OperationApplicationOutcome afterUnsub = manager.processClientOperation("conn-1", wsId, fileId, second);
		assertThat(afterUnsub.targetConnectionIds()).isEmpty();

		manager.evictDocumentSession(wsId, fileId);
		assertThat(manager.getActiveSessionCount()).isZero();
	}
}
