package com.syncengine.collaboration.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.syncengine.collaboration.persistence.model.RgaDocumentEntity;
import com.syncengine.collaboration.persistence.model.RgaOperationEntity;
import com.syncengine.collaboration.persistence.model.RgaSnapshotEntity;
import com.syncengine.collaboration.persistence.repository.RgaDocumentRepository;
import com.syncengine.collaboration.persistence.repository.RgaOperationRepository;
import com.syncengine.collaboration.persistence.repository.RgaSnapshotRepository;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService.PersistenceOutcome;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService.RecoveredDocumentState;
import com.syncengine.collaboration.persistence.service.RgaPersistenceService.SnapshotCapture;
import com.syncengine.collaboration.service.DocumentCollaborationManager;
import com.syncengine.collaboration.session.CollaborativeDocumentSession.SyncSnapshotData;
import com.syncengine.crdt.model.CrdtElement;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.ElementId;
import com.syncengine.crdt.serializer.DocumentSerializer;
import com.syncengine.crdt.service.CrdtDocumentSession;
import com.syncengine.dto.request.CreateFileRequest;
import com.syncengine.dto.request.RenameFileRequest;
import com.syncengine.dto.request.SaveFileContentRequest;
import com.syncengine.dto.response.WorkspaceFileResponse;
import com.syncengine.model.User;
import com.syncengine.model.Workspace;
import com.syncengine.model.WorkspaceFile;
import com.syncengine.model.WorkspaceFileType;
import com.syncengine.model.WorkspaceMember;
import com.syncengine.model.WorkspaceRole;
import com.syncengine.redis.event.DistributedEventEnvelope;
import com.syncengine.redis.event.DistributedEventType;
import com.syncengine.repository.UserRepository;
import com.syncengine.repository.WorkspaceFileRepository;
import com.syncengine.repository.WorkspaceRepository;
import com.syncengine.security.JwtService;
import com.syncengine.service.WorkspaceFileService;
import com.syncengine.service.WorkspaceService;
import com.syncengine.util.DateTimeUtil;
import com.syncengine.websocket.handler.DocumentCollaborationHandler;
import com.syncengine.websocket.protocol.WsEnvelope;
import com.syncengine.websocket.protocol.WsMessageType;
import com.syncengine.websocket.room.RoomManager;
import com.syncengine.websocket.service.WebSocketMessageSender;
import com.syncengine.websocket.session.ConnectionStatus;
import com.syncengine.websocket.session.WebSocketConnectionMetadata;
import java.lang.reflect.Type;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import tools.jackson.databind.ObjectMapper;

