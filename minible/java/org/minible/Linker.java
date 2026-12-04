/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Joins the sightings of one device under changing addresses into a track. Phones and many accessories change their
 * address every few minutes on purpose; the old address goes quiet and a new one starts at once. A sighting of an
 * address already in a track always continues that track, however long it was away: one address is one device.
 * Otherwise it continues a track when it carries the same token (bytes some devices keep across the change, see
 * Decoder.Result.token) and begins within TOKEN_GAP_S after the track's end. Without a token it is taken for the
 * continuation only when all of this holds, otherwise it starts a track of its own:
 * <ul>
 * <li>its address is a random one that rotates (resolvable or non-resolvable private), or it names the same
 * identity as the track (beacon ID or name)</li>
 * <li>it begins after the track's end, within GAP_S</li>
 * <li>same kind of advertisement and same identity (both none, or equal)</li>
 * <li>a strongest signal within RSSI_DB of the track's</li>
 * <li>no other token than the track's</li>
 * </ul>
 * Of several candidates the one with the shortest gap wins. A guess, not a proof: two phones of one kind that rotate
 * at the same moment can swap tracks.
 */
public final class Linker {
	static final long GAP_S = 60;
	static final int RSSI_DB = 10;
	static final long TOKEN_GAP_S = 900;

	/** Address types by the two top bits of a random address; a public address can look like any of them. */
	public static final int NON_RESOLVABLE = 0;
	public static final int RESOLVABLE = 1;
	public static final int STATIC = 3;

	/** One address seen from first to last (Unix seconds). */
	public static final class Sighting {
		public final String key;
		public final int addressType;
		public final long first;
		public final long last;
		public final int rssiMax;
		public final String kind;
		public final String identity;
		public final String token;
		/** Set by link(). */
		public Track track;

		public Sighting(String key, int addressType, long first, long last, int rssiMax, String kind,
				String identity, String token) {
			this.key = key;
			this.addressType = addressType;
			this.first = first;
			this.last = last;
			this.rssiMax = rssiMax;
			this.kind = kind;
			this.identity = identity;
			this.token = token;
		}

		boolean rotates() {
			return addressType == RESOLVABLE || addressType == NON_RESOLVABLE;
		}
	}

	/** A device as far as can be told: its sightings in time order. */
	public static final class Track {
		public final List<Sighting> sightings = new ArrayList<>();

		public Sighting latest() {
			return sightings.get(sightings.size() - 1);
		}

		public long first() {
			return sightings.get(0).first;
		}

		public long last() {
			return latest().last;
		}

		/** The key of its first sighting: stable as long as the track's start is in view. */
		public String id() {
			return sightings.get(0).key;
		}

		public int rssiMax() {
			int m = Integer.MIN_VALUE;
			for (Sighting s : sightings) {
				m = Math.max(m, s.rssiMax);
			}
			return m;
		}
	}

	private Linker() {
	}

	public static List<Track> link(List<Sighting> sightings) {
		List<Sighting> sorted = new ArrayList<>(sightings);
		Collections.sort(sorted, new Comparator<Sighting>() {
			@Override
			public int compare(Sighting a, Sighting b) {
				return Long.compare(a.first, b.first);
			}
		});
		List<Track> tracks = new ArrayList<>();
		Map<String, Track> byKey = new HashMap<>();
		// Only a track heard within TOKEN_GAP_S (the longest gap any rule allows) can be continued; as sightings
		// come in order of their start, a track that fell out of that window never comes back into it (its own
		// address rejoins it through byKey). Keeps linking a week of sessions linear instead of quadratic.
		List<Track> recent = new ArrayList<>();
		for (Sighting s : sorted) {
			for (java.util.Iterator<Track> i = recent.iterator(); i.hasNext();) {
				if (s.first - i.next().latest().last > TOKEN_GAP_S) {
					i.remove();
				}
			}
			Track best = byKey.get(s.key);
			long bestGap = best != null ? -1 : Long.MAX_VALUE;
			if (best == null && s.token != null) {
				for (Track t : recent) {
					long gap = s.first - t.latest().last;
					if (s.token.equals(t.latest().token) && gap >= 0 && gap <= TOKEN_GAP_S && gap < bestGap) {
						best = t;
						bestGap = gap;
					}
				}
			}
			for (Track t : best != null ? new ArrayList<Track>() : recent) {
				Sighting end = t.latest();
				long gap = s.first - end.last;
				if (gap < 0 || gap > GAP_S || gap >= bestGap) {
					continue;
				}
				boolean sameIdentity = s.identity == null ? end.identity == null : s.identity.equals(end.identity);
				boolean sameKind = s.kind == null ? end.kind == null : s.kind.equals(end.kind);
				if (!sameIdentity || !sameKind || Math.abs(s.rssiMax - end.rssiMax) > RSSI_DB) {
					continue;
				}
				if (!(s.rotates() && end.rotates()) && s.identity == null) {
					continue;
				}
				if (s.token != null && end.token != null && !s.token.equals(end.token)) {
					// Different tokens: two devices that happen to change addresses at the same time.
					continue;
				}
				best = t;
				bestGap = gap;
			}
			if (best == null) {
				best = new Track();
				tracks.add(best);
			}
			best.sightings.add(s);
			s.track = best;
			byKey.put(s.key, best);
			if (!recent.contains(best)) {
				recent.add(best);
			}
		}
		return tracks;
	}
}
