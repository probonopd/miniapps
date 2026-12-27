/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: BSD-2-Clause
 */
package org.minitv;

import org.json.JSONObject;

/**
 * What an entry of the schedule does when its minute comes: show a message (no "action", as every entry was before
 * there were actions), play a radio station for some minutes ("radio" with "station" and "minutes"), or turn the TV
 * off as its power button does ("off"). When an entry runs is the same for all of them: from, to, every.
 */
final class Schedule {
	static final String MESSAGE = "message", RADIO = "radio", OFF = "off";
	static final int MAX_MINUTES = 1440, MAX_STATION_LENGTH = 64;

	private Schedule() {
	}

	static String action(JSONObject o) {
		return o.has("action") ? o.optString("action") : MESSAGE;
	}

	/** Null if the entry's action and what belongs to it are fine, else what is wrong. A message is not checked here. */
	static String checkAction(JSONObject o) {
		String action = action(o);
		if (action.equals(MESSAGE)) {
			return null;
		}
		if (!(o.opt("action") instanceof String) || !action.equals(RADIO) && !action.equals(OFF)) {
			return "action message, radio or off";
		}
		// A minitv from before the actions shows every entry that has a text as a message. Without a text it refuses the
		// whole list, which is the right answer of a device that cannot do what the entry asks.
		if (o.has("text")) {
			return "text only with a message";
		}
		if (action.equals(OFF)) {
			return null;
		}
		Object station = o.opt("station"), minutes = o.opt("minutes");
		if (!(station instanceof String) || ((String) station).trim().isEmpty() || ((String) station).length() > MAX_STATION_LENGTH) {
			return "station 1 to " + MAX_STATION_LENGTH + " characters";
		}
		if (!(minutes instanceof Integer) || (Integer) minutes < 1 || (Integer) minutes > MAX_MINUTES) {
			return "minutes 1 to " + MAX_MINUTES;
		}
		if (o.has("station_name") && !(o.opt("station_name") instanceof String)) {
			return "station_name a text";
		}
		return null;
	}

	/**
	 * Whether an entry runs in this minute of the day: inside the window from..to (it may cross midnight; from = to is
	 * the whole day, to itself is outside), a whole number of intervals after its start.
	 */
	static boolean due(int from, int to, int every, int minute) {
		if (from < 0 || to < 0) {
			return false;
		}
		boolean inside = from == to || (from < to ? minute >= from && minute < to : minute >= from || minute < to);
		return inside && (minute - from + 1440) % 1440 % Math.max(every, 1) == 0;
	}
}
