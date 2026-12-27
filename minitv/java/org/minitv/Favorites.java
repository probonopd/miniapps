/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitv;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The radio stations with a heart, in the order they got it; kept with name and logo, so that the heart page shows
 * without asking TuneIn. The first time the radio opens it is filled with the local stations, so that it is never empty
 * for someone who does not know about hearts.
 */
final class Favorites {
	// As many as the heart page shows at once: it has no further screens, being the home of the radio.
	static final int MAX = 12;
	private final SharedPreferences prefs;
	private final List<Radio.Item> items = new ArrayList<>();

	Favorites(Context context) {
		prefs = context.getSharedPreferences("radio", Context.MODE_PRIVATE);
		try {
			JSONArray a = new JSONArray(prefs.getString("favorites", "[]"));
			for (int i = 0; i < a.length(); i++) {
				JSONObject o = a.getJSONObject(i);
				items.add(new Radio.Item(o.getString("id"), o.optString("name"), o.optString("logo"), null));
			}
		} catch (JSONException e) {
			Log.w("minitv", "radio: favorites unreadable, starting empty: " + e);
		}
	}

	boolean seeded() {
		return prefs.getBoolean("seeded", false);
	}

	void seed(List<Radio.Item> stations) {
		for (Radio.Item s : stations) {
			if (!contains(s.id) && !full()) items.add(s);
		}
		prefs.edit().putBoolean("seeded", true).apply();
		save();
	}

	/** A copy: the heart page keeps its list while hearts change on it. */
	List<Radio.Item> list() {
		return new ArrayList<>(items);
	}

	boolean contains(String id) {
		for (Radio.Item i : items) {
			if (i.id.equals(id)) return true;
		}
		return false;
	}

	boolean full() {
		return items.size() >= MAX;
	}

	/** The station takes the place of the one with this id (on a full heart page). */
	void replace(String id, Radio.Item station) {
		for (int i = 0; i < items.size(); i++) {
			if (items.get(i).id.equals(id)) {
				items.set(i, station);
				save();
				return;
			}
		}
		throw new IllegalArgumentException("no heart for " + id);
	}

	/** Gives the station a heart or takes it away; true when it has one now. The caller checks full() first. */
	boolean toggle(Radio.Item station) {
		for (int i = 0; i < items.size(); i++) {
			if (items.get(i).id.equals(station.id)) {
				items.remove(i);
				save();
				return false;
			}
		}
		if (full()) throw new IllegalStateException("all " + MAX + " hearts are given");
		items.add(station);
		save();
		return true;
	}

	private void save() {
		JSONArray a = new JSONArray();
		try {
			for (Radio.Item i : items) a.put(new JSONObject().put("id", i.id).put("name", i.name).put("logo", i.logo));
		} catch (JSONException e) {
			// put only throws for numbers that are not finite.
			throw new IllegalStateException(e);
		}
		prefs.edit().putString("favorites", a.toString()).apply();
		// The list is also told over MQTT (radio/stations), for whoever chooses a station from afar.
		MqttService.stationsChanged();
	}
}
