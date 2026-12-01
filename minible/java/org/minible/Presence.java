/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import java.util.List;

/**
 * What the tracks say about presence: which devices are fixed (here nearly all the time the log listened, like a
 * neighbor's TV or the own lights), and a lower bound of the people here now. Time the log did not listen in
 * (Coverage) counts neither way. The thresholds are starting points
 * to be tuned on site, not taken from a source.
 */
public final class Presence {
	/** A device heard at least this share of the covered time is fixed. */
	static final double FIXED_SHARE = 0.9;
	/** Only once the log covers this long; a short log makes everything look fixed. */
	static final long FIXED_MIN_COVERAGE_S = 6 * 3600;
	/** Weaker than this is taken for a neighbor's device, through a wall. */
	static final int NEIGHBOR_DBM = -80;
	/** A person's device counts once heard this long and still now. */
	static final long PERSON_MIN_S = 600;
	static final long NOW_S = 120;

	private Presence() {
	}

	/** Seconds the track was heard (sessions of the log, or a live sighting from first to last). */
	public static long heard(Linker.Track t) {
		long total = 0;
		for (Linker.Sighting s : t.sightings) {
			total += Math.max(0, s.last - s.first);
		}
		return total;
	}

	/** Whether the track was heard in nearly all the minutes the log listened in. */
	public static boolean fixed(Linker.Track t, Coverage cov) {
		return cov.seconds() >= FIXED_MIN_COVERAGE_S && Together.minutes(t, cov).size() >= FIXED_SHARE * cov.size();
	}

	/**
	 * People here now, at least: tracks of a person's device, heard now, strong enough not to be a neighbor's, for
	 * PERSON_MIN_S at least, and not fixed (a Mac on a desk sends Nearby Info too). One person often carries two
	 * such devices (phone and watch) and a locked phone may go quiet: an estimate, not a count.
	 */
	public static int people(List<Linker.Track> tracks, List<Role> roles, Coverage cov, long now) {
		int n = 0;
		for (int i = 0; i < tracks.size(); i++) {
			Linker.Track t = tracks.get(i);
			if (roles.get(i) == Role.PERSON && now - t.last() <= NOW_S && t.rssiMax() >= NEIGHBOR_DBM
					&& t.last() - t.first() >= PERSON_MIN_S && !fixed(t, cov)) {
				n++;
			}
		}
		return n;
	}
}
