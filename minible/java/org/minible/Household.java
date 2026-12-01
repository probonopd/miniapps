/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TimeZone;

/**
 * Groups of devices (persons, from Together) into households, and fixed devices that switch with them (a TV or a
 * lamp that is on when a group is here). Only listened minutes count (Coverage).
 *
 * Households: people of one household sleep there. Groups present on the same nights (NIGHT_START_H to
 * NIGHT_END_H, at least NIGHT_MIN_MIN listened minutes of a night) on SAME_NIGHTS of the nights either was here,
 * over MIN_NIGHTS nights at least, are one household (the evening and night co-presence that tells real ties from
 * chance in Eagle and Pentland, PNAS 2009).
 *
 * Appliances: a fixed device that comes and goes (lights, TVs, speakers advertise only while powered) belongs to a
 * group when it is on in ON_PRESENT of the group's listened minutes or more, on in ON_ABSENT or less of the others,
 * and RATIO times as often present as absent at least, with MIN_ON_MIN minutes of both at least. (Lift against the
 * overall share would not do: for a group here half the time it can never exceed 2.) The lag is the
 * median time from the group's arrival to the device's switching on, and follows/starts how many of its starts came
 * after an arrival of the group (callers pass the arrivals at which the group approached, faded in, when there are
 * enough: someone coming home and then switching the TV on). The thresholds are starting points.
 */
public final class Household {
	static final int NIGHT_START_H = 22;
	static final int NIGHT_END_H = 6;
	static final long NIGHT_MIN_MIN = 30;
	static final double SAME_NIGHTS = 0.7;
	static final int MIN_NIGHTS = 3;
	static final double ON_PRESENT = 0.5;
	static final double ON_ABSENT = 0.2;
	static final double RATIO = 4;
	/** Floor for the absent share in the ratio: never on while absent is not infinitely telling. */
	static final double ABSENT_FLOOR = 0.01;
	static final long MIN_ON_MIN = 60;
	static final long MIN_GROUP_MIN = 120;
	static final long LAG_WINDOW_S = 1800;
	/** An appliance must have been switched on this often in listened time: always-on devices tell nothing. */
	static final int MIN_STARTS = 2;
	/** And the log must cover this many days: a few hours make anything that was on all along look linked. */
	static final long MIN_DAYS_MIN = 2 * 24 * 60;

	/** A fixed device that switches with a group. */
	public static final class Appliance {
		public final int device;
		public final int group;
		public final double onPresent;
		public final double onAbsent;
		/** Median seconds from the group's arrival to the device's start, or Long.MIN_VALUE if never seen. */
		public final long lag;
		/** Of the device's starts, how many came within LAG_WINDOW_S after an arrival of the group. */
		public final int follows;
		public final int starts;

		Appliance(int device, int group, double onPresent, double onAbsent, long lag, int follows, int starts) {
			this.device = device;
			this.group = group;
			this.onPresent = onPresent;
			this.onAbsent = onAbsent;
			this.lag = lag;
			this.follows = follows;
			this.starts = starts;
		}
	}

	public static final class Result {
		/** Per group its household number, -1 alone. */
		public final int[] household;
		public final List<Appliance> appliances = new ArrayList<>();
		/** Nights the log covers, to tell "no household found" from "too few nights". */
		public final int nights;

		Result(int groups, int nights) {
			household = new int[groups];
			java.util.Arrays.fill(household, -1);
			this.nights = nights;
		}
	}

	private Household() {
	}

	/** The night a minute belongs to (the day it started), or -1 outside the night hours. */
	static long night(long minute, TimeZone zone) {
		long ms = minute * 60000;
		long local = ms + zone.getOffset(ms);
		long localMinute = local / 60000;
		int hour = (int) (localMinute / 60 % 24);
		if (hour >= NIGHT_START_H) {
			return localMinute / (24 * 60);
		}
		if (hour < NIGHT_END_H) {
			return localMinute / (24 * 60) - 1;
		}
		return -1;
	}

	/** The nights (by the day they started) with NIGHT_MIN_MIN of these minutes at least. */
	public static Set<Long> nights(Set<Long> minutes, TimeZone zone) {
		java.util.Map<Long, Integer> count = new java.util.HashMap<>();
		for (long m : minutes) {
			long n = night(m, zone);
			if (n >= 0) {
				count.merge(n, 1, Integer::sum);
			}
		}
		Set<Long> out = new HashSet<>();
		for (java.util.Map.Entry<Long, Integer> e : count.entrySet()) {
			if (e.getValue() >= NIGHT_MIN_MIN) {
				out.add(e.getKey());
			}
		}
		return out;
	}

