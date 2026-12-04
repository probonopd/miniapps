/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;

/**
 * Habits: times of day at which a device or a group usually arrives or leaves, separately for weekdays and weekends,
 * and from them what to expect next ("usually leaves at 08:25 ± 10 min, on 4 of 5 weekdays"). Only arrivals and
 * departures in listened time count (callers pass the ones Together kept). A habit is the WINDOW_MIN wide window of
 * the day holding such events on the most days; it counts when it holds MIN_DAYS days and SHARE of the days of that
 * kind the log listened in. Then the next densest window, for a second habit (morning and evening). The
 * thresholds are starting points.
 */
public final class Routine {
	static final int WINDOW_MIN = 90;
	static final int MIN_DAYS = 3;
	static final double SHARE = 0.6;
	static final int HABITS = 2;

	/** One habit. */
	public static final class Habit {
		public final boolean arrives;
		public final boolean weekend;
		/** Local minute of the day, median of the events in the window. */
		public final int minute;
		/** Median absolute deviation, minutes. */
		public final int spread;
		public final int days;
		public final int ofDays;

		Habit(boolean arrives, boolean weekend, int minute, int spread, int days, int ofDays) {
			this.arrives = arrives;
			this.weekend = weekend;
			this.minute = minute;
			this.spread = spread;
			this.days = days;
			this.ofDays = ofDays;
		}
	}

	private Routine() {
	}

	private static Calendar local(long second, TimeZone zone) {
		Calendar c = Calendar.getInstance(zone);
		c.setTimeInMillis(second * 1000);
		return c;
	}

	static boolean weekend(Calendar c) {
		int d = c.get(Calendar.DAY_OF_WEEK);
		return d == Calendar.SATURDAY || d == Calendar.SUNDAY;
	}

	/**
	 * events: arrivals positive, departures negative (as -time), Unix seconds. listenedDays: the local days (as
	 * Unix second of any moment in them) the log listened in for most of the day.
	 */
	public static List<Habit> habits(List<Long> events, List<Long> listenedDays, TimeZone zone) {
		List<Habit> out = new ArrayList<>();
		for (boolean arrives : new boolean[] {true, false}) {
			for (boolean weekend : new boolean[] {false, true}) {
				int ofDays = 0;
				Set<Integer> listened = new HashSet<>();
				for (long d : listenedDays) {
					Calendar c = local(d, zone);
					if (weekend(c) == weekend) {
						ofDays++;
						listened.add(c.get(Calendar.YEAR) * 400 + c.get(Calendar.DAY_OF_YEAR));
					}
				}
				// minute of day and day number of each event of this kind.
				List<int[]> e = new ArrayList<>();
				for (long x : events) {
					if ((x > 0) != arrives) {
						continue;
					}
					Calendar c = local(Math.abs(x), zone);
					// Only days the log listened in for most of the day: a habit's "of days" counts only those.
					if (weekend(c) != weekend || !listened.contains(c.get(Calendar.YEAR) * 400 + c.get(Calendar.DAY_OF_YEAR))) {
						continue;
					}
					e.add(new int[] {c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE),
						c.get(Calendar.YEAR) * 400 + c.get(Calendar.DAY_OF_YEAR)});
				}
				for (int round = 0; round < HABITS && !e.isEmpty(); round++) {
					int bestStart = 0;
					int bestDays = 0;
					for (int[] x : e) {
						Set<Integer> days = new HashSet<>();
						for (int[] y : e) {
							if (y[0] >= x[0] && y[0] < x[0] + WINDOW_MIN) {
								days.add(y[1]);
							}
						}
						if (days.size() > bestDays) {
							bestDays = days.size();
							bestStart = x[0];
						}
					}
					if (bestDays < MIN_DAYS || ofDays == 0 || bestDays < SHARE * ofDays) {
						break;
					}
					List<Integer> in = new ArrayList<>();
					List<int[]> rest = new ArrayList<>();
					for (int[] y : e) {
						if (y[0] >= bestStart && y[0] < bestStart + WINDOW_MIN) {
							in.add(y[0]);
						} else {
							rest.add(y);
						}
					}
					Collections.sort(in);
					int median = in.get(in.size() / 2);
					List<Integer> dev = new ArrayList<>();
					for (int m : in) {
						dev.add(Math.abs(m - median));
					}
					Collections.sort(dev);
					out.add(new Habit(arrives, weekend, median, dev.get(dev.size() / 2), bestDays, ofDays));
					e = rest;
				}
			}
		}
		return out;
	}

	/** The next habit to come today after the given time (same kind of day), or null. */
	public static Habit next(List<Habit> habits, long now, TimeZone zone) {
		Calendar c = local(now, zone);
		int minute = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
		Habit best = null;
		for (Habit h : habits) {
			if (h.weekend == weekend(c) && h.minute >= minute && (best == null || h.minute < best.minute)) {
				best = h;
			}
		}
		return best;
	}
}
