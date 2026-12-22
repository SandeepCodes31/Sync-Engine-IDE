package com.syncengine.crdt;

import static org.assertj.core.api.Assertions.assertThat;

import com.syncengine.crdt.model.CrdtOperation;
import com.syncengine.crdt.service.CrdtDocumentSession;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class CrdtConvergencePropertyTest {

	@Test
	void randomizedMultiReplicaConcurrentEditsWithReorderingAndDuplicatesConvergeAcrossAllReplicas() {
		final int rounds = 15;
		for (int seed = 1; seed <= rounds; seed++) {
			runRandomizedRound(seed);
		}
	}

	@Test
	void handlesTwoThousandSequentialAndConcurrentOperationsDeterministically() {
		CrdtDocumentSession rA = CrdtDocumentSession.create("doc-scale", "A");
		CrdtDocumentSession rB = CrdtDocumentSession.create("doc-scale", "B");

		List<CrdtOperation> opsA = new ArrayList<>();
		List<CrdtOperation> opsB = new ArrayList<>();

		for (int i = 0; i < 1000; i++) {
			int idxA = rA.getVisibleLength() / 2;
			opsA.addAll(rA.insert(idxA, String.valueOf((char) ('a' + (i % 26)))));

			int idxB = rB.getVisibleLength() / 2;
			opsB.addAll(rB.insert(idxB, String.valueOf((char) ('A' + (i % 26)))));
		}

		// Delete every 10th char concurrently on A
		for (int i = 0; i < 100; i++) {
			int delIdx = (i * 5) % rA.getVisibleLength();
			opsA.addAll(rA.delete(delIdx, 1));
		}

		rA.applyOperations(opsB);
		rB.applyOperations(opsA);

		assertThat(rA.getVisibleText()).isEqualTo(rB.getVisibleText());
		assertThat(rA.getDocumentState()).isEqualTo(rB.getDocumentState());
		assertThat(rA.getTotalElementCount()).isEqualTo(2000);
		assertThat(rA.getVisibleLength()).isEqualTo(1900);
	}

	private void runRandomizedRound(int seed) {
		Random rng = new Random(seed * 31337L);
		List<CrdtDocumentSession> replicas = List.of(
				CrdtDocumentSession.create("doc-rand-" + seed, "replica-A"),
				CrdtDocumentSession.create("doc-rand-" + seed, "replica-B"),
				CrdtDocumentSession.create("doc-rand-" + seed, "replica-C"));

		List<CrdtOperation> allOps = new ArrayList<>();

		// Simulate 3 concurrent offline bursts + partial sync barriers + another burst
		for (int wave = 0; wave < 3; wave++) {
			List<CrdtOperation> waveOps = new ArrayList<>();
			for (CrdtDocumentSession replica : replicas) {
				int steps = 12;
				for (int s = 0; s < steps; s++) {
					int len = replica.getVisibleLength();
					boolean shouldDelete = len > 0 && rng.nextInt(4) == 0;
					if (shouldDelete) {
						int delStart = rng.nextInt(len);
						int maxDel = Math.min(3, len - delStart);
						int delLen = 1 + rng.nextInt(maxDel);
						waveOps.addAll(replica.delete(delStart, delLen));
					} else {
						int insPos = len == 0 ? 0 : rng.nextInt(len + 1);
						String payload = randomSnippet(rng);
						waveOps.addAll(replica.insert(insPos, payload));
					}
				}
			}
			allOps.addAll(waveOps);

			// Deliver wave operations in distinct shuffled + duplicated orders to each replica
			for (int rIdx = 0; rIdx < replicas.size(); rIdx++) {
				List<CrdtOperation> delivered = new ArrayList<>(waveOps);
				// Inject ~20% duplicate operations
				int dupCount = Math.max(1, delivered.size() / 5);
				for (int d = 0; d < dupCount; d++) {
					delivered.add(delivered.get(rng.nextInt(delivered.size())));
				}
				Collections.shuffle(delivered, new Random(seed * 100L + wave * 10L + rIdx));
				replicas.get(rIdx).applyOperations(delivered);
			}
		}

		// Verify all 3 replicas converged to the exact same text, total length, and structure
		String expectedText = replicas.get(0).getVisibleText();
		for (int rIdx = 1; rIdx < replicas.size(); rIdx++) {
			assertThat(replicas.get(rIdx).getVisibleText())
					.as("Visible text mismatch on seed %d replica %d", seed, rIdx)
					.isEqualTo(expectedText);
			assertThat(replicas.get(rIdx).getDocumentState())
					.as("Element state mismatch on seed %d replica %d", seed, rIdx)
					.isEqualTo(replicas.get(0).getDocumentState());
			assertThat(replicas.get(rIdx).getPendingOperations())
					.as("Pending queue not empty on seed %d replica %d", seed, rIdx)
					.isEmpty();
		}

		// Also replay all ops reversed into a brand-new observer replica D
		CrdtDocumentSession observer = CrdtDocumentSession.create("doc-rand-" + seed, "observer-D");
		List<CrdtOperation> reversed = new ArrayList<>(allOps);
		Collections.reverse(reversed);
		observer.applyOperations(reversed);

		assertThat(observer.getPendingOperations()).isEmpty();
		assertThat(observer.getVisibleText()).isEqualTo(expectedText);
		assertThat(observer.getDocumentState()).isEqualTo(replicas.get(0).getDocumentState());
	}

	private String randomSnippet(Random rng) {
		int len = 1 + rng.nextInt(3);
		String alphabet = "abcdefXYZ01\n ";
		StringBuilder sb = new StringBuilder(len);
		for (int i = 0; i < len; i++) {
			sb.append(alphabet.charAt(rng.nextInt(alphabet.length())));
		}
		return sb.toString();
	}
}
