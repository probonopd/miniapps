/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
package org.minitv;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * The radio station a schedule entry started and will stop again: which one, and until when. It is kept where it
 * survives the end of the app and a reboot, with the time of day of its end, so that the station is stopped also when
 * the app was not there in between. The run is only about what the schedule started itself: once someone chooses
 * another station or a TV channel, or turns the TV off, the run is over and stops nothing any more.
 * Synchronized: the schedule changes it on the main thread while the state is published from another.
 */
final class RadioRun {
	/** Where the run is kept between two starts of the app. */
	interface Store {
		/** Null when there is none. */
		String load();

		/** Null forgets it. */
		void save(String run);
	}

	private final Store store;
	private String station;
	private long start, until;
	// The station has been reported as playing. Until then other stations are still reported (the one the radio had
	// before, on the way to this one), which is not someone choosing another.
	private boolean heard;

	RadioRun(Store store) {
		this.store = store;
		String kept = store.load();
		if (kept == null) {
			return;
		}
		try {
			JSONObject o = new JSONObject(kept);
			station = o.getString("station");
			start = o.getLong("start");
			until = o.getLong("until");
		} catch (JSONException e) {
			// Written by begin() only; one that cannot be read cannot be ended either.
			throw new IllegalStateException("radio run: " + kept, e);
		}
	}

	synchronized boolean active() {
		return station != null;
	}

	synchronized String station() {
		return station;
	}

	synchronized long until() {
		return until;
	}

	private void forget() {
		station = null;
		heard = false;
		store.save(null);
	}

	/**
	 * An entry asks for the station for so many minutes. True when the station is to be started now. False when it
	 * plays already: because a run started it (which then lasts until the new end: the later entry wins), or because
	 * someone chose it, whose listening no schedule ends.
	 * playing: the id of the station that plays now, "" when none does.
	 */
	synchronized boolean begin(String wanted, int minutes, long now, String playing) {
		boolean ours = wanted.equals(station);
		if (wanted.equals(playing) && !ours) {
			return false;
		}
		boolean was = heard && ours;
		station = wanted;
		start = now;
		until = now + minutes * 60000L;
		heard = was;
		try {
			store.save(new JSONObject().put("station", station).put("start", start).put("until", until).toString());
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
		return !wanted.equals(playing);
	}

	/** The radio plays this station now ("" for none: a TV channel, or nothing). */
	synchronized void playing(String id) {
		if (station == null) {
			return;
		}
		if (station.equals(id)) {
			heard = true;
		} else if (heard) {
			forget();
		}
	}

	/** The TV was turned off: what the run would stop has stopped. */
	synchronized void turnedOff() {
		if (station != null) {
			forget();
		}
	}

	/**
	 * True when the run is over at this time and its station still plays: it is to be stopped now. The run is
	 * forgotten then, also when there is nothing to stop. A clock set back to before the start ends it as well:
	 * waiting for the end by such a clock could let the station play for days.
	 */
	synchronized boolean finish(long now, String playing) {
		if (station == null || now < until && now >= start) {
			return false;
		}
		boolean stop = station.equals(playing);
		forget();
		return stop;
	}
}