/**
 * Comprehensive Phase 13 real MongoDB integration suite covering durable RGA CRDT
 * persistence, index creation, compaction, idempotency, concurrent edits, restart recovery,
 * workspace isolation, multi-instance convergence, and WebSocket persistence ack semantics.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class RgaMongoPersistenceIntegrationTest {

	@LocalServerPort
	private int port;

	@Autowired
	private MongoTemplate mongoTemplate;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private WorkspaceRepository workspaceRepository;

	@Autowired
	private WorkspaceFileRepository workspaceFileRepository;

	@Autowired
	private RgaDocumentRepository rgaDocumentRepository;

	@Autowired
	private RgaSnapshotRepository rgaSnapshotRepository;

	@Autowired
	private RgaOperationRepository rgaOperationRepository;

	@Autowired
	private WorkspaceFileService workspaceFileService;

	@Autowired
	private WorkspaceService workspaceService;

	@Autowired
	private RgaPersistenceService rgaPersistenceService;

	@Autowired
	private DocumentCollaborationManager collaborationManager;

	@Autowired
	private DocumentSerializer documentSerializer;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private DateTimeUtil dateTimeUtil;

	private User userA;
	private User userB;
	private Workspace workspaceA;
	private Workspace workspaceB;
	private WebSocketStompClient stompClient;

	@BeforeEach
	void setUp() {
		cleanDatabase();
		Instant now = Instant.now();
		userA = userRepository.save(new User("p13_alice", "p13_alice@example.com", "hash", now, now, true));
		userB = userRepository.save(new User("p13_bob", "p13_bob@example.com", "hash", now, now, true));

		workspaceA = workspaceRepository.save(new Workspace(
				"Phase13 Primary Workspace",
				"MongoDB persistence test workspace",
				userA.getId(),
				List.of(
						new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now),
						new WorkspaceMember(userB.getId(), userB.getUsername(), userB.getEmail(), WorkspaceRole.MEMBER, now)),
				now,
				now));

		workspaceB = workspaceRepository.save(new Workspace(
				"Phase13 Isolated Workspace",
				"Workspace B isolation boundary",
				userA.getId(),
				List.of(new WorkspaceMember(userA.getId(), userA.getUsername(), userA.getEmail(), WorkspaceRole.OWNER, now)),
				now,
				now));

		stompClient = new WebSocketStompClient(new StandardWebSocketClient());
		stompClient.setMessageConverter(new JacksonJsonMessageConverter());
	}

	@AfterEach
	void tearDown() {
		if (stompClient != null) {
			stompClient.stop();
		}
		cleanDatabase();
	}

	private void cleanDatabase() {
		collaborationManager.evictWorkspaceSessions(workspaceA != null ? workspaceA.getId() : "");
		collaborationManager.evictWorkspaceSessions(workspaceB != null ? workspaceB.getId() : "");
		rgaOperationRepository.deleteAll();
		rgaSnapshotRepository.deleteAll();
		rgaDocumentRepository.deleteAll();
		workspaceFileRepository.deleteAll();
		workspaceRepository.deleteAll();
		userRepository.deleteAll();
	}

	@Test
	void mongodbConnectionAndRgaIndexesAreInitialized() {
		assertThat(mongoTemplate.getDb().getName()).isEqualTo("sync_engine_test");

		List<String> opIndexes = mongoTemplate.indexOps(RgaOperationEntity.class).getIndexInfo().stream()
				.map(IndexInfo::getName)
				.toList();
		List<String> snapIndexes = mongoTemplate.indexOps(RgaSnapshotEntity.class).getIndexInfo().stream()
				.map(IndexInfo::getName)
				.toList();
		List<String> docIndexes = mongoTemplate.indexOps(RgaDocumentEntity.class).getIndexInfo().stream()
				.map(IndexInfo::getName)
				.toList();

		assertThat(docIndexes).contains("uniq_rga_doc_ws_file", "idx_rga_doc_ws");
		assertThat(snapIndexes).contains("uniq_rga_snap_doc_ver", "idx_rga_snap_doc_seq");
		assertThat(opIndexes).contains("uniq_rga_op_doc_opid", "uniq_rga_op_doc_seq", "idx_rga_op_ws_file_seq");
	}

	@Test
	void createRetrieveUpdateAndRenamePersistAccuratelyInMongoDB() {
		WorkspaceFileResponse created = workspaceFileService.createFile(
				workspaceA.getId(),
				userA.getId(),
				userA.getUsername(),
				new CreateFileRequest("notes.ts", null, "typescript", "const x = 1;"));

		String docId = RgaPersistenceService.buildDocumentId(workspaceA.getId(), created.id());
		assertThat(rgaDocumentRepository.findById(docId)).isPresent();
		assertThat(rgaSnapshotRepository.findTopByDocumentIdOrderBySnapshotVersionDesc(docId))
				.isPresent();

		WorkspaceFileResponse fetched = workspaceFileService.getFile(workspaceA.getId(), created.id(), userA.getId());
		assertThat(fetched.content()).isEqualTo("const x = 1;");

		WorkspaceFileResponse updated = workspaceFileService.saveFileContent(
				workspaceA.getId(),
				created.id(),
				userA.getId(),
				userA.getUsername(),
				new SaveFileContentRequest("const x = 42;", created.revision()));
		assertThat(updated.revision()).isEqualTo(1L);
		assertThat(workspaceFileService.getFile(workspaceA.getId(), created.id(), userA.getId()).content())
				.isEqualTo("const x = 42;");

		WorkspaceFileResponse renamed = workspaceFileService.renameItem(
				workspaceA.getId(),
				created.id(),
				userA.getId(),
				userA.getUsername(),
				new RenameFileRequest("config.json"));
		assertThat(renamed.name()).isEqualTo("config.json");
		assertThat(rgaDocumentRepository.findById(docId))
				.get()
				.satisfies(meta -> {
					assertThat(meta.getDocumentName()).isEqualTo("config.json");
					assertThat(meta.getLanguage()).isEqualTo("json");
				});
	}

	@Test
	void crdtOperationsPersistAndSurviveFullBackendRestartAndRestRead() throws Exception {
		WorkspaceFileResponse created = workspaceFileService.createFile(
				workspaceA.getId(),
				userA.getId(),
				userA.getUsername(),
				new CreateFileRequest("collab.ts", null, "typescript", "HELLO"));
		String roomId = workspaceA.getId();
		String fileId = created.id();
		String docId = RgaPersistenceService.buildDocumentId(roomId, fileId);

		// Connect Alice & Bob over real STOMP WebSocket
		ClientHarness alice = connectClient(userA, roomId);
		ClientHarness bob = connectClient(userB, roomId);

		CrdtDocumentSession replicaAlice = syncDocument(alice, roomId, fileId);
		CrdtDocumentSession replicaBob = syncDocument(bob, roomId, fileId);
		assertThat(replicaAlice.getVisibleText()).isEqualTo("HELLO");

		// Alice inserts " WORLD", Bob deletes 'H' (testing both inserts + tombstones durability!)
		List<CrdtOperation> aliceOps = replicaAlice.insert(5, " WORLD");
		List<CrdtOperation> bobOps = replicaBob.delete(0, 1);

		sendOperations(alice, roomId, fileId, aliceOps);
		sendOperations(bob, roomId, fileId, bobOps);

		List<WsEnvelope> aliceAcks = collectAcceptedAcks(alice.inbox, aliceOps);
		List<WsEnvelope> bobAcks = collectAcceptedAcks(bob.inbox, bobOps);
		assertThat(aliceAcks).allSatisfy(ack -> {
			assertThat(ack.payload().get("status")).isEqualTo("ACCEPTED_AND_ROUTED");
			assertThat(ack.payload().get("persisted")).isEqualTo(true);
		});
		assertThat(bobAcks).allSatisfy(ack -> {
			assertThat(ack.payload().get("status")).isEqualTo("ACCEPTED_AND_ROUTED");
			assertThat(ack.payload().get("persisted")).isEqualTo(true);
		});

		// Wait briefly for in-flight async fanout to settle, verify DB records exist
		List<RgaOperationEntity> storedOps = rgaOperationRepository.findByDocumentIdOrderBySequenceAsc(docId);
		assertThat(storedOps).hasSize(aliceOps.size() + bobOps.size());
		assertThat(rgaDocumentRepository.findById(docId))
				.get()
				.satisfies(meta -> assertThat(meta.getOpSequenceCounter())
						.isEqualTo(aliceOps.size() + bobOps.size()));

		alice.session.disconnect();
		bob.session.disconnect();

		// Simulate COMPLETE backend server restart by evicting all active JVM sessions and using a brand-new manager
		collaborationManager.evictWorkspaceSessions(roomId);
		assertThat(collaborationManager.getActiveSessionCount()).isZero();

		// REST GET /files/{id} without prior manual save MUST still serve the recovered persisted CRDT text!
		WorkspaceFileResponse restAfterRestart =
				workspaceFileService.getFile(roomId, fileId, userA.getId());
		assertThat(restAfterRestart.content()).isEqualTo("ELLO WORLD");

		// Client reconnects over WebSocket to clean server memory -> recovers exact RGA document + tombstones
		ClientHarness reconnectedAlice = connectClient(userA, roomId);
		CrdtDocumentSession recoveredSession = syncDocument(reconnectedAlice, roomId, fileId);
		assertThat(recoveredSession.getVisibleText()).isEqualTo("ELLO WORLD");
		// Verify tombstones preserved (initial 'HELLO' (5) + ' WORLD' (6) = 11 elements total, 10 visible)
		assertThat(recoveredSession.getTotalElementCount()).isEqualTo(11);
		assertThat(recoveredSession.getVisibleLength()).isEqualTo(10);

		reconnectedAlice.session.disconnect();
	}

	@Test
	void snapshotCompactionTriggersAtThresholdAndRestoresWithDeltaTail() {
		Instant now = Instant.now();
		WorkspaceFile file = workspaceFileRepository.save(new WorkspaceFile(
				workspaceA.getId(), "compact.txt", "/compact.txt", null, WorkspaceFileType.FILE,
				"plaintext", "", 0L, userA.getId(), userA.getId(), now, now));
		String docId = RgaPersistenceService.buildDocumentId(workspaceA.getId(), file.getId());

		// Threshold = 5 for fast, deterministic compaction verification against real MongoTemplate
		RgaPersistenceService compactingService = new RgaPersistenceService(
				rgaDocumentRepository,
				rgaSnapshotRepository,
				rgaOperationRepository,
				mongoTemplate,
				documentSerializer,
				dateTimeUtil,
				5);

		CrdtDocumentSession driver = CrdtDocumentSession.create(file.getId(), "driver-1");
		List<CrdtOperation> allOps = driver.insert(0, "ABCDEFGH"); // 8 ops (> threshold 5)

		for (int i = 0; i < 8; i++) {
			CrdtOperation op = allOps.get(i);
			// Apply progressively so captureSnapshot sees exact cumulative state
			CrdtDocumentSession cumulative = CrdtDocumentSession.create(file.getId(), "driver-1");
			cumulative.applyOperations(allOps.subList(0, i + 1));

			PersistenceOutcome outcome = compactingService.persistAcceptedOperations(
					workspaceA.getId(),
					file.getId(),
					List.of(op),
					() -> new SnapshotCapture(
							documentSerializer.exportJson(cumulative),
							cumulative.getTotalElementCount(),
							cumulative.getVisibleLength()),
					userA.getId(),
					"conn-compact");
			assertThat(outcome.durable()).isTrue();
		}

		// Snapshot compaction must have fired at seq 5, leaving tail ops 6, 7, 8 uncompacted!
		RgaSnapshotEntity latestSnap = rgaSnapshotRepository
				.findTopByDocumentIdOrderBySnapshotVersionDesc(docId)
				.orElseThrow();
		assertThat(latestSnap.getSnapshotVersion()).isGreaterThanOrEqualTo(1L);
		assertThat(latestSnap.getBaseSequence()).isEqualTo(5L);

		List<RgaOperationEntity> remainingTailOps =
				rgaOperationRepository.findByDocumentIdOrderBySequenceAsc(docId);
		assertThat(remainingTailOps)
				.extracting(RgaOperationEntity::getSequence)
				.containsExactly(6L, 7L, 8L);

		RecoveredDocumentState recovered = compactingService.recoverDocumentSession(file);
		assertThat(recovered.crdtSession().getVisibleText()).isEqualTo("ABCDEFGH");
		assertThat(recovered.serverSequence()).isEqualTo(8L);
	}

	@Test
	void duplicateOperationAndConcurrentMultiReplicaEditsPersistDeterministically() throws Exception {
		Instant now = Instant.now();
		WorkspaceFile file = workspaceFileRepository.save(new WorkspaceFile(
				workspaceA.getId(), "concurrent.ts", "/concurrent.ts", null, WorkspaceFileType.FILE,
				"typescript", "", 0L, userA.getId(), userA.getId(), now, now));
		String docId = RgaPersistenceService.buildDocumentId(workspaceA.getId(), file.getId());

		// Duplicate op persistence idempotency directly against real MongoDB unique index
		CrdtDocumentSession s1 = CrdtDocumentSession.create(file.getId(), "rep-1");
		CrdtDocumentSession s2 = CrdtDocumentSession.create(file.getId(), "rep-2");
		List<CrdtOperation> ops1 = s1.insert(0, "12345");
		List<CrdtOperation> ops2 = s2.insert(0, "ABCDE");

		PersistenceOutcome first = rgaPersistenceService.persistAcceptedOperations(
				workspaceA.getId(), file.getId(), List.of(ops1.get(0)), null, userA.getId(), "rep-1");
		PersistenceOutcome duplicate = rgaPersistenceService.persistAcceptedOperations(
				workspaceA.getId(), file.getId(), List.of(ops1.get(0)), null, userA.getId(), "rep-1");

		assertThat(first.newlyPersistedCount()).isEqualTo(1);
		assertThat(duplicate.newlyPersistedCount()).isZero();
		assertThat(duplicate.duplicateCount()).isEqualTo(1);

		// Concurrent multi-thread writes across remaining ops1 + ops2
		ExecutorService pool = Executors.newFixedThreadPool(2);
		CountDownLatch startGate = new CountDownLatch(1);

		Future<PersistenceOutcome> f1 = pool.submit(() -> {
			startGate.await(5, TimeUnit.SECONDS);
			return rgaPersistenceService.persistAcceptedOperations(
					workspaceA.getId(), file.getId(), ops1, null, userA.getId(), "rep-1");
		});
		Future<PersistenceOutcome> f2 = pool.submit(() -> {
			startGate.await(5, TimeUnit.SECONDS);
			return rgaPersistenceService.persistAcceptedOperations(
					workspaceA.getId(), file.getId(), ops2, null, userB.getId(), "rep-2");
		});
		startGate.countDown();

		assertThat(f1.get(10, TimeUnit.SECONDS).durable()).isTrue();
		assertThat(f2.get(10, TimeUnit.SECONDS).durable()).isTrue();
		pool.shutdown();

		List<RgaOperationEntity> totalStored = rgaOperationRepository.findByDocumentIdOrderBySequenceAsc(docId);
		assertThat(totalStored).hasSize(10); // Exact 5 + 5, zero duplicates despite race + repeat

		// Recover into fresh RGA session and verify convergence matches in-memory merge
		RecoveredDocumentState recovered = rgaPersistenceService.recoverDocumentSession(file);
		CrdtDocumentSession expectedMerged = CrdtDocumentSession.create(file.getId(), "verify");
		expectedMerged.applyOperations(ops1);
		expectedMerged.applyOperations(ops2);
		assertThat(recovered.crdtSession().getVisibleText()).isEqualTo(expectedMerged.getVisibleText());
	}

	@Test
	void multiInstanceRedisDeliveryAndWorkspaceDeletionAreIsolatedAndComplete() {
		WorkspaceFileResponse fileInA = workspaceFileService.createFile(
				workspaceA.getId(), userA.getId(), userA.getUsername(),
				new CreateFileRequest("a.ts", null, "typescript", "INIT"));
		WorkspaceFileResponse fileInB = workspaceFileService.createFile(
				workspaceB.getId(), userA.getId(), userA.getUsername(),
				new CreateFileRequest("b.ts", null, "typescript", "ISOLATED_B"));

		// Simulate Instance 2 (independent DocumentCollaborationManager with its own empty memory)
		RoomManager mockRoomMgr = mock(RoomManager.class);
		when(mockRoomMgr.isConnectionInRoom("inst2-conn", workspaceA.getId())).thenReturn(true);
		when(mockRoomMgr.isConnectionInRoom("inst1-conn", workspaceA.getId())).thenReturn(true);

		DocumentCollaborationManager instance2Manager =
				new DocumentCollaborationManager(mockRoomMgr, workspaceFileRepository, documentSerializer);
		ObjectProvider<RgaPersistenceService> rgaProvider = providerOf(rgaPersistenceService);
		ObjectProvider<ObjectMapper> mapperProvider = providerOf(objectMapper);
		instance2Manager.setPersistenceServiceProvider(rgaProvider);
		instance2Manager.setObjectMapperProvider(mapperProvider);

		// Instance 1 opens doc A and receives op
		SyncSnapshotData inst2Snap = instance2Manager.subscribeAndSync(
				"inst2-conn", userB.getId(), workspaceA.getId(), fileInA.id(), "inst2-conn");
		assertThat(documentSerializer.importJson(inst2Snap.snapshotJson()).getVisibleText()).isEqualTo("INIT");

		// Persist edit from Instance 1 side -> then deliver DistributedEventEnvelope to Instance 2
		CrdtDocumentSession inst1Replica = CrdtDocumentSession.create(fileInA.id(), "inst1-conn");
		WorkspaceFile rawFileA = workspaceFileRepository.findById(fileInA.id()).orElseThrow();
		// Align replica to initial "INIT"
		CrdtDocumentSession serverInit = documentSerializer.importJson(inst2Snap.snapshotJson());
		for (CrdtElement el : serverInit.getDocumentState()) {
			inst1Replica.applyOperation(CrdtOperation.insert(
					el.id().toString(), fileInA.id(), el.id(), el.predecessorId(), el.value()));
		}
		inst1Replica.replicaManager().markApplied("floor", new ElementId(10, "floor"));
		List<CrdtOperation> inst1Edits = inst1Replica.insert(4, "_R1");

		PersistenceOutcome persisted = rgaPersistenceService.persistAcceptedOperations(
				workspaceA.getId(), fileInA.id(), inst1Edits, null, userA.getId(), "inst1-conn");
		assertThat(persisted.durable()).isTrue();

		for (CrdtOperation op : inst1Edits) {
			instance2Manager.handleDistributedOperation(new DistributedEventEnvelope(
					UUID.randomUUID().toString(),
					DistributedEventType.CRDT_OPERATION,
					1,
					"instance-1",
					workspaceA.getId(),
					workspaceA.getId(),
					fileInA.id(),
					userA.getId(),
					"inst1-conn",
					Instant.now(),
					Map.of("operation", op)));
		}

		// Instance 2 converged AND DB recovered state equals "INIT_R1" with no duplicated op rows
		assertThat(instance2Manager.getAuthoritativeVisibleText(workspaceA.getId(), fileInA.id()))
				.contains("INIT_R1");
		String docIdA = RgaPersistenceService.buildDocumentId(workspaceA.getId(), fileInA.id());
		assertThat(rgaOperationRepository.findByDocumentIdOrderBySequenceAsc(docIdA))
				.hasSize(inst1Edits.size());

		// Workspace A deletion cleans rga_* of Workspace A ONLY, preserving Workspace B completely
		workspaceService.deleteWorkspace(workspaceA.getId(), userA.getId());
		assertThat(rgaDocumentRepository.findById(docIdA)).isEmpty();
		assertThat(rgaOperationRepository.findByDocumentIdOrderBySequenceAsc(docIdA)).isEmpty();
		assertThat(rgaSnapshotRepository.findTopByDocumentIdOrderBySnapshotVersionDesc(docIdA)).isEmpty();

		String docIdB = RgaPersistenceService.buildDocumentId(workspaceB.getId(), fileInB.id());
		assertThat(rgaDocumentRepository.findById(docIdB)).isPresent();
		assertThat(workspaceFileService.getFile(workspaceB.getId(), fileInB.id(), userA.getId()).content())
				.isEqualTo("ISOLATED_B");
	}

	@Test
	void mongodbFailureOnWriteEmitsPersistenceFailedAckInsteadOfClaimingSaved() {
		WorkspaceFileResponse created = workspaceFileService.createFile(
				workspaceA.getId(), userA.getId(), userA.getUsername(),
				new CreateFileRequest("fail.ts", null, "typescript", ""));

		RoomManager mockRoomMgr = mock(RoomManager.class);
		when(mockRoomMgr.isConnectionInRoom("conn-f", workspaceA.getId())).thenReturn(true);

		RgaPersistenceService failingPersistence = mock(RgaPersistenceService.class);
		when(failingPersistence.recoverDocumentSession(any(WorkspaceFile.class)))
				.thenAnswer(inv -> rgaPersistenceService.recoverDocumentSession(inv.getArgument(0)));
		when(failingPersistence.persistAcceptedOperations(any(), any(), any(), any(), any(), any()))
				.thenReturn(PersistenceOutcome.failed(
						new DataAccessResourceFailureException("Simulated MongoDB outage").getMessage()));

		DocumentCollaborationManager localMgr =
				new DocumentCollaborationManager(mockRoomMgr, workspaceFileRepository, documentSerializer);
		localMgr.setPersistenceServiceProvider(providerOf(failingPersistence));
		localMgr.subscribeAndSync("conn-f", userA.getId(), workspaceA.getId(), created.id(), "conn-f");

		WebSocketMessageSender mockSender = mock(WebSocketMessageSender.class);
		when(mockSender.createEnvelope(any(), any(), any(), any())).thenAnswer(inv -> WsEnvelope.of(
				UUID.randomUUID().toString(),
				inv.getArgument(0),
				inv.getArgument(1),
				inv.getArgument(2),
				Instant.now(),
				objectMapper.convertValue(inv.getArgument(3), Map.class)));

		DocumentCollaborationHandler handler =
				new DocumentCollaborationHandler(localMgr, mockSender, objectMapper);

		CrdtDocumentSession clientSide = CrdtDocumentSession.create(created.id(), "conn-f");
		CrdtOperation op = clientSide.insert(0, "Z").get(0);
		WebSocketConnectionMetadata meta = new WebSocketConnectionMetadata(
				"conn-f", userA.getId(), userA.getEmail(), userA.getUsername(),
				Instant.now(), 64);

		WsEnvelope inbound = WsEnvelope.of(
				"msg-fail-1",
				WsMessageType.DOCUMENT_OPERATION,
				workspaceA.getId(),
				null,
				Instant.now(),
				Map.of(
						"documentId", created.id(),
						"operationId", op.operationId(),
						"operationType", op.type().name(),
						"operation", op));

		handler.handle(meta, inbound);

		ArgumentCaptor<WsEnvelope> captor = ArgumentCaptor.forClass(WsEnvelope.class);
		org.mockito.Mockito.verify(mockSender).sendToConnection(org.mockito.Mockito.eq(meta), captor.capture());

		WsEnvelope sentAck = captor.getValue();
		assertThat(sentAck.type()).isEqualTo(WsMessageType.DOCUMENT_OPERATION_ACK);
		assertThat(sentAck.payload().get("status")).isEqualTo("PERSISTENCE_FAILED");
		assertThat(sentAck.payload().get("persisted")).isEqualTo(false);
		assertThat(String.valueOf(sentAck.payload().get("note"))).contains("Simulated MongoDB outage");
	}

	private static <T> ObjectProvider<T> providerOf(T instance) {
		@SuppressWarnings("unchecked")
		ObjectProvider<T> provider = mock(ObjectProvider.class);
		when(provider.getIfAvailable()).thenReturn(instance);
		return provider;
	}

	private ClientHarness connectClient(User user, String roomId) throws Exception {
		String jwt = jwtService.generateAccessToken(user);
		BlockingQueue<WsEnvelope> inbox = new LinkedBlockingQueue<>();
		StompHeaders connectHeaders = new StompHeaders();
		connectHeaders.add("Authorization", "Bearer " + jwt);

		String url = "ws://localhost:" + port + "/ws";
		StompSession session = stompClient
				.connectAsync(url, new WebSocketHttpHeaders(), connectHeaders, new StompSessionHandlerAdapter() {})
				.get(5, TimeUnit.SECONDS);

		session.subscribe("/user/queue/ws", new StompFrameHandler() {
			@Override
			public Type getPayloadType(StompHeaders headers) {
				return WsEnvelope.class;
			}

			@Override
			public void handleFrame(StompHeaders headers, Object payload) {
				if (payload instanceof WsEnvelope env) {
					inbox.offer(env);
				} else if (payload != null) {
					inbox.offer(objectMapper.convertValue(payload, WsEnvelope.class));
				}
			}
		});

		session.send("/app/ws", WsEnvelope.of(
				"conn-" + user.getUsername() + "-" + System.nanoTime(),
				WsMessageType.CONNECTED, null, null, Instant.now(), Map.of()));
		WsEnvelope ack = awaitType(inbox, WsMessageType.CONNECTION_ACK);
		String connId = String.valueOf(ack.payload().get("connectionId"));

		session.send("/app/ws", WsEnvelope.of(
				"join-" + user.getUsername(),
				WsMessageType.JOIN_ROOM, roomId, null, Instant.now(), Map.of("roomId", roomId)));
		awaitType(inbox, WsMessageType.ROOM_JOINED);

		return new ClientHarness(session, inbox, connId);
	}

	private CrdtDocumentSession syncDocument(ClientHarness client, String roomId, String fileId) throws Exception {
		client.session.send("/app/ws", WsEnvelope.of(
				"sync-" + client.connectionId + "-" + fileId,
				WsMessageType.DOCUMENT_SYNC_REQUEST,
				roomId,
				null,
				Instant.now(),
				Map.of("documentId", fileId, "replicaId", client.connectionId, "versionVector", Map.of())));

		WsEnvelope syncResp = awaitType(client.inbox, WsMessageType.DOCUMENT_SYNC_RESPONSE);
		assertThat(syncResp.payload().get("accepted")).isEqualTo(true);
		String snapshotJson = String.valueOf(syncResp.payload().get("snapshotJson"));
		String boundReplicaId = String.valueOf(syncResp.payload().get("replicaId"));

		CrdtDocumentSession imported = documentSerializer.importJson(snapshotJson);
		long maxCounter = Math.max(
				imported.getReplicaState().localCounter(),
				imported.getDocumentState().stream().mapToLong(el -> el.id().getCounter()).max().orElse(0L));

		CrdtDocumentSession clientSession = CrdtDocumentSession.create(fileId, boundReplicaId);
		List<CrdtOperation> bootstrapInserts = new ArrayList<>();
		List<CrdtOperation> bootstrapDeletes = new ArrayList<>();
		for (CrdtElement el : imported.getDocumentState()) {
			bootstrapInserts.add(CrdtOperation.insert(
					el.id().toString(), fileId, el.id(), el.predecessorId(), el.value()));
			if (el.deleted()) {
				bootstrapDeletes.add(CrdtOperation.delete(
						"boot-del-" + el.id(), fileId, el.id(), el.id()));
			}
		}
		clientSession.applyOperations(bootstrapInserts);
		clientSession.applyOperations(bootstrapDeletes);
		if (maxCounter > clientSession.replicaManager().getLocalCounter()) {
			clientSession.replicaManager().markApplied("sync-floor-" + maxCounter,
					new ElementId(maxCounter, "server-floor"));
		}
		return clientSession;
	}

	private void sendOperations(ClientHarness client, String roomId, String fileId, List<CrdtOperation> ops) {
		for (CrdtOperation op : ops) {
			client.session.send("/app/ws", WsEnvelope.of(
					"opmsg-" + UUID.randomUUID(),
					WsMessageType.DOCUMENT_OPERATION,
					roomId,
					null,
					Instant.now(),
					Map.of(
							"documentId", fileId,
							"operationId", op.operationId(),
							"operationType", op.type().name(),
							"operation", op)));
		}
	}

	private List<WsEnvelope> collectAcceptedAcks(
			BlockingQueue<WsEnvelope> inbox,
			List<CrdtOperation> expectedOps) throws Exception {
		java.util.Map<String, WsEnvelope> acceptedByOpId = new java.util.LinkedHashMap<>();
		long deadline = System.currentTimeMillis() + 10_000;
		while (acceptedByOpId.size() < expectedOps.size() && System.currentTimeMillis() < deadline) {
			WsEnvelope env = inbox.poll(250, TimeUnit.MILLISECONDS);
			if (env != null && env.type() == WsMessageType.DOCUMENT_OPERATION_ACK) {
				String status = String.valueOf(env.payload().get("status"));
				String opId = String.valueOf(env.payload().get("operationId"));
				if (!"PENDING_DEPENDENCY".equals(status)) {
					acceptedByOpId.put(opId, env);
				}
			}
		}
		assertThat(acceptedByOpId).hasSize(expectedOps.size());
		return new ArrayList<>(acceptedByOpId.values());
	}

	private WsEnvelope awaitType(BlockingQueue<WsEnvelope> inbox, WsMessageType expected) throws Exception {
		long deadline = System.currentTimeMillis() + 8_000;
		while (System.currentTimeMillis() < deadline) {
			WsEnvelope env = inbox.poll(250, TimeUnit.MILLISECONDS);
			if (env != null && env.type() == expected) {
				return env;
			}
		}
		throw new AssertionError("Timed out awaiting WebSocket frame of type " + expected);
	}

	private record ClientHarness(StompSession session, BlockingQueue<WsEnvelope> inbox, String connectionId) {
	}
}
