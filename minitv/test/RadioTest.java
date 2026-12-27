/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitv;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import org.json.JSONObject;

/** Run with test.sh (org.json from the Android jar). The answers are shortened real ones of TuneIn. */
public class RadioTest {
	static int failures;

	static void check(String what, boolean ok) {
		System.out.println((ok ? "ok   " : "FAIL ") + what);
		if (!ok) failures++;
	}

	static JSONObject station(String id, long followers, boolean canPlay) throws Exception {
		return new JSONObject().put("GuideId", id).put("Type", "Station").put("Title", id).put("Image", "https://x/" + id + ".png")
				.put("Actions", new JSONObject().put("Play", new JSONObject().put("CanPlay", canPlay))
						.put("Follow", new JSONObject().put("FollowerCount", followers)));
	}

	public static void main(String[] args) throws Exception {
		org.json.JSONArray children = new org.json.JSONArray();
		for (int i = 0; i < 20; i++) children.put(station("s" + i, i * 10, i != 19));
		JSONObject local = new JSONObject().put("Items", new org.json.JSONArray()
				.put(new JSONObject().put("Children", children))
				.put(new JSONObject().put("Children", new org.json.JSONArray().put(new JSONObject().put("Type", "Category")))));
		List<Radio.Item> stations = Radio.parseLocal(local);
		check("local: twelve stations", stations.size() == 12);
		check("local: most followed first, unplayable left out", stations.get(0).id.equals("s18") && stations.get(11).id.equals("s7"));

		JSONObject page = new JSONObject("{\"body\":[{\"text\":\"Local\",\"children\":["
				+ "{\"type\":\"audio\",\"item\":\"station\",\"guide_id\":\"s1\",\"text\":\"One\",\"image\":\"http://c/s1/images/logoq.png?t=1\"},"
				+ "{\"type\":\"link\",\"key\":\"nextStations\",\"text\":\"More\",\"URL\":\"http://opml.radiotime.com/Browse.ashx?offset=26&id=c1\"}]},"
				+ "{\"text\":\"Shows\",\"children\":[{\"type\":\"link\",\"item\":\"show\",\"guide_id\":\"p1\",\"URL\":\"http://opml.radiotime.com/Browse.ashx?c=pbrowse&id=p1\"},"
				+ "{\"type\":\"link\",\"guide_id\":\"p2\",\"URL\":\"http://opml.radiotime.com/Tune.ashx?c=pbrowse&id=p2\"}]},"
				+ "{\"type\":\"link\",\"key\":\"podcast\",\"URL\":\"http://opml.radiotime.com/Browse.ashx?c=podcast\"},"
				+ "{\"type\":\"link\",\"guide_id\":\"r101217\",\"text\":\"Europe\",\"URL\":\"http://opml.radiotime.com/Browse.ashx?id=r101217\"}]}");
		List<Radio.Item> items = Radio.parseOpml(page);
		check("opml: station, more, Europe; no shows, no podcasts", items.size() == 3 && items.get(0).isStation()
				&& items.get(1).id.equals("nextStations") && items.get(2).id.equals("r101217"));
		check("opml: the big logo", items.get(0).logo.equals("http://c/s1/images/logod.png?t=1"));

		check("stream: placeholder skipped", Radio.parseStream(new JSONObject("{\"body\":[{\"url\":\"http://x/notcompatible.enUS.mp3\"},"
				+ "{\"url\":\"https://stream/one\"}]}")).equals("https://stream/one"));

		File dir = Files.createTempDirectory("radiotest").toFile();
		long now = System.currentTimeMillis();
		for (int i = 0; i < 6; i++) {
			File f = new File(dir, "f" + i);
			write(f, 100);
			f.setLastModified(now - (6 - i) * 60000L);
		}
		// f0 is the oldest; f1 was used just now.
		new File(dir, "f1").setLastModified(now);
		Radio.trim(dir, 600, 400);
		check("trim: nothing under the limit", dir.list().length == 6);
		write(new File(dir, "f6"), 100);
		Radio.trim(dir, 600, 400);
		check("trim: down to the keep size, least recently used first",
				dir.list().length == 4 && !new File(dir, "f0").exists() && !new File(dir, "f2").exists()
						&& !new File(dir, "f3").exists() && new File(dir, "f1").exists());
		for (File f : dir.listFiles()) f.delete();
		dir.delete();

		// What MQTT tells about the stations with a heart, and which of them a command means.
		java.util.List<Radio.Item> hearts = new java.util.ArrayList<>();
		hearts.add(new Radio.Item("s1", "One FM", "http://logo.invalid/1.png", null));
		hearts.add(new Radio.Item("s2", "Two \"Live\"", "", null));
		check("stations: id and name of each, in order, nothing else",
				Radio.stationsJson(hearts).equals("[{\"id\":\"s1\",\"name\":\"One FM\"},{\"id\":\"s2\",\"name\":\"Two \\\"Live\\\"\"}]"));
		check("stations: none is an empty list", Radio.stationsJson(new java.util.ArrayList<>()).equals("[]"));
		check("station: found by its id", Radio.station(hearts, "s2") == hearts.get(1));
		check("station: found by its name, any case", Radio.station(hearts, " one fm ") == hearts.get(0));
		check("station: an id wins over a name", Radio.station(hearts, "s1") == hearts.get(0));
		check("station: unknown is none", Radio.station(hearts, "s3") == null && Radio.station(hearts, "") == null);

		System.out.println(failures == 0 ? "all passed" : failures + " failed");
		if (failures > 0) System.exit(1);
	}

	static void write(File f, int size) throws IOException {
		try (FileOutputStream out = new FileOutputStream(f)) {
			out.write(new byte[size]);
		}
	}
}
