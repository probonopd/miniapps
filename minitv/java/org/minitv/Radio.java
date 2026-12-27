/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitv;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * TuneIn's radio directory: the stations near this device (found by the address it is seen from), the menu of
 * categories (music genres, talk, sports, places, languages) and the pages below it, and the streams of the stations.
 * See https://tunein-api.corehacked.com for the OPML API.
 */
final class Radio {
	// Pages that are not an OPML address: the stations near this device, the hearts, the rest of the categories and
	// the search (both shown by RadioView).
	static final String LOCAL_KEY = "local", FAVORITES = "favorites", MORE = "more", SEARCH = "search",
			SETTINGS = "settings";
	static final String MUSIC = "http://opml.radiotime.com/Browse.ashx?c=music";
	static final String COUNTRIES = "http://opml.radiotime.com/Browse.ashx?id=r0";
	private static final int LOCAL_STATIONS = 12;
	private static final String FORMATS = "mp3,aac,hls";
	// The OPML list of local stations (Browse.ashx?c=local) is alphabetical and has no popularity; this one carries the
	// number of followers, so that the best known stations come first instead of "1 Oldies" and "2010er".
	private static final String LOCAL = "https://api.tunein.com/categories/local?formats=" + FORMATS
			+ "&partnerId=RadioTime&version=4.6&itemUrlScheme=secure";
	private static final String OPML = "https://opml.radiotime.com/";
	private static final int TIMEOUT_MS = 8000;
	// The logos on disk: what was used least recently goes first once they take more than CACHE_MAX, down to
	// CACHE_KEEP, so that a full cache is not trimmed again at every new logo. A logo's address carries its version
	// (?t=...), so a changed logo is a new file and the old one ages out.
	static final long CACHE_MAX = 50L << 20, CACHE_KEEP = 40L << 20;
	private static File cache;

	/** A station (plays) or a link to another page of the directory (opens). */
	static final class Item {
		final String id;
		final String name;
		final String logo;
		// The page a link opens (an OPML address, or LOCAL_KEY); null for a station.
		final String link;
		volatile Bitmap bitmap;

		Item(String id, String name, String logo, String link) {
			this.id = id;
			this.name = name;
			this.logo = logo;
			this.link = link;
		}

		boolean isStation() {
			return link == null;
		}
	}

	/** The stations for MQTT (radio/stations): id and name of each, in their order. */
	static String stationsJson(List<Item> stations) {
		JSONArray a = new JSONArray();
		try {
			for (Item s : stations) a.put(new JSONObject().put("id", s.id).put("name", s.name));
		} catch (JSONException e) {
			// put only throws for numbers that are not finite.
			throw new IllegalStateException(e);
		}
		return a.toString();
	}

	/** The station a command means: by its id, else by its name in any case; null when it is none of them. */
	static Item station(List<Item> stations, String idOrName) {
		String wanted = idOrName == null ? "" : idOrName.trim();
		for (Item s : stations) {
			if (s.id.equals(wanted)) return s;
		}
		for (Item s : stations) {
			if (!wanted.isEmpty() && s.name.equalsIgnoreCase(wanted)) return s;
		}
		return null;
	}

	interface Callback<T> {
		/** On a background thread; null when it did not work (the reason is in the log, the caller reports it). */
		void done(T result);
	}

	private Radio() {
	}

	static synchronized void init(File cacheDir) {
		cache = new File(cacheDir, "radio-logos");
		if (!cache.isDirectory() && !cache.mkdirs()) Log.w("minitv", "radio: cannot create " + cache);
	}

	/**
	 * The categories of the directory's top level that have no tab (local, music and places have one), in the language
	 * of the device; podcasts are left out: they are not radio.
	 */
	private static List<Item> more() throws IOException, JSONException {
		List<Item> more = new ArrayList<>();
		for (Item i : parseOpml(new JSONObject(get(opml(OPML + "Browse.ashx"))))) {
			if (i.isStation() || i.id.equals(LOCAL_KEY) || i.id.equals("music") || i.id.equals("location")
					|| i.id.equals("podcast")) continue;
			more.add(i);
		}
		return more;
	}