	/**
	 * groupMinutes and groupArrivals per group (the union of its devices' listened minutes, and its arrivals in Unix
	 * seconds); applianceMinutes and applianceStarts per candidate fixed device.
	 */
	public static Result analyze(List<Set<Long>> groupMinutes, List<List<Long>> groupArrivals,
			List<Set<Long>> applianceMinutes, List<List<Long>> applianceStarts, Coverage cov, TimeZone zone) {
		Set<Long> coveredNights = new HashSet<>();
		java.util.Map<Long, Integer> nightCount = new java.util.HashMap<>();
		for (long m : cov.minutes()) {
			long n = night(m, zone);
			if (n >= 0) {
				nightCount.merge(n, 1, Integer::sum);
			}
		}
		for (java.util.Map.Entry<Long, Integer> e : nightCount.entrySet()) {
			if (e.getValue() >= NIGHT_MIN_MIN) {
				coveredNights.add(e.getKey());
			}
		}
		int g = groupMinutes.size();
		Result r = new Result(g, coveredNights.size());
		List<Set<Long>> groupNights = new ArrayList<>();
		for (Set<Long> m : groupMinutes) {
			groupNights.add(nights(m, zone));
		}
		int next = 0;
		for (int a = 0; a < g; a++) {
			for (int b = a + 1; b < g; b++) {
				Set<Long> na = groupNights.get(a);
				Set<Long> nb = groupNights.get(b);
				int both = 0;
				for (long x : na) {
					if (nb.contains(x)) {
						both++;
					}
				}
				int either = na.size() + nb.size() - both;
				if (both < MIN_NIGHTS || either == 0 || both < SAME_NIGHTS * either) {
					continue;
				}
				int ha = r.household[a];
				int hb = r.household[b];
				if (ha < 0 && hb < 0) {
					r.household[a] = next;
					r.household[b] = next;
					next++;
				} else if (ha < 0) {
					r.household[a] = hb;
				} else if (hb < 0) {
					r.household[b] = ha;
				} else if (ha != hb) {
					for (int i = 0; i < g; i++) {
						if (r.household[i] == hb) {
							r.household[i] = ha;
						}
					}
				}
			}
		}
		// A group alone on enough nights is a household of its own.
		for (int a = 0; a < g; a++) {
			if (r.household[a] < 0 && groupNights.get(a).size() >= MIN_NIGHTS) {
				r.household[a] = next++;
			}
		}
		long universe = cov.size();
		for (int d = 0; d < applianceMinutes.size(); d++) {
			Set<Long> on = applianceMinutes.get(d);
			if (on.size() < MIN_ON_MIN || applianceStarts.get(d).size() < MIN_STARTS
					|| cov.last() - cov.first() < MIN_DAYS_MIN) {
				continue;
			}
			for (int a = 0; a < g; a++) {
				Set<Long> here = groupMinutes.get(a);
				if (here.size() < MIN_GROUP_MIN) {
					continue;
				}
				int onHere = 0;
				for (long x : on) {
					if (here.contains(x)) {
						onHere++;
					}
				}
				long away = universe - here.size();
				double onPresent = onHere / (double) here.size();
				double onAbsent = away <= 0 ? 0 : (on.size() - onHere) / (double) away;
				if (onHere >= MIN_ON_MIN && onPresent >= ON_PRESENT && onAbsent <= ON_ABSENT
						&& onPresent >= RATIO * Math.max(onAbsent, ABSENT_FLOOR)) {
					int follows = 0;
					for (long st : applianceStarts.get(d)) {
						for (long ar : groupArrivals.get(a)) {
							if (st - ar >= 0 && st - ar <= LAG_WINDOW_S) {
								follows++;
								break;
							}
						}
					}
					r.appliances.add(new Appliance(d, a, onPresent, onAbsent,
							lag(groupArrivals.get(a), applianceStarts.get(d)), follows,
							applianceStarts.get(d).size()));
				}
			}
		}
		return r;
	}

	/** Median of (start - nearest arrival before or after it within LAG_WINDOW_S). */
	static long lag(List<Long> arrivals, List<Long> starts) {
		List<Long> lags = new ArrayList<>();
		for (long s : starts) {
			long best = Long.MAX_VALUE;
			for (long a : arrivals) {
				long d = s - a;
				if (Math.abs(d) <= LAG_WINDOW_S && Math.abs(d) < Math.abs(best)) {
					best = d;
				}
			}
			if (best != Long.MAX_VALUE) {
				lags.add(best);
			}
		}
		if (lags.isEmpty()) {
			return Long.MIN_VALUE;
		}
		Collections.sort(lags);
		return lags.get(lags.size() / 2);
	}
}
