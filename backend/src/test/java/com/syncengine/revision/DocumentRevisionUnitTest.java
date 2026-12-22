package com.syncengine.revision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.syncengine.collaboration.model.DocumentKey;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService.PersistenceOutcome;
import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.collaboration.session.CollaborativeDocumentSession;
import com.syncengine.collaboration.session.CollaborativeDocumentSession.RestorationOutcome;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.serializer.DocumentSerializer;
import com.syncengine.crdt.service.CrdtDocumentSession;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.revision.dto.RevisionDiffLineResponse.DiffChangeType;
import com.syncengine.revision.dto.RevisionDiffResponse;
import com.syncengine.revision.dto.RevisionSummaryResponse;
import com.syncengine.revision.model.RevisionAuthorType;
import com.syncengine.revision.model.RevisionType;
import com.syncengine.revision.service.RevisionDiffService;
import com.syncengine.websocket.room.RoomManager;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessResourceFailureException;
import tools.jackson.databind.ObjectMapper;

/**
 * Unit tests verifying Phase 15 line-level diff calculation, empty/identical/large document
 * comparisons, CRDT-safe server restoration convergence, and persistence-failure rollback.
 */
class DocumentRevisionUnitTest {

	private final RevisionDiffService diffService = new RevisionDiffService();

	@Test
	void computesAddedDeletedModifiedAndIdenticalLinesAndHandlesEmptyAndLargeDocs() {
		RevisionSummaryResponse baseSummary = sampleSummary("rev-1", 1L);
		RevisionSummaryResponse targetSummary = sampleSummary("rev-2", 2L);

		// Added, deleted, modified, unchanged lines
		RevisionDiffResponse diff = diffService.compare(
				baseSummary,
				"line1\noldLine\ntoDelete\nfooter",
				targetSummary,
				"line1\nnewLine\nfooter\nappended");
		assertThat(diff.identical()).isFalse();
		assertThat(diff.unchangedLines()).isEqualTo(2);
		assertThat(diff.modifiedLines()).isEqualTo(1);
		assertThat(diff.deletedLines()).isEqualTo(1);
		assertThat(diff.addedLines()).isEqualTo(1);
		assertThat(diff.lines()).anyMatch(l -> l.type() == DiffChangeType.MODIFIED
				&& "oldLine".equals(l.baseLine()) && "newLine".equals(l.targetLine()));

		// Identical revisions -> zero changes
		RevisionDiffResponse identical = diffService.compare(
				baseSummary, "alpha\nbeta", targetSummary, "alpha\nbeta");
		assertThat(identical.identical()).isTrue();
		assertThat(identical.addedLines()).isZero();
		assertThat(identical.deletedLines()).isZero();
		assertThat(identical.modifiedLines()).isZero();
		assertThat(identical.unchangedLines()).isEqualTo(2);

		// Empty documents
		RevisionDiffResponse bothEmpty = diffService.compare(baseSummary, "", targetSummary, "");
		assertThat(bothEmpty.identical()).isTrue();
		assertThat(bothEmpty.lines()).isEmpty();

		RevisionDiffResponse fromEmpty = diffService.compare(baseSummary, "", targetSummary, "a\nb");
		assertThat(fromEmpty.addedLines()).isEqualTo(2);
		assertThat(fromEmpty.unchangedLines()).isZero();

		// Large documents (> MAX_DP_CELLS) safely fall back without OOM or freeze
		StringBuilder bigA = new StringBuilder();
		StringBuilder bigB = new StringBuilder();
		for (int i = 0; i < 1800; i++) {
			bigA.append("lineA-").append(i).append('\n');
			bigB.append("lineB-").append(i).append('\n');
		}
		RevisionDiffResponse largeDiff = diffService.compare(
				baseSummary, bigA.toString(), targetSummary, bigB.toString());
		assertThat(largeDiff.identical()).isFalse();
		assertThat(largeDiff.modifiedLines()).isEqualTo(1800);
	}

