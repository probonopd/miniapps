/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Which devices come and go together: a person's phone, watch and earbuds arrive and leave within minutes of each
 * other, again and again. Only minutes the log really listened in count (Coverage).
 *
 * Per pair of tracks:
 * <ul>
 * <li>shared events: arrivals and departures of one with one of the other within TOLERANCE_S. An event counts only
 * when the minutes around it were all listened in (an outage is no departure), and not when MASS_SHARE of all
 * devices changed at the same moment (a restart the coverage did not catch);</li>
 * <li>phi: the correlation of their per-minute presence over the listened minutes;</li>
 * <li>chance: the highest phi of the same pair with one side shifted by whole days, over the minutes listened in at
 * both times. Two devices that are both here every evening correlate by the daily rhythm alone; only a phi clearly
 * above every day-shifted one says they belong together (the shuffling null of Crandall et al., PNAS 2010).</li>
 * </ul>
 * Shared events must also be unlikely by chance: with a and b events of one kind (arrivals, or departures) spread
 * over T listened seconds, about a*b*2*TOLERANCE_S/T coincidences happen anyway. The pair counts only when the
 * Poisson probability of as many or more is below ALPHA divided by the number of pairs tested: with a hundred
 * devices a few coincidences each are certain somewhere, and they would chain everything into one group.
 *
 * A pair agrees when it shares enough events (MIN_SHARED, MIN_EVENT_SHARE of the rarer one's) or its presence
 * overlaps strongly (MIN_JACCARD over MIN_OVERLAP_MIN; only once the log covers two days, as in a short log
 * everything that was here all along overlaps), and, once the log covers two days, its phi beats chance.
 * The thresholds are starting points, to be tuned on the log.
 */
public final class Together {
	static final long TOLERANCE_S = 180;
	static final double MASS_SHARE = 0.3;
	/** A mass moment needs at least this many other devices: a pair or a trio meeting is what we look for. */
	static final int MASS_OTHERS = 3;
	static final int MIN_SHARED = 2;
	static final double MIN_EVENT_SHARE = 0.7;
	static final double MIN_JACCARD = 0.8;
	static final long MIN_OVERLAP_MIN = 60;
	/** Sessions closer than this are one stay (the log's own session gap). */
	static final long STAY_GAP_S = 300;
	static final double MIN_PHI = 0.3;
	/** How far phi must be above the best day-shifted one. */
	static final double CHANCE_MARGIN = 0.1;
	/** Day shifts with fewer common listened minutes than this are no comparison. */
	static final int MIN_SHIFT_MINUTES = 360;
	static final long DAY_MIN = 24 * 60;
	/** Overall chance of one wrong pair among all tested. */
	static final double ALPHA = 0.05;

	/** How two tracks relate. */
	public static final class Pair {
		public final int a;
		public final int b;
		public final int shared;
		public final int events;
		public final double jaccard;
		public final double phi;
		/** The best phi with whole-day shifts, or NaN while the log covers less than two days. */
		public final double chance;

		Pair(int a, int b, int shared, int events, double jaccard, double phi, double chance) {
			this.a = a;
			this.b = b;
			this.shared = shared;
			this.events = events;
			this.jaccard = jaccard;
			this.phi = phi;
			this.chance = chance;
		}
	}

	/** The result: pairs that agree, and a group number per track (-1: alone). */
	public static final class Result {
		public final List<Pair> pairs = new ArrayList<>();
		public final int[] group;

		Result(int n) {
			group = new int[n];
			Arrays.fill(group, -1);
		}
	}

	private Together() {
	}

	/** Arrivals (positive) and departures (negative, as -time) of a track: the ends of its stays. */
	static List<Long> events(Linker.Track t) {
		List<Long> e = new ArrayList<>();
		long start = -1;
		long end = -1;
		for (Linker.Sighting s : t.sightings) {
			if (start < 0) {
				start = s.first;
				end = s.last;
			} else if (s.first - end > STAY_GAP_S) {
				e.add(start);
				e.add(-end);
				start = s.first;
				end = s.last;
			} else {
				end = Math.max(end, s.last);
			}
		}
		if (start >= 0) {
			e.add(start);
			e.add(-end);
		}
		return e;
	}

	/** The listened minutes in which the track was heard. */
	static Set<Long> minutes(Linker.Track t, Coverage c) {
		Set<Long> m = new HashSet<>();
		for (Linker.Sighting s : t.sightings) {
			for (long x = s.first / 60; x <= s.last / 60; x++) {
				if (c.covered(x)) {
					m.add(x);
				}
			}
		}
		return m;
	}

	/** Coincidences within TOLERANCE_S expected by chance between two event lists over T listened seconds. */
	static double expected(List<Long> a, List<Long> b, long seconds) {
		if (seconds <= 0) {
			return 0;
		}
		int aArr = 0;
		int bArr = 0;
		for (long x : a) {
			aArr += x > 0 ? 1 : 0;
		}
		for (long x : b) {
			bArr += x > 0 ? 1 : 0;
		}
		long sameKind = (long) aArr * bArr + (long) (a.size() - aArr) * (b.size() - bArr);
		return sameKind * 2.0 * TOLERANCE_S / seconds;
	}

	/** P(X >= k) for X Poisson with mean lambda. */
	static double poissonTail(double lambda, int k) {
		double term = Math.exp(-lambda);
		double below = 0;
		for (int i = 0; i < k; i++) {
			below += term;
			term *= lambda / (i + 1);
		}
		return Math.max(0, 1 - below);
	}

	/** phi of two presence sets over a universe of n minutes, both counted inside it. */
	static double phi(long n, long na, long nb, long nab) {
		double d = Math.sqrt((double) na * (n - na) * nb * (n - nb));
		return d == 0 ? 0 : (n * nab - na * nb) / d;
	}

	/** The best phi of a and b with b shifted by whole days, over minutes listened in at both times; NaN if none. */
	static double chance(Set<Long> a, Set<Long> b, Coverage c) {
		long days = (c.last() - c.first()) / DAY_MIN;
		double best = Double.NaN;
		for (long k = -days; k <= days; k++) {
			if (k == 0) {
				continue;
			}
			long shift = k * DAY_MIN;
			long n = 0;
			long na = 0;
			long nb = 0;
			long nab = 0;
			for (long m : c.minutes()) {
				if (!c.covered(m - shift)) {
					continue;
				}
				n++;
				boolean inA = a.contains(m);
				boolean inB = b.contains(m - shift);
				na += inA ? 1 : 0;
				nb += inB ? 1 : 0;
				nab += inA && inB ? 1 : 0;
			}
			if (n >= MIN_SHIFT_MINUTES) {
				double p = phi(n, na, nb, nab);
				best = Double.isNaN(best) ? p : Math.max(best, p);
			}
		}
		return best;
	}

	/** The tracks to compare: callers leave out fixed devices (being here always is no evidence either way). */
	public static Result analyze(List<Linker.Track> tracks, Coverage cov) {
		int n = tracks.size();
		List<List<Long>> events = new ArrayList<>();
		List<Long> all = new ArrayList<>();
		for (Linker.Track t : tracks) {
			List<Long> e = new ArrayList<>();
			for (long x : events(t)) {
				long time = Math.abs(x);
				if (cov.coveredAround(time, TOLERANCE_S)) {
					e.add(x);
					all.add(time);
				}
			}
			events.add(e);
		}
		for (List<Long> e : events) {
			for (int i = e.size() - 1; i >= 0; i--) {
				long time = Math.abs(e.get(i));
				int near = 0;
				for (long o : all) {
					if (Math.abs(o - time) <= TOLERANCE_S) {
						near++;
					}
				}
				// near counts the event itself.
				if (near - 1 >= Math.max(MASS_OTHERS, MASS_SHARE * n)) {
					e.remove(i);
				}
			}
		}
		List<Set<Long>> minutes = new ArrayList<>();
		for (Linker.Track t : tracks) {
			minutes.add(minutes(t, cov));
		}
		long universe = cov.size();
		boolean checkChance = cov.last() - cov.first() >= 2 * DAY_MIN;
		Result r = new Result(n);
		for (int a = 0; a < n; a++) {
			for (int b = a + 1; b < n; b++) {
				Set<Long> ma = minutes.get(a);
				Set<Long> mb = minutes.get(b);
				int both = 0;
				for (long x : ma) {
					if (mb.contains(x)) {
						both++;
					}
				}
				int shared = 0;
				for (long x : events.get(a)) {
					for (long y : events.get(b)) {
						// Same sign: both arrivals or both departures.
						if ((x > 0) == (y > 0) && Math.abs(Math.abs(x) - Math.abs(y)) <= TOLERANCE_S) {
							shared++;
							break;
						}
					}
				}
				int fewer = Math.min(events.get(a).size(), events.get(b).size());
				double expected = expected(events.get(a), events.get(b), cov.seconds());
				int either = ma.size() + mb.size() - both;
				double jaccard = either == 0 ? 0 : both / (double) either;
				boolean byEvents = shared >= MIN_SHARED && fewer > 0 && shared >= MIN_EVENT_SHARE * fewer
						&& poissonTail(expected, shared) < ALPHA / Math.max(1, n * (n - 1) / 2.0);
				// Overlap alone joins anything that was simply here all along in a short log: only with the chance
				// check behind it.
				boolean byOverlap = checkChance && jaccard >= MIN_JACCARD && both >= MIN_OVERLAP_MIN;
				if (!byEvents && !byOverlap) {
					continue;
				}
				double p = phi(universe, ma.size(), mb.size(), both);
				double chance = checkChance ? chance(ma, mb, cov) : Double.NaN;
				if (checkChance && !(p >= MIN_PHI && (Double.isNaN(chance) || p > chance + CHANCE_MARGIN))) {
					continue;
				}
				r.pairs.add(new Pair(a, b, shared, fewer, jaccard, p, chance));
			}
		}
		// Groups: connected pairs.
		int next = 0;
		for (Pair p : r.pairs) {
			int ga = r.group[p.a];
			int gb = r.group[p.b];
			if (ga < 0 && gb < 0) {
				r.group[p.a] = next;
				r.group[p.b] = next;
				next++;
			} else if (ga < 0) {
				r.group[p.a] = gb;
			} else if (gb < 0) {
				r.group[p.b] = ga;
			} else if (ga != gb) {
				for (int i = 0; i < n; i++) {
					if (r.group[i] == gb) {
						r.group[i] = ga;
					}
				}
			}
		}
		return r;
	}
}
