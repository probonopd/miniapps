/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import java.util.TreeSet;

/**
 * The minutes in which the log really listened. A minute with (almost) no device heard is an outage, a crash or a
 * Bluetooth restart, not a minute without devices: at a place where dozens are heard each minute, nobody being
 * there at all does not happen. Such minutes, and the minute on each side of them (partly listened), count for
 * nothing: no presence, no absence, no arrival, no departure. Otherwise every outage would look like all devices
 * leaving and coming back together.
 */
public final class Coverage {
	/** Fewer devices than this in a minute: not listening (a starting point, to be tuned on the log). */
	static final int MIN_DEVICES = 5;

	private final TreeSet<Long> minutes = new TreeSet<>();

	/** From the helper's per-minute device counts (minutes without any device are simply missing). */
	public Coverage(long[] minute, int[] devices) {
		TreeSet<Long> listened = new TreeSet<>();
		for (int i = 0; i < minute.length; i++) {
			if (devices[i] >= MIN_DEVICES) {
				listened.add(minute[i]);
			}
		}
		for (long m : listened) {
			if (listened.contains(m - 1) && listened.contains(m + 1)) {
				minutes.add(m);
			}
		}
	}

	public boolean covered(long minute) {
		return minutes.contains(minute);
	}

	/** Whether every minute within toleranceS around this Unix time was listened in. */
	public boolean coveredAround(long second, long toleranceS) {
		for (long m = (second - toleranceS) / 60; m <= (second + toleranceS) / 60; m++) {
			if (!minutes.contains(m)) {
				return false;
			}
		}
		return true;
	}

	public int size() {
		return minutes.size();
	}

	/** Seconds listened. */
	public long seconds() {
		return minutes.size() * 60L;
	}

	public Iterable<Long> minutes() {
		return minutes;
	}

	public long first() {
		return minutes.isEmpty() ? 0 : minutes.first();
	}

	public long last() {
		return minutes.isEmpty() ? 0 : minutes.last();
	}
}
