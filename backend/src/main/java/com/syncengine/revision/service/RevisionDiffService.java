package com.syncengine.revision.service;

import com.syncengine.revision.dto.RevisionDiffLineResponse;
import com.syncengine.revision.dto.RevisionDiffLineResponse.DiffChangeType;
import com.syncengine.revision.dto.RevisionDiffResponse;
import com.syncengine.revision.dto.RevisionSummaryResponse;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Deterministic line-level diff calculator classifying unchanged, added, deleted, and
 * modified lines safely without mutating stored revisions or overflowing memory on large files.
 */
@Service
public class RevisionDiffService {

	private static final long MAX_DP_CELLS = 2_500_000L;

	public RevisionDiffResponse compare(
			RevisionSummaryResponse baseSummary,
			String baseContent,
			RevisionSummaryResponse targetSummary,
			String targetContent) {
		String normalizedBase = normalizeLineEndings(baseContent);
		String normalizedTarget = normalizeLineEndings(targetContent);

		if (normalizedBase.equals(normalizedTarget)) {
			List<String> lines = splitLines(normalizedBase);
			List<RevisionDiffLineResponse> unchanged = new ArrayList<>(lines.size());
			for (int i = 0; i < lines.size(); i++) {
				unchanged.add(new RevisionDiffLineResponse(
						DiffChangeType.UNCHANGED, i + 1, i + 1, lines.get(i), lines.get(i)));
			}
			return new RevisionDiffResponse(
					baseSummary,
					targetSummary,
					true,
					0,
					0,
					0,
					lines.size(),
					List.copyOf(unchanged));
		}

		List<String> baseLines = splitLines(normalizedBase);
		List<String> targetLines = splitLines(normalizedTarget);

		int prefix = 0;
		int maxPrefix = Math.min(baseLines.size(), targetLines.size());
		while (prefix < maxPrefix && baseLines.get(prefix).equals(targetLines.get(prefix))) {
			prefix++;
		}

		int suffix = 0;
		int remainingBase = baseLines.size() - prefix;
		int remainingTarget = targetLines.size() - prefix;
		int maxSuffix = Math.min(remainingBase, remainingTarget);
		while (suffix < maxSuffix
				&& baseLines.get(baseLines.size() - 1 - suffix)
						.equals(targetLines.get(targetLines.size() - 1 - suffix))) {
			suffix++;
		}

		List<RevisionDiffLineResponse> result = new ArrayList<>();
		for (int i = 0; i < prefix; i++) {
			result.add(new RevisionDiffLineResponse(
					DiffChangeType.UNCHANGED, i + 1, i + 1, baseLines.get(i), targetLines.get(i)));
		}

		List<String> midBase = baseLines.subList(prefix, baseLines.size() - suffix);
		List<String> midTarget = targetLines.subList(prefix, targetLines.size() - suffix);
		List<RawDiffStep> middleSteps = computeMiddleSteps(midBase, midTarget, prefix);
		result.addAll(pairDeleteAndInsertAsModified(middleSteps));

		int suffixBaseStart = baseLines.size() - suffix;
		int suffixTargetStart = targetLines.size() - suffix;
		for (int i = 0; i < suffix; i++) {
			int bNum = suffixBaseStart + i + 1;
			int tNum = suffixTargetStart + i + 1;
			String line = baseLines.get(suffixBaseStart + i);
			result.add(new RevisionDiffLineResponse(
					DiffChangeType.UNCHANGED, bNum, tNum, line, line));
		}

		int added = 0;
		int deleted = 0;
		int modified = 0;
		int unchanged = 0;
		for (RevisionDiffLineResponse line : result) {
			switch (line.type()) {
				case ADDED -> added++;
				case DELETED -> deleted++;
				case MODIFIED -> modified++;
				case UNCHANGED -> unchanged++;
			}
		}

		return new RevisionDiffResponse(
				baseSummary,
				targetSummary,
				added == 0 && deleted == 0 && modified == 0,
				added,
				deleted,
				modified,
				unchanged,
				List.copyOf(result));
	}

