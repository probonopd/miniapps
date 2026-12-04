/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import java.util.List;

/**
 * How a device comes and goes. A device carried in or out fades: its signal at the start and end of a stay is well
 * below its usual level, as it is still or already far. A device switched on or off (a lamp, a TV, a phone going to
 * sleep) appears and vanishes at full strength. Only stay edges in listened time count (an outage cuts a stay off
 * at full strength too), and only stays of MIN_STAY_S (shorter ones have no "usual level").
 */
public final class Motion {
	/** An edge this much below the stay's median: faded. */
	static final int FADE_DB = 8;
	/** An edge within this of the median: abrupt. */
	static final int ABRUPT_DB = 4;
	static final long MIN_STAY_S = 240;
	/**
	 * A stay must usually be this strong or stronger: the receiver hears nothing below about -97 dBm, so a weaker
	 * device cannot fade in FADE_DB below its usual level and would always look abrupt.
	 */
	static final int MIN_TYPICAL_DBM = -85;
	/** Edges needed for a verdict, and how far one kind must outnumber the other. */
	static final int MIN_EDGES = 2;
	static final int MAJORITY = 2;

	public enum Verdict {
		/** Fades in and out: carried, or moving through. */
		MOVES,
		/** Appears and vanishes at full strength: switched, or going to sleep. */
		SWITCHES,
		UNKNOWN
	}

	/** One stay's edges: when it started and ended, and its signal at start, end and its median. */
	public static final class Stay {
		final long first;
		final long last;
		final int start;
		final int end;
		final int typical;

		public Stay(long first, long last, int start, int end, int typical) {
			this.first = first;
			this.last = last;
			this.start = start;
			this.end = end;
			this.typical = typical;
		}
	}

	private Motion() {
	}

	/**
	 * A device's stays from its sessions: sessions closer than STAY_GAP_S join into one stay. The edges in between
	 * are address changes or short gaps, not the device arriving or leaving: an address change always looks abrupt,
	 * and judged one by one every rotating phone would "switch".
	 */
	public static List<Stay> stays(List<Stay> sessions) {
		List<Stay> sorted = new java.util.ArrayList<>(sessions);
		java.util.Collections.sort(sorted, new java.util.Comparator<Stay>() {
			@Override
			public int compare(Stay a, Stay b) {
				return Long.compare(a.first, b.first);
			}
		});
		List<Stay> out = new java.util.ArrayList<>();
		Stay cur = null;
		List<Integer> typical = new java.util.ArrayList<>();
		for (Stay s : sorted) {
			if (cur != null && s.first - cur.last <= Together.STAY_GAP_S) {
				typical.add(s.typical);
				cur = new Stay(cur.first, Math.max(cur.last, s.last), cur.start, s.end, cur.typical);
				continue;
			}
			if (cur != null) {
				out.add(withTypical(cur, typical));
			}
			cur = s;
			typical = new java.util.ArrayList<>();
			typical.add(s.typical);
		}
		if (cur != null) {
			out.add(withTypical(cur, typical));
		}
		return out;
	}

	private static Stay withTypical(Stay s, List<Integer> typical) {
		java.util.Collections.sort(typical);
		return new Stay(s.first, s.last, s.start, s.end, typical.get(typical.size() / 2));
	}

	/** {fading edges, abrupt edges} over the listened edges of the stays. */
	static int[] count(List<Stay> stays, Coverage cov) {
		int fades = 0;
		int abrupt = 0;
		for (Stay s : stays) {
			if (s.last - s.first < MIN_STAY_S || s.typical < MIN_TYPICAL_DBM) {
				continue;
			}
			for (int edge = 0; edge < 2; edge++) {
				long time = edge == 0 ? s.first : s.last;
				if (!cov.coveredAround(time, Together.TOLERANCE_S)) {
					continue;
				}
				int below = s.typical - (edge == 0 ? s.start : s.end);
				if (below >= FADE_DB) {
					fades++;
				} else if (below <= ABRUPT_DB) {
					abrupt++;
				}
			}
		}
		return new int[] {fades, abrupt};
	}

	/** The verdict over a device's sessions (joined into stays first). */
	public static Verdict verdict(List<Stay> sessions, Coverage cov) {
		int[] c = count(stays(sessions), cov);
		if (c[0] >= MIN_EDGES && c[0] >= MAJORITY * c[1]) {
			return Verdict.MOVES;
		}
		if (c[1] >= MIN_EDGES && c[1] >= MAJORITY * c[0]) {
			return Verdict.SWITCHES;
		}
		return Verdict.UNKNOWN;
	}
}
