package com.syncengine.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.syncengine.dto.request.CrdtJoinDocumentRequest;
import com.syncengine.dto.request.CrdtSnapshotSaveRequest;
import com.syncengine.dto.request.CrdtUpdateMessageRequest;
import com.syncengine.dto.response.CrdtProtocolMessageType;
import com.syncengine.model.CrdtDocumentMetadata;
import com.syncengine.model.CrdtSnapshot;
import com.syncengine.model.CrdtUpdateRecord;
import com.syncengine.model.User;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.repository.CrdtDocumentMetadataRepository;
import com.syncengine.repository.CrdtSnapshotRepository;
import com.syncengine.repository.CrdtUpdateRecordRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.UserPrincipal;
import com.syncengine.service.CrdtPersistenceService.RecoveryState;
import com.syncengine.service.CrdtSyncService.JoinResult;
import com.syncengine.service.CrdtSyncService.UpdateHandlingResult;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class CrdtSyncAndPersistenceTest {

	@Autowired
	private CrdtPersistenceService crdtPersistenceService;

	@Autowired
	private CrdtSyncService crdtSyncService;

	@Autowired
	private WorkspaceFileService workspaceFileService;

	@Autowired
	private CrdtDocumentMetadataRepository metadataRepository;

	@Autowired
	private CrdtUpdateRecordRepository updateRepository;

	@Autowired
	private CrdtSnapshotRepository snapshotRepository;

	@Autowired
	private WorkspaceFileRepository workspaceFileRepository;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	private String workspaceId;
	private String fileId;
	private UserPrincipal ownerPrincipal;

	@BeforeEach
	void setUp() {
		updateRepository.deleteAll();
		snapshotRepository.deleteAll();
		metadataRepository.deleteAll();
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();

		workspaceId = new ObjectId().toHexString();
		fileId = new ObjectId().toHexString();

		WorkspaceFile file = new WorkspaceFile(
				workspaceId,
				"Main.java",
				"/Main.java",
				null,
				WorkspaceFileType.FILE,
				"java",
				"class Main {}",
				0L,
				"owner-1",
				"owner-1",
				Instant.now(),
				Instant.now());
		file.setId(fileId);
		workspaceFileRepository.save(file);

		User user = new User("owner", "owner@example.com", "hash", Instant.now(), Instant.now(), true);
		user.setId("owner-1");
		ownerPrincipal = new UserPrincipal(user);
	}

	@Test
	void persistsBinaryUpdatesDeduplicatesAndCompactsSafelyWithSnapshot() {
		byte[] update1 = new byte[] {1, 2, 3, 4};
		byte[] update2 = new byte[] {5, 6, 7, 8};
		byte[] update3 = new byte[] {9, 10, 11};

		var res1 = crdtPersistenceService.appendUpdate(
				workspaceId, fileId, "upd-1", update1, "owner-1", "sess-a");
		assertThat(res1.duplicate()).isFalse();
		assertThat(res1.record().getSequence()).isEqualTo(1L);
		assertThat(res1.record().getUpdatePayload()).isEqualTo(update1);

		// Duplicate delivery returns idempotently without advancing sequence
		var dup1 = crdtPersistenceService.appendUpdate(
				workspaceId, fileId, "upd-1", update1, "owner-1", "sess-a");
		assertThat(dup1.duplicate()).isTrue();
		assertThat(dup1.record().getSequence()).isEqualTo(1L);

		var res2 = crdtPersistenceService.appendUpdate(
				workspaceId, fileId, "upd-2", update2, "owner-1", "sess-a");
		var res3 = crdtPersistenceService.appendUpdate(
				workspaceId, fileId, "upd-3", update3, "owner-1", "sess-b");
		assertThat(res2.record().getSequence()).isEqualTo(2L);
		assertThat(res3.record().getSequence()).isEqualTo(3L);

		// Save snapshot at baseSequence = 2 while sequence 3 stays uncompacted
		byte[] snapshotBytes = new byte[] {42, 43, 44};
		byte[] stateVec = new byte[] {1, 0};
		CrdtSnapshot snapshot = crdtPersistenceService
				.saveSnapshotAndCompact(workspaceId, fileId, 2L, snapshotBytes, stateVec, "owner-1")
				.orElseThrow();
		assertThat(snapshot.getSnapshotVersion()).isEqualTo(1L);
		assertThat(snapshot.getBaseSequence()).isEqualTo(2L);

		RecoveryState recovered = crdtPersistenceService.loadRecoveryState(workspaceId, fileId);
		assertThat(recovered.latestSnapshot()).isNotNull();
		assertThat(recovered.latestSnapshot().getSnapshotPayload()).isEqualTo(snapshotBytes);
		assertThat(recovered.pendingUpdates()).hasSize(1);
		assertThat(recovered.pendingUpdates().get(0).getSequence()).isEqualTo(3L);
		assertThat(recovered.pendingUpdates().get(0).getUpdatePayload()).isEqualTo(update3);
	}

	@Test
	void claimInitialSeedOwnershipGrantsSeedOnlyOnceAndMaterializationRejectsStaleSequence() {
		assertThat(crdtPersistenceService.claimInitialSeedOwnership(workspaceId, fileId)).isTrue();
		assertThat(crdtPersistenceService.claimInitialSeedOwnership(workspaceId, fileId)).isFalse();

		assertThat(crdtPersistenceService.recordMaterializedSequence(workspaceId, fileId, 5L)).isTrue();
		assertThat(crdtPersistenceService.recordMaterializedSequence(workspaceId, fileId, 3L)).isFalse();
		assertThat(crdtPersistenceService.recordMaterializedSequence(workspaceId, fileId, 5L)).isTrue();
	}

	@Test
	void syncServiceRejectsMalformedPayloadsAndReportsPersistenceFailuresWithoutFalseAck() {
		WorkspaceFileService mockFileService = mock(WorkspaceFileService.class);
		CrdtPersistenceService mockPersistence = mock(CrdtPersistenceService.class);
		WorkspaceFile mockFile = new WorkspaceFile(
				workspaceId, "Main.java", "/Main.java", null, WorkspaceFileType.FILE,
				"java", "init", 0L, "owner-1", "owner-1", Instant.now(), Instant.now());
		mockFile.setId(fileId);
		when(mockFileService.requireAuthorizedFile(workspaceId, fileId, "owner-1")).thenReturn(mockFile);

		CrdtSyncService isolatedSync = new CrdtSyncService(
				mockFileService,
				mockPersistence,
				new com.syncengine.util.DateTimeUtil(java.time.Clock.systemUTC()));

		// Malformed Base64 rejected
		assertThatThrownBy(() -> isolatedSync.handleDocumentUpdate(
				workspaceId,
				fileId,
				ownerPrincipal,
				new CrdtUpdateMessageRequest("u1", "not!!base64", "sess-a")))
				.isInstanceOf(IllegalArgumentException.class);

		// Oversized payload rejected
		byte[] tooLarge = new byte[CrdtSyncService.MAX_UPDATE_BYTES + 10];
		String hugeB64 = Base64.getEncoder().encodeToString(tooLarge);
		assertThatThrownBy(() -> isolatedSync.handleDocumentUpdate(
				workspaceId,
				fileId,
				ownerPrincipal,
				new CrdtUpdateMessageRequest("u2", hugeB64, "sess-a")))
				.isInstanceOf(IllegalArgumentException.class);

		// DB failure yields ERROR (persisted=false), never DOCUMENT_SYNC_COMPLETE or relay
		when(mockPersistence.appendUpdate(any(), any(), any(), any(), any(), any()))
				.thenThrow(new DataAccessResourceFailureException("MongoDB connection lost"));
		String validB64 = Base64.getEncoder().encodeToString(new byte[] {1, 2, 3});
		UpdateHandlingResult failRes = isolatedSync.handleDocumentUpdate(
				workspaceId,
				fileId,
				ownerPrincipal,
				new CrdtUpdateMessageRequest("u3", validB64, "sess-a"));

		assertThat(failRes.ackResponse()).isNull();
		assertThat(failRes.relayMessage()).isNull();
		assertThat(failRes.errorResponse()).isNotNull();
		assertThat(failRes.errorResponse().messageType()).isEqualTo(CrdtProtocolMessageType.ERROR);
		assertThat(failRes.errorResponse().persisted()).isFalse();
	}

	@Test
	void syncServiceJoinBuildsRecoveryPayloadAndPeerSyncRequest() {
		WorkspaceFileService mockFileService = mock(WorkspaceFileService.class);
		WorkspaceFile mockFile = new WorkspaceFile(
				workspaceId, "Main.java", "/Main.java", null, WorkspaceFileType.FILE,
				"java", "class Main {}", 0L, "owner-1", "owner-1", Instant.now(), Instant.now());
		mockFile.setId(fileId);
		when(mockFileService.requireAuthorizedFile(workspaceId, fileId, "owner-1")).thenReturn(mockFile);

		CrdtSyncService syncWithRealPersistence = new CrdtSyncService(
				mockFileService,
				crdtPersistenceService,
				new com.syncengine.util.DateTimeUtil(java.time.Clock.systemUTC()));

		String svB64 = Base64.getEncoder().encodeToString(new byte[] {0});
		JoinResult join1 = syncWithRealPersistence.joinDocument(
				workspaceId, fileId, ownerPrincipal, new CrdtJoinDocumentRequest("sess-1", svB64));
		assertThat(join1.syncResponse().messageType()).isEqualTo(CrdtProtocolMessageType.DOCUMENT_SYNC_RESPONSE);
		assertThat(join1.syncResponse().requiresSeedFromContent()).isEqualTo("class Main {}");
		assertThat(join1.peerSyncRequest()).isNotNull();
		assertThat(join1.peerSyncRequest().messageType()).isEqualTo(CrdtProtocolMessageType.DOCUMENT_SYNC_REQUEST);

		// Second simultaneous join does NOT get duplicate seed ownership
		JoinResult join2 = syncWithRealPersistence.joinDocument(
				workspaceId, fileId, ownerPrincipal, new CrdtJoinDocumentRequest("sess-2", svB64));
		assertThat(join2.syncResponse().requiresSeedFromContent()).isNull();
	}
}