	private List<RawDiffStep> computeMiddleSteps(List<String> base, List<String> target, int offset) {
		int m = base.size();
		int n = target.size();
		List<RawDiffStep> steps = new ArrayList<>();

		if ((long) m * n > MAX_DP_CELLS) {
			for (int i = 0; i < m; i++) {
				steps.add(new RawDiffStep(DiffChangeType.DELETED, offset + i + 1, null, base.get(i), null));
			}
			for (int j = 0; j < n; j++) {
				steps.add(new RawDiffStep(DiffChangeType.ADDED, null, offset + j + 1, null, target.get(j)));
			}
			return steps;
		}

		int[][] lcs = new int[m + 1][n + 1];
		for (int i = m - 1; i >= 0; i--) {
			for (int j = n - 1; j >= 0; j--) {
				if (base.get(i).equals(target.get(j))) {
					lcs[i][j] = lcs[i + 1][j + 1] + 1;
				} else {
					lcs[i][j] = Math.max(lcs[i + 1][j], lcs[i][j + 1]);
				}
			}
		}

		int i = 0;
		int j = 0;
		while (i < m && j < n) {
			if (base.get(i).equals(target.get(j))) {
				steps.add(new RawDiffStep(
						DiffChangeType.UNCHANGED,
						offset + i + 1,
						offset + j + 1,
						base.get(i),
						target.get(j)));
				i++;
				j++;
			} else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
				steps.add(new RawDiffStep(
						DiffChangeType.DELETED, offset + i + 1, null, base.get(i), null));
				i++;
			} else {
				steps.add(new RawDiffStep(
						DiffChangeType.ADDED, null, offset + j + 1, null, target.get(j)));
				j++;
			}
		}
		while (i < m) {
			steps.add(new RawDiffStep(DiffChangeType.DELETED, offset + i + 1, null, base.get(i), null));
			i++;
		}
		while (j < n) {
			steps.add(new RawDiffStep(DiffChangeType.ADDED, null, offset + j + 1, null, target.get(j)));
			j++;
		}
		return steps;
	}

	private List<RevisionDiffLineResponse> pairDeleteAndInsertAsModified(List<RawDiffStep> steps) {
		List<RevisionDiffLineResponse> aligned = new ArrayList<>(steps.size());
		int idx = 0;
		while (idx < steps.size()) {
			RawDiffStep step = steps.get(idx);
			if (step.type() == DiffChangeType.UNCHANGED) {
				aligned.add(new RevisionDiffLineResponse(
						DiffChangeType.UNCHANGED,
						step.baseLineNum(),
						step.targetLineNum(),
						step.baseText(),
						step.targetText()));
				idx++;
				continue;
			}

			List<RawDiffStep> deletes = new ArrayList<>();
			List<RawDiffStep> inserts = new ArrayList<>();
			while (idx < steps.size() && steps.get(idx).type() != DiffChangeType.UNCHANGED) {
				RawDiffStep runStep = steps.get(idx);
				if (runStep.type() == DiffChangeType.DELETED) {
					deletes.add(runStep);
				} else {
					inserts.add(runStep);
				}
				idx++;
			}

			int paired = Math.min(deletes.size(), inserts.size());
			for (int k = 0; k < paired; k++) {
				RawDiffStep del = deletes.get(k);
				RawDiffStep ins = inserts.get(k);
				aligned.add(new RevisionDiffLineResponse(
						DiffChangeType.MODIFIED,
						del.baseLineNum(),
						ins.targetLineNum(),
						del.baseText(),
						ins.targetText()));
			}
			for (int k = paired; k < deletes.size(); k++) {
				RawDiffStep del = deletes.get(k);
				aligned.add(new RevisionDiffLineResponse(
						DiffChangeType.DELETED,
						del.baseLineNum(),
						null,
						del.baseText(),
						null));
			}
			for (int k = paired; k < inserts.size(); k++) {
				RawDiffStep ins = inserts.get(k);
				aligned.add(new RevisionDiffLineResponse(
						DiffChangeType.ADDED,
						null,
						ins.targetLineNum(),
						null,
						ins.targetText()));
			}
		}
		return aligned;
	}

	private static String normalizeLineEndings(String text) {
		if (text == null) {
			return "";
		}
		return text.replace("\r\n", "\n");
	}

	private static List<String> splitLines(String text) {
		if (text.isEmpty()) {
			return List.of();
		}
		String[] parts = text.split("\n", -1);
		return List.of(parts);
	}

	private record RawDiffStep(
			DiffChangeType type,
			Integer baseLineNum,
			Integer targetLineNum,
			String baseText,
			String targetText) {
	}
}
