package com.syncengine.crdt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.syncengine.crdt.model.CrdtElement;
import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.model.ElementId;
import com.syncengine.crdt.model.OperationApplyResult;
import com.syncengine.crdt.model.OperationStatus;
import com.syncengine.crdt.serializer.DocumentSerializer;
import com.syncengine.crdt.service.CrdtDocumentSession;
import com.syncengine.crdt.service.CustomCrdtEngineService;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@ActiveProfiles("test")
class CustomRgaCrdtEngineTest {

	@Autowired
	private CustomCrdtEngineService springEngineService;

	@Autowired
	private ObjectMapper objectMapper;

	@Test
	void springContextAutowiresCustomCrdtEngineAndIsolatesDocuments() {
		String docA = "doc-spring-a";
		String docB = "doc-spring-b";
		springEngineService.removeDocument(docA);
		springEngineService.removeDocument(docB);

		springEngineService.createDocument(docA, "replica-1");
		springEngineService.createDocument(docB, "replica-1");

		springEngineService.insert(docA, 0, "hello");
		springEngineService.insert(docB, 0, "world");

		assertThat(springEngineService.getVisibleText(docA)).isEqualTo("hello");
		assertThat(springEngineService.getVisibleText(docB)).isEqualTo("world");
		String exported = springEngineService.exportDocument(docA);
		assertThat(exported).contains("\"documentId\":\"doc-spring-a\"");
		assertThat(exported).contains("\"value\":\"h\"");
	}

	@Test
	void singleReplicaSupportsStartMiddleEndDeletesUnicodeAndNewlines() {
		CrdtDocumentSession session = CrdtDocumentSession.create("doc-1", "replica-a");

		session.insert(0, "world");
		session.insert(0, "Hello, ");
		session.insert(session.getVisibleLength(), "!\nLine2\t😀");
		assertThat(session.getVisibleText()).isEqualTo("Hello, world!\nLine2\t😀");

		// Delete "world" -> "Hello, !\nLine2\t😀"
		session.delete(7, 5);
		assertThat(session.getVisibleText()).isEqualTo("Hello, !\nLine2\t😀");

		// Insert at middle after comma + space
		session.insert(7, "CRDT");
		assertThat(session.getVisibleText()).isEqualTo("Hello, CRDT!\nLine2\t😀");

		// Tombstones preserved in full state
		assertThat(session.getTotalElementCount())
				.isEqualTo(session.getVisibleLength() + 5);
		assertThat(session.getDocumentState().stream().filter(CrdtElement::deleted).count())
				.isEqualTo(5);

		// Delete everything including surrogate emoji units
		session.delete(0, session.getVisibleLength());
		assertThat(session.getVisibleText()).isEmpty();
		assertThat(session.getVisibleLength()).isZero();
	}

	@Test
	void concurrentTwoReplicasAtSamePositionConvergeWithoutInterleaving() {
		CrdtDocumentSession rA = CrdtDocumentSession.create("doc-sync", "replica-a");
		CrdtDocumentSession rB = CrdtDocumentSession.create("doc-sync", "replica-b");

		List<CrdtOperation> initOps = rA.insert(0, "const x = ;");
		rB.applyOperations(initOps);
		assertThat(rB.getVisibleText()).isEqualTo("const x = ;");

		// Both replicas concurrently insert between '=' + space (index 10) and ';'
		List<CrdtOperation> opsA = rA.insert(10, "42");
		List<CrdtOperation> opsB = rB.insert(10, "99");

		rA.applyOperations(opsB);
		rB.applyOperations(opsA);

		assertThat(rA.getVisibleText()).isEqualTo(rB.getVisibleText());
		// Higher replicaId ("replica-b" > "replica-a") wins left placement deterministically without interleaving
		assertThat(rA.getVisibleText()).isEqualTo("const x = 9942;");
		assertThat(rA.getDocumentState()).isEqualTo(rB.getDocumentState());
	}