	@Test
	void crdtRestorationPreservesCausalClocksAndConvergesWithConcurrentPeerEdits() {
		String wsId = "675000000000000000000001";
		String fileId = "675000000000000000000002";
		DocumentSerializer serializer = new DocumentSerializer(new ObjectMapper());
		CollaborativeDocumentSession serverSession = new CollaborativeDocumentSession(
				new DocumentKey(wsId, fileId),
				"const v = 1;\nconst bug = true;\n",
				1L,
				serializer);

		// Peer B syncs BEFORE restoration and makes an edit online concurrently at line 1 start
		CollaborativeDocumentSession.SyncSnapshotData snap = serverSession.registerParticipant("conn-b", "conn-b");
		CrdtDocumentSession peerB = serializer.importJson(snap.snapshotJson());
		CrdtDocumentSession localB = CrdtDocumentSession.create(fileId, "conn-b");
		peerB.getDocumentState().forEach(el -> localB.applyOperation(CrdtOperation.insert(
				el.id().toString(), fileId, el.id(), el.predecessorId(), el.value())));
		localB.replicaManager().markApplied("floor", new com.syncengine.crdt.model.ElementId(
				peerB.getReplicaState().localCounter(), "floor"));

		List<CrdtOperation> concurrentPeerOps = localB.insert(0, "// peer-edit\n");

		// Server restores back to "const v = 1;\n"
		RestorationOutcome restoration = serverSession.applyServerRestoration("const v = 1;\n");
		assertThat(restoration.operations()).isNotEmpty();
		assertThat(restoration.resultingVisibleText()).isEqualTo("const v = 1;\n");

		// Peer B receives restoration CRDT ops while server receives Peer B's concurrent ops -> identical convergence!
		for (CrdtOperation op : restoration.operations()) {
			localB.applyOperation(op);
		}
		for (CrdtOperation op : concurrentPeerOps) {
			serverSession.applyClientOperation("conn-b", op);
		}

		assertThat(localB.getVisibleText()).isEqualTo(serverSession.getVisibleText());
		assertThat(serverSession.getVisibleText()).isEqualTo("// peer-edit\nconst v = 1;\n");
	}

	@Test
	@SuppressWarnings("unchecked")
	void restorationRollsBackInMemorySessionWhenMongoPersistenceFails() {
		String wsId = "675000000000000000000001";
		String fileId = "675000000000000000000002";
		DocumentSerializer serializer = new DocumentSerializer(new ObjectMapper());
		RoomManager roomManager = mock(RoomManager.class);
		WorkspaceFileRepository fileRepo = mock(WorkspaceFileRepository.class);
		RgaPersistenceService failingPersistence = mock(RgaPersistenceService.class);

		WorkspaceFile file = new WorkspaceFile(
				wsId, "app.ts", "/app.ts", null, WorkspaceFileType.FILE, "typescript",
				"current broken content", 2L, "u1", "u1", Instant.now(), Instant.now());
		file.setId(fileId);

		when(failingPersistence.recoverDocumentSession(file)).thenAnswer(inv -> {
			CrdtDocumentSession s = CrdtDocumentSession.create(fileId, "server-" + fileId);
			s.insert(0, "current broken content");
			return new RgaPersistenceService.RecoveredDocumentState(s, 22L, 1L, 2L, true);
		});
		when(failingPersistence.persistAcceptedOperations(any(), any(), any(), any(), any(), any()))
				.thenReturn(PersistenceOutcome.failed("Simulated MongoDB outage"));

		DocumentCollaborationManager manager = new DocumentCollaborationManager(roomManager, fileRepo, serializer);
		ObjectProvider<RgaPersistenceService> provider = mock(ObjectProvider.class);
		when(provider.getIfAvailable()).thenReturn(failingPersistence);
		manager.setPersistenceServiceProvider(provider);

		assertThatThrownBy(() -> manager.restoreDocumentContent(file, "old content", "u1"))
				.isInstanceOf(DataAccessResourceFailureException.class);
		assertThat(manager.getAuthoritativeVisibleText(wsId, fileId))
				.contains("current broken content");
	}

	private static RevisionSummaryResponse sampleSummary(String id, long revNum) {
		return new RevisionSummaryResponse(
				id, "ws-1", "file-1", revNum, "u1", "User 1",
				RevisionAuthorType.USER, RevisionType.MANUAL, "msg",
				"hash", 10L, 1, 10, revNum, 1L, 0, null, null, null, Instant.now());
	}
}
