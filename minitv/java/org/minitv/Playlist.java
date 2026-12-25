package org.minitv;

import android.content.Context;
import android.media.tv.TvInputManager;
import android.os.Environment;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The channels of /sdcard/playlist.m3u: an address each, and the name from its #EXTINF line. */
final class Playlist {
	/** The address of the channel that shows the HDMI input instead of a stream. */
	static final String HDMI = "hdmi:";
	/** The address of the channel that shows the local radio stations. It is the last channel unless the playlist has it. */
	static final String RADIO = "radio:";
	static final String RADIO_NAME = "Radio";
	/** The address prefix of a broadcast channel served by the device's own TV tuner through the TV input framework.
	 *  The text after it is the scanned channel's display name, e.g. tuner:Das Erste HD. */
	static final String TUNER = "tuner:";
	// False on a device without the TV input framework (a smart display): the HDMI channel is then not there at all.
	private static volatile boolean hdmiPresent = true;
	private static final Pattern ALIASES = Pattern.compile("aliases=\"([^\"]*)\"");
	private static final Pattern ZAPP_ID = Pattern.compile("zapp-id=\"([^\"]*)\"");
	private static final Pattern SPOKEN = Pattern.compile("spoken=\"([^\"]*)\"");
	private static final Pattern FALLBACK = Pattern.compile("fallback=\"([^\"]*)\"");

	// The programme guide (channel list with what is on, and the banner after a channel change) is on unless the
	// header says #EXTM3U guide="off".
	boolean guide = true;
	final List<String> names = new ArrayList<>();
	final List<String> urls = new ArrayList<>();
	// The id of the channel at the Zapp backend (zapp-id="..." in its #EXTINF line), or null: no guide then.
	final List<String> zappIds = new ArrayList<>();
	// What is said when the channel is announced: spoken="..." of its #EXTINF line, else SpokenName of its name.
	final List<String> spoken = new ArrayList<>();
	// What can be said for a channel: its name and the alternative names of aliases="a;b" in its #EXTINF line.
	final List<String> phrases = new ArrayList<>();
	final List<Integer> owners = new ArrayList<>();
	// The internet address a tuner channel falls back to when the tuner cannot deliver it (fallback="..." in its
	// #EXTINF line), or null: the tuner channel then fails hard with no fallback.
	final List<String> fallbacks = new ArrayList<>();

	/** The scanned-channel display name a {@code tuner:} address carries, or null when url is not a tuner address. */
	static String tunerName(String url) {
		if (url == null || !url.startsWith(TUNER)) {
			return null;
		}
		return url.substring(TUNER.length()).trim();
	}

	/** The index of the channel with this name (case does not matter), or -1. */
	int indexOfName(String name) {
		for (int i = 0; i < names.size(); i++) {
			if (names.get(i).equalsIgnoreCase(name == null ? "" : name.trim())) return i;
		}
		return -1;
	}

	/** Must run before the first load: finds out whether the HDMI channel can exist on this device. */
	static void init(Context context) {
		try {
			((TvInputManager) context.getSystemService(Context.TV_INPUT_SERVICE)).getTvInputList();
			hdmiPresent = true;
		} catch (NullPointerException e) {
			// getTvInputList throws this when the system has no TV input manager service.
			hdmiPresent = false;
		}
	}

	/** A TV set (projector, TV box: the TV input framework is there), run with a remote; else a touch device. */
	static boolean tvDevice() {
		return hdmiPresent;
	}

	static File file() {
		return new File(Environment.getExternalStorageDirectory(), "playlist.m3u");
	}

	static Playlist load() {
		try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file()), "UTF-8"))) {
			return parse(r);
		} catch (IOException e) {
			// No playlist: the callers hand over to another launcher.
			return new Playlist();
		}
	}

	/** The channels of an M3U text. */
	static Playlist parse(BufferedReader r) throws IOException {
		Playlist playlist = new Playlist();
		{
			String line, name = null, aliases = null, zappId = null, said = null, fallback = null;
			boolean hidden = false, radioListed = false;
			while ((line = r.readLine()) != null) {
				line = line.replace("﻿", "").trim();
				// A playlist that places the radio channel (or hides it) decides where it is, and whether.
				if (line.equals(RADIO)) radioListed = true;
				if (line.startsWith("#EXTM3U")) {
					playlist.guide = !line.contains("guide=\"off\"");
				} else if (line.startsWith("#EXTINF")) {
					// The name follows the first comma after the attributes (quoted values may contain commas).
					int comma = line.indexOf(',', Math.max(line.lastIndexOf('"'), 0));
					name = comma < 0 ? null : line.substring(comma + 1).trim();
					Matcher m = ALIASES.matcher(line);
					aliases = m.find() ? m.group(1) : null;
					m = ZAPP_ID.matcher(line);
					zappId = m.find() && !m.group(1).isEmpty() ? m.group(1) : null;
					m = SPOKEN.matcher(line);
					said = m.find() && !m.group(1).trim().isEmpty() ? m.group(1).trim() : null;
					m = FALLBACK.matcher(line);
					fallback = m.find() && !m.group(1).trim().isEmpty() ? m.group(1).trim() : null;
					hidden = line.contains("hidden=\"yes\"");
				} else if (!line.isEmpty() && line.charAt(0) != '#' && (hidden || (!hdmiPresent && line.equals(HDMI)))) {
					// A channel hidden in the playlist (or HDMI without a TV input service) is not there at all: not zapped to,
					// not listed, not speakable.
					name = null;
					aliases = null;
					zappId = null;
					said = null;
					fallback = null;
					hidden = false;
				} else if (!line.isEmpty() && line.charAt(0) != '#') {
					playlist.add(line, name, zappId, said, aliases, fallback);
					name = null;
					aliases = null;
					zappId = null;
					said = null;
					fallback = null;
				}
			}
			if (!radioListed && !playlist.urls.isEmpty()) playlist.add(RADIO, RADIO_NAME, null, null, null, null);
		}
		return playlist;
	}

	private void add(String url, String name, String zappId, String said, String aliases, String fallback) {
		int index = urls.size();
		urls.add(url);
		zappIds.add(zappId);
		fallbacks.add(fallback);
		names.add(name == null || name.isEmpty() ? url : name);
		spoken.add(said != null ? said : SpokenName.of(names.get(index)));
		phrases.add(names.get(index));
		owners.add(index);
		if (aliases != null) {
			for (String alias : aliases.split(";")) {
				if (!alias.trim().isEmpty()) {
					phrases.add(alias.trim());
					owners.add(index);
				}
			}
		}
	}
}