	/** The OPML address of the stations whose name has this text. */
	static String search(String query) {
		try {
			return OPML + "Search.ashx?types=station&query=" + URLEncoder.encode(query, "UTF-8");
		} catch (java.io.UnsupportedEncodingException e) {
			// Every Java has UTF-8.
			throw new IllegalStateException(e);
		}
	}

	/**
	 * The stations and links of a page: LOCAL_KEY for the most followed local stations, MORE for the other categories,
	 * else an OPML address.
	 */
	static void page(String link, Callback<List<Item>> callback) {
		run("radio-page", callback, () -> {
			if (LOCAL_KEY.equals(link)) return parseLocal(new JSONObject(get(LOCAL)));
			if (MORE.equals(link)) return more();
			List<Item> items = parseOpml(new JSONObject(get(opml(link))));
			// A search answers with artists first, whose pages only lead further: someone searching wants a station.
			if (link.contains("/Search.ashx")) {
				List<Item> stations = new ArrayList<>();
				for (Item i : items) {
					if (i.isStation()) stations.add(i);
				}
				return stations;
			}
			return items;
		});
	}

	/** Loads the logos one by one, each followed by loaded; ends early when stillWanted says so. */
	static void logos(List<Item> items, Runnable loaded, Wanted stillWanted) {
		new Thread(() -> {
			for (Item i : items) {
				if (!stillWanted.still()) return;
				if (i.logo == null || i.logo.isEmpty() || i.bitmap != null) continue;
				try {
					byte[] data = logo(i.logo);
					i.bitmap = BitmapFactory.decodeByteArray(data, 0, data.length);
					loaded.run();
				} catch (IOException e) {
					// The tile shows the name instead.
					Log.w("minitv", "radio: no logo for " + i.id + ": " + e);
				}
			}
		}, "radio-logos").start();
	}

	/** A logo from the cache (marked as used now), else from the network into the cache. */
	private static byte[] logo(String url) throws IOException {
		File file = new File(cache, sha1(url));
		if (file.isFile()) {
			file.setLastModified(System.currentTimeMillis());
			try (InputStream in = new FileInputStream(file)) {
				return readAll(in);
			}
		}
		byte[] data = bytes(url);
		// Written beside and renamed, so that a logo loaded by two pages at once is never read half written.
		File temp = File.createTempFile("logo", ".tmp", cache);
		try (FileOutputStream out = new FileOutputStream(temp)) {
			out.write(data);
		}
		if (!temp.renameTo(file)) temp.delete();
		trim(cache, CACHE_MAX, CACHE_KEEP);
		return data;
	}

	/** Deletes the least recently used files of dir down to keep bytes, when they take more than max. */
	static synchronized void trim(File dir, long max, long keep) {
		File[] files = dir.listFiles();
		if (files == null) return;
		long total = 0;
		for (File f : files) total += f.length();
		if (total <= max) return;
		Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
		for (File f : files) {
			if (total <= keep) break;
			long size = f.length();
			if (f.delete()) total -= size;
		}
	}

	private static String sha1(String text) {
		try {
			StringBuilder hex = new StringBuilder();
			for (byte b : MessageDigest.getInstance("SHA-1").digest(text.getBytes(StandardCharsets.UTF_8))) {
				hex.append(String.format("%02x", b));
			}
			return hex.toString();
		} catch (NoSuchAlgorithmException e) {
			// Every Java has SHA-1.
			throw new IllegalStateException(e);
		}
	}

	/** The address of the stream of a station: the first that TuneIn lists, which is its preferred one. */
	static void stream(String id, Callback<String> callback) {
		run("radio-tune", callback, () -> parseStream(new JSONObject(get(opml(OPML + "Tune.ashx?id="
				+ URLEncoder.encode(id, "UTF-8"))))));
	}

	// java.util.function is not there before Android 7.
	interface Wanted {
		boolean still();
	}

	private interface Fetch<T> {
		T get() throws IOException, JSONException;
	}

	private static <T> void run(String name, Callback<T> callback, Fetch<T> fetch) {
		new Thread(() -> {
			T result;
			try {
				result = fetch.get();
			} catch (IOException | JSONException e) {
				Log.w("minitv", name + ": " + e);
				result = null;
			}
			callback.done(result);
		}, name).start();
	}

