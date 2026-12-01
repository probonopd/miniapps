/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import java.util.Set;
import java.util.TimeZone;

/**
 * What is unusual now, against each device's own week: a device here at an hour it is almost never here, a device
 * missing at an hour it is almost always here, and a device never heard before coming close. Only listened minutes
 * count (Coverage): an hour the log did not listen in says nothing about anyone. The thresholds are starting points.
 */
public final class Anomaly {
	/** A profile needs this many listened days of an hour before it says what is usual. */
	static final int MIN_DAYS = 3;
	static final double RARE = 0.05;
	static final double USUAL = 0.8;
	/** New and this strong: close by, worth a look. */
	static final int NEW_NEAR_DBM = -65;
	static final long NEW_S = 1800;

	public enum Kind {
		UNUSUAL_HOUR, MISSING, NEW_NEARBY
	}

	private Anomaly() {
	}

	/**
	 * Share of the listened minutes of each local hour of the day the device was heard in, or -1 where fewer than
	 * MIN_DAYS of that hour were listened in.
	 */
	static double[] profile(Set<Long> present, Coverage cov, TimeZone zone) {
		long[] listened = new long[24];
		long[] heard = new long[24];
		for (long m : cov.minutes()) {
			int h = hour(m, zone);
			listened[h]++;
			if (present.contains(m)) {
				heard[h]++;
			}
		}
		double[] p = new double[24];
		for (int h = 0; h < 24; h++) {
			p[h] = listened[h] >= MIN_DAYS * 60 ? heard[h] / (double) listened[h] : -1;
		}
		return p;
	}

	static int hour(long minute, TimeZone zone) {
		long ms = minute * 60000;
		return (int) ((ms + zone.getOffset(ms)) / 3600000 % 24);
	}

	/**
	 * What is unusual about one device now, or null. presentNow: heard within the last minutes; nowMinute must be a
	 * listened minute for MISSING (else nobody can be said to be missing).
	 */
	static Kind check(double[] profile, boolean presentNow, long first, int rssiMax, long now, long logStart,
			boolean listenedNow, TimeZone zone) {
		int h = hour(now / 60, zone);
		if (presentNow && now - first <= NEW_S && first - logStart >= 24 * 3600 && rssiMax >= NEW_NEAR_DBM) {
			return Kind.NEW_NEARBY;
		}
		if (profile[h] < 0) {
			return null;
		}
		if (presentNow && profile[h] < RARE) {
			return Kind.UNUSUAL_HOUR;
		}
		if (!presentNow && listenedNow && profile[h] >= USUAL) {
			return Kind.MISSING;
		}
		return null;
	}
}
