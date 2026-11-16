/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * A TV with minitv (a tv= line): what it publishes on its MQTT topic (status, state, telemetry, result), told in
 * plain words for the people who look after the person in front of it, and what became of the last message sent to
 * it from here.
 */
final class Tv {
	static final boolean GERMAN = "de".equals(Locale.getDefault().getLanguage());
	final String name;
	final String topic;
	// Found from a device contact rather than a tv= line: it is only a TV once minitv answers on its topic.
	final boolean guessed;
	private boolean seen;
	private JSONObject status, state, telemetry;
	// The last message sent from here: when, whether the TV has presented it, when that ended, why it failed.
	private long sentAt, endedAt;
	private boolean running;
	private String failure;

	Tv(String name, String topic, boolean guessed) {
		this.name = name;
		this.topic = topic;
		this.guessed = guessed;
	}

	/** Whether it gets a button: named in a tv= line, or minitv has answered on the topic of a device contact. */
	synchronized boolean shown() {
		return !guessed || seen;
	}

	/** Something arrived on one of the TV's topics ("status", "state", "telemetry", "result"). */
	synchronized void update(String sub, String payload) throws JSONException {
		JSONObject o = new JSONObject(payload);
		switch (sub) {
		case "status":
			// minitv's status has "state"; minicall's own (at a device's call topic) has "online" instead.
			if (!o.has("state")) return;
			status = o;
			seen = true;
			break;
		case "state":
			boolean before = running;
			state = o;
			// The message is under way while any part of it runs (text shown, voice speaking or pausing).
			running = !o.optString("message_mode").isEmpty();
			if (sentAt > 0 && before && !running && endedAt == 0) endedAt = System.currentTimeMillis();
			if (running && sentAt > 0) endedAt = 0;
			break;
		case "telemetry":
			telemetry = o;
			break;
		case "result":
			if ("cmd/message".equals(o.optString("command")) && !o.optBoolean("ok", true)) failure = o.optString("message");
			break;
		default:
			break;
		}
	}

	synchronized void sent() {
		sentAt = System.currentTimeMillis();
		endedAt = 0;
		running = false;
		failure = null;
	}

	synchronized boolean online() {
		return status != null && "online".equals(status.optString("state"));
	}

	/** A message (from anyone) is going on at the TV: its text is shown or its voice speaks. */
	synchronized boolean messageActive() {
		return online() && state != null && !state.optString("message_mode").isEmpty();
	}

	/** One line for the TV's button: online or not, and what is on. */
	synchronized String summary() {
		if (status == null) return w("Noch keine Nachricht vom Fernseher", "No word from the TV yet");
		if (!online()) return w("Aus oder nicht erreichbar", "Off or not reachable");
		if (state == null) return w("Eingeschaltet", "On");
		if (state.optBoolean("call")) return w("Im Videoanruf", "In a video call");
		if (state.optBoolean("message")) return w("Zeigt eine Nachricht", "Showing a message");
		if (state.optBoolean("speaking")) return w("Spricht", "Speaking");
		// A minitv before the "tv" field: as if the TV were in front.
		if (!state.optBoolean("tv", true)) return w("An, aber kein Programm", "On, but nothing playing");
		return w("Läuft: ", "On: ") + state.optString("channel");
	}

	/** The details, one line each, for the TV's dialog. */
	synchronized List<String> details() {
		List<String> lines = new ArrayList<>();
		if (status == null) {
			lines.add(w("Noch keine Nachricht vom Fernseher. Stimmt die Zeile tv= in minicall.conf?",
					"No word from the TV yet. Is the tv= line in minicall.conf right?"));
			return lines;
		}
		if (!online()) {
			String why = status.optString("reason");
			lines.add(w("Aus oder nicht erreichbar", "Off or not reachable") + (why.isEmpty() ? "" : " (" + why + ")"));
			String seen = telemetry == null ? "" : telemetry.optString("time");
			if (!seen.isEmpty()) lines.add(w("Zuletzt gesehen: ", "Last seen: ") + time(seen));
			return lines;
		}
		long since = status.optLong("since");
		lines.add(w("Eingeschaltet", "On") + (since > 0 ? w(" seit ", " since ") + DateFormat.getDateTimeInstance(
				DateFormat.SHORT, DateFormat.SHORT).format(new Date(since * 1000)) : ""));
		if (state == null) return lines;
		String screen = state.optBoolean("tv", true) ? state.optString("screen") : "";
		if (screen.startsWith("red")) lines.add(w("Kein Bild: der Sender kommt nicht", "No picture: the channel does not come"));
		else if (screen.startsWith("yellow")) lines.add(w("Kein Internet", "No internet"));
		if (state.optBoolean("tv", true)) lines.add(w("Sender: ", "Channel: ") + state.optString("channel"));
		else lines.add(w("Kein Programm (Startbildschirm oder eine andere App)", "Nothing playing (home screen or another app)"));
		lines.add(w("Lautstärke: ", "Volume: ") + state.optInt("volume") + " %");
		if (state.optBoolean("call")) lines.add(w("Videoanruf läuft", "A video call is on"));
		if (state.optBoolean("message")) lines.add(w("Eine Nachricht steht auf dem Bildschirm", "A message is on the screen"));
		if (state.optBoolean("speaking")) lines.add(w("Spricht gerade", "Speaking now"));
		// null until the first key or touch since the TV started.
		if (!state.isNull("last_key_s_ago")) lines.add(w("Zuletzt bedient: ", "Last used: ") + ago(state.optLong("last_key_s_ago")));
		return lines;
	}

	/** What became of the last message sent from here, or null when none was sent. */
	synchronized String messageProgress() {
		if (sentAt == 0) return null;
		if (failure != null) return w("Nachricht abgelehnt: ", "Message refused: ") + failure;
		if (endedAt > 0) return w("Nachricht beendet um ", "Message ended at ") + clock(endedAt);
		if (running) {
			return state != null && state.optBoolean("message") ? w("Nachricht steht auf dem Bildschirm", "Message is on the screen")
					: w("Nachricht wird vorgelesen", "Message is being read out");
		}
		return w("Nachricht gesendet um ", "Message sent at ") + clock(sentAt)
				+ (online() ? "" : w(", der Fernseher ist aber nicht erreichbar", ", but the TV is not reachable"));
	}

	static String w(String german, String english) {
		return GERMAN ? german : english;
	}

	private static String clock(long ms) {
		return DateFormat.getTimeInstance(DateFormat.SHORT).format(new Date(ms));
	}

	/** An ISO 8601 time of the TV (UTC) as the local time of this phone. */
	private static String time(String iso) {
		try {
			java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT);
			f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
			Date d = f.parse(iso);
			return DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(d);
		} catch (java.text.ParseException e) {
			return iso;
		}
	}

	private static String ago(long seconds) {
		if (seconds < 120) return w("gerade eben", "just now");
		if (seconds < 7200) return w("vor " + seconds / 60 + " Minuten", seconds / 60 + " minutes ago");
		if (seconds < 172800) return w("vor " + seconds / 3600 + " Stunden", seconds / 3600 + " hours ago");
		return w("vor " + seconds / 86400 + " Tagen", seconds / 86400 + " days ago");
	}
}
