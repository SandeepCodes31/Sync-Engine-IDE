package com.syncengine.presence.manager;

import java.util.List;

/**
 * Assigns a stable, accessible collaborator highlight color deterministically from {@code userId}.
 */
public final class PresenceColorAssigner {

	private static final List<String> PALETTE = List.of(
			"#38BDF8", // Sky
			"#34D399", // Emerald
			"#FBBF24", // Amber
			"#A78BFA", // Violet
			"#FB7185", // Rose
			"#2DD4BF", // Teal
			"#FB923C", // Orange
			"#818CF8"  // Indigo
	);

	private PresenceColorAssigner() {
	}

	public static String colorForUserId(String userId) {
		if (userId == null || userId.isBlank()) {
			return PALETTE.get(0);
		}
		long hash = 2166136261L;
		for (int i = 0; i < userId.length(); i++) {
			hash ^= userId.charAt(i);
			hash *= 16777619L;
			hash &= 0xFFFFFFFFL;
		}
		int idx = (int) (hash % PALETTE.size());
		return PALETTE.get(idx);
	}
}