	@Test
	void concurrentThreeReplicasAtStartMiddleAndEndConvergeRegardlessOfDeliveryOrder() {
		CrdtDocumentSession r1 = CrdtDocumentSession.create("doc-3", "r1");
		CrdtDocumentSession r2 = CrdtDocumentSession.create("doc-3", "r2");
		CrdtDocumentSession r3 = CrdtDocumentSession.create("doc-3", "r3");

		List<CrdtOperation> base = r1.insert(0, "middle");
		r2.applyOperations(base);
		r3.applyOperations(base);

		List<CrdtOperation> ops1 = new ArrayList<>();
		ops1.addAll(r1.insert(0, "[HEAD-1] "));
		ops1.addAll(r1.insert(r1.getVisibleLength(), " [TAIL-1]"));

		List<CrdtOperation> ops2 = new ArrayList<>();
		ops2.addAll(r2.insert(3, "(INS-2)"));
		ops2.addAll(r2.delete(0, 1)); // concurrently delete 'm'

		List<CrdtOperation> ops3 = new ArrayList<>();
		ops3.addAll(r3.insert(0, "[HEAD-3] "));
		ops3.addAll(r3.delete(r3.getVisibleLength() - 1, 1)); // concurrently delete 'e'

		// Cross-deliver in different orders
		r1.applyOperations(ops2);
		r1.applyOperations(ops3);

		r2.applyOperations(ops3);
		r2.applyOperations(ops1);

		r3.applyOperations(ops1);
		r3.applyOperations(ops2);

		assertThat(r1.getVisibleText()).isEqualTo(r2.getVisibleText());
		assertThat(r2.getVisibleText()).isEqualTo(r3.getVisibleText());
		assertThat(r1.getDocumentState()).isEqualTo(r2.getDocumentState());
		assertThat(r2.getDocumentState()).isEqualTo(r3.getDocumentState());
	}

	@Test
	void insertAfterConcurrentlyDeletedTombstoneAnchorsCorrectly() {
		CrdtDocumentSession rA = CrdtDocumentSession.create("doc-tomb", "A");
		CrdtDocumentSession rB = CrdtDocumentSession.create("doc-tomb", "B");

		rB.applyOperations(rA.insert(0, "abcd"));

		// A deletes 'b' (index 1); concurrently B inserts 'X' right after 'b' (index 2)
		List<CrdtOperation> deleteB = rA.delete(1, 1);
		List<CrdtOperation> insertAfterB = rB.insert(2, "X");

		rA.applyOperations(insertAfterB);
		rB.applyOperations(deleteB);

		assertThat(rA.getVisibleText()).isEqualTo("aXcd");
		assertThat(rB.getVisibleText()).isEqualTo("aXcd");
	}

	@Test
	void duplicateOperationsAreIdempotent() {
		CrdtDocumentSession rA = CrdtDocumentSession.create("doc-dup", "A");
		CrdtDocumentSession rB = CrdtDocumentSession.create("doc-dup", "B");

		List<CrdtOperation> ops = new ArrayList<>(rA.insert(0, "abc"));
		ops.addAll(rA.delete(1, 1));

		rB.applyOperations(ops);
		assertThat(rB.getVisibleText()).isEqualTo("ac");

		// Replay all operations twice
		List<OperationApplyResult> duplicates = rB.applyOperations(ops);
		assertThat(duplicates).allMatch(res -> res.status() == OperationStatus.DUPLICATE_IGNORED);
		assertThat(rB.getVisibleText()).isEqualTo("ac");
		assertThat(rB.getTotalElementCount()).isEqualTo(3);
	}