	/** An OPML address as JSON, over https, with the formats this player plays and in the language of the device. */
	private static String opml(String url) {
		String u = url.replaceFirst("^http:", "https:");
		return u + (u.contains("?") ? "&" : "?") + "render=json&formats=" + FORMATS + "&locale="
				+ Locale.getDefault().getLanguage();
	}

	static List<Item> parseLocal(JSONObject answer) throws JSONException {
		List<JSONObject> found = new ArrayList<>();
		JSONArray items = answer.getJSONArray("Items");
		for (int i = 0; i < items.length(); i++) {
			JSONArray children = items.getJSONObject(i).optJSONArray("Children");
			if (children == null) continue;
			for (int j = 0; j < children.length(); j++) {
				JSONObject c = children.getJSONObject(j);
				JSONObject actions = c.optJSONObject("Actions");
				JSONObject play = actions == null ? null : actions.optJSONObject("Play");
				if (!"Station".equals(c.optString("Type")) || play == null || !play.optBoolean("CanPlay")
						|| play.optBoolean("SubscriptionRequired")) continue;
				found.add(c);
			}
		}
		Collections.sort(found, (a, b) -> Long.compare(followers(b), followers(a)));
		List<Item> stations = new ArrayList<>();
		for (JSONObject c : found.subList(0, Math.min(LOCAL_STATIONS, found.size()))) {
			stations.add(new Item(c.getString("GuideId"), c.optString("Title"), c.optString("Image"), null));
		}
		return stations;
	}

	private static long followers(JSONObject station) {
		// Only stations with Actions are sorted (see parseLocal).
		JSONObject follow = station.optJSONObject("Actions").optJSONObject("Follow");
		return follow == null ? 0 : follow.optLong("FollowerCount");
	}

	/**
	 * The stations and links of an OPML page, its sections flattened in order. Shows, topics and podcasts (which play
	 * recordings, not a live stream) are left out.
	 */
	static List<Item> parseOpml(JSONObject answer) throws JSONException {
		List<Item> items = new ArrayList<>();
		addOutlines(answer.getJSONArray("body"), items);
		return items;
	}

	private static void addOutlines(JSONArray outlines, List<Item> items) throws JSONException {
		for (int i = 0; i < outlines.length(); i++) {
			JSONObject o = outlines.getJSONObject(i);
			String type = o.optString("type"), url = o.optString("URL");
			if ("audio".equals(type) && "station".equals(o.optString("item"))) {
				// logoq is 145 pixels square; the same logo is there as logod with 300.
				items.add(new Item(o.getString("guide_id"), o.optString("text"),
						o.optString("image").replace("/logoq.", "/logod."), null));
			} else if ("link".equals(type) && url.contains("/Browse.ashx") && !url.contains("c=podcast")
					&& !"show".equals(o.optString("item"))) {
				items.add(new Item(o.optString("key", o.optString("guide_id", url)), o.optString("text"), null, url));
			}
			JSONArray children = o.optJSONArray("children");
			if (children != null) addOutlines(children, items);
		}
	}

	static String parseStream(JSONObject answer) throws JSONException {
		JSONArray body = answer.getJSONArray("body");
		for (int i = 0; i < body.length(); i++) {
			String url = body.getJSONObject(i).optString("url");
			// TuneIn answers with a placeholder address when it has no stream this client can play.
			if (!url.isEmpty() && !url.contains("notcompatible")) return url;
		}
		throw new JSONException("no stream in the answer");
	}

	private static String get(String url) throws IOException {
		return new String(bytes(url), StandardCharsets.UTF_8);
	}

	private static byte[] bytes(String url) throws IOException {
		HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
		c.setConnectTimeout(TIMEOUT_MS);
		c.setReadTimeout(TIMEOUT_MS);
		try (InputStream in = c.getInputStream()) {
			if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode() + " for " + url);
			return readAll(in);
		} finally {
			c.disconnect();
		}
	}

	private static byte[] readAll(InputStream in) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] buffer = new byte[16384];
		for (int n; (n = in.read(buffer)) > 0;) out.write(buffer, 0, n);
		return out.toByteArray();
	}
}