	@Test
	void outOfOrderAndMissingDependenciesBufferAndDrainInCascade() {
		CrdtDocumentSession rA = CrdtDocumentSession.create("doc-ooo", "A");
		CrdtDocumentSession rB = CrdtDocumentSession.create("doc-ooo", "B");

		// Generate sequential chain: 'a' -> 'b' -> 'c', then delete 'b'
		List<CrdtOperation> insertOps = rA.insert(0, "abc");
		List<CrdtOperation> deleteOps = rA.delete(1, 1);
		assertThat(rA.getVisibleText()).isEqualTo("ac");

		// Deliver completely reversed: delete('b'), insert('c'), insert('b') before insert('a')
		OperationApplyResult dRes = rB.applyOperation(deleteOps.get(0));
		OperationApplyResult cRes = rB.applyOperation(insertOps.get(2));
		OperationApplyResult bRes = rB.applyOperation(insertOps.get(1));

		assertThat(dRes.status()).isEqualTo(OperationStatus.PENDING_DEPENDENCY);
		assertThat(cRes.status()).isEqualTo(OperationStatus.PENDING_DEPENDENCY);
		assertThat(bRes.status()).isEqualTo(OperationStatus.PENDING_DEPENDENCY);
		assertThat(rB.getPendingOperations()).hasSize(3);
		assertThat(rB.getVisibleText()).isEmpty();

		// Now deliver root 'a' -> all 3 buffered ops must cascade cleanly!
		OperationApplyResult aRes = rB.applyOperation(insertOps.get(0));
		assertThat(aRes.status()).isEqualTo(OperationStatus.APPLIED);
		assertThat(aRes.cascadedPendingApplied()).isEqualTo(3);
		assertThat(rB.getPendingOperations()).isEmpty();
		assertThat(rB.getVisibleText()).isEqualTo("ac");
	}

	@Test
	void rejectsInvalidOperationsAndMalformedSerialization() {
		CrdtDocumentSession rA = CrdtDocumentSession.create("doc-val", "A");
		CrdtOperation wrongDoc = CrdtOperation.insert(
				"A:1", "other-doc", new ElementId(1, "A"), null, "x");
		OperationApplyResult mismatch = rA.applyOperation(wrongDoc);
		assertThat(mismatch.status()).isEqualTo(OperationStatus.REJECTED);

		List<CrdtOperation> aOps = rA.insert(0, "hello");
		ElementId existingTail = aOps.get(4).elementId(); // counter = 5

		// Causal violation: counter <= predecessor counter
		CrdtOperation badClock = CrdtOperation.insert(
				"B:3", "doc-val", new ElementId(3, "B"), existingTail, "!");
		assertThat(rA.applyOperation(badClock).status()).isEqualTo(OperationStatus.REJECTED);

		DocumentSerializer serializer = new DocumentSerializer(objectMapper);
		assertThatThrownBy(() -> serializer.importJson("{not valid json"))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void exportAndImportPreservesStateAndAllowsContinuedCollaborativeEditing() {
		DocumentSerializer serializer = new DocumentSerializer(objectMapper);
		CustomCrdtEngineService engine = new CustomCrdtEngineService(serializer);
		engine.createDocument("doc-serial", "replica-A");
		engine.insert("doc-serial", 0, "alpha beta");
		engine.delete("doc-serial", 5, 1); // "alphabeta"

		CrdtDocumentSession peerB = CrdtDocumentSession.create("doc-serial", "replica-B");
		peerB.applyOperations(
				engine.getDocumentState("doc-serial").stream()
						.map(el -> CrdtOperation.insert(
								el.id().toString(),
								"doc-serial",
								el.id(),
								el.predecessorId(),
								el.value()))
						.toList());
		// Sync deletes from replica-A as well by exporting JSON and importing into a new engine instance
		String exportedJson = engine.exportDocument("doc-serial");

		CustomCrdtEngineService restoredEngine = new CustomCrdtEngineService(serializer);
		CrdtDocumentSession restored = restoredEngine.importDocument(exportedJson);

		assertThat(restored.getVisibleText()).isEqualTo("alphabeta");
		assertThat(restored.getTotalElementCount()).isEqualTo(10);
		assertThat(restored.getReplicaState().localCounter()).isEqualTo(11L);

		// Continue editing on restored replica and exchange with fresh replica C cloned from pre-edit snapshot
		CrdtDocumentSession replicaC = serializer.importJson(exportedJson);
		// Give replicaC a distinct replica id in real setups; verify restored ops apply cleanly to same history
		List<CrdtOperation> nextOps = restoredEngine.insert("doc-serial", 5, " gamma ");
		assertThat(restoredEngine.getVisibleText("doc-serial")).isEqualTo("alpha gamma beta");

		// Applying nextOps onto replicaC converges identically
		List<OperationApplyResult> results = replicaC.applyOperations(nextOps);
		Collections.reverse(new ArrayList<>(nextOps));
		assertThat(results).allMatch(r -> r.status() == OperationStatus.APPLIED);
		assertThat(replicaC.getVisibleText()).isEqualTo("alpha gamma beta");
	}
}
