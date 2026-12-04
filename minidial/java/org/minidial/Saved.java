/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

package org.minidial;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Conferences saved to be called again (a weekly meeting), in a file of the app's own. */
final class Saved {
	static final class Entry {
		/** When it was saved, in milliseconds: also its identity. */
		final long id;
		final String name;
		/** The number chosen when it was saved. */
		final String number;
		final Invitation invitation;

		Entry(long id, String name, String number, Invitation invitation) {
			this.id = id;
			this.name = name;
			this.number = number;
			this.invitation = invitation;
		}

		/** The chosen number of the invitation, or null if it has none. */
		Invitation.Phone phone() {
			for (Invitation.Phone p : invitation.phones) {
				if (p.number.equals(number)) {
					return p;
				}
			}
			return null;
		}
	}

	private Saved() {
	}

	private static File file(Context c) {
		return new File(c.getFilesDir(), "conferences.json");
	}

	/** The saved conferences, newest first. */
	static List<Entry> load(Context c) throws IOException {
		File f = file(c);
		if (!f.isFile()) {
			return new ArrayList<>();
		}
		try {
			return fromJson(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
		} catch (JSONException e) {
			throw new IOException("conferences.json: " + e.getMessage(), e);
		}
	}

	static void add(Context c, Entry e) throws IOException {
		List<Entry> list = load(c);
		list.add(0, e);
		store(c, list);
	}

	static void delete(Context c, long id) throws IOException {
		List<Entry> list = load(c);
		list.removeIf(e -> e.id == id);
		store(c, list);
	}

	/** Written to a new file that then replaces the old one: a crash midway never loses the list. */
	private static void store(Context c, List<Entry> list) throws IOException {
		File f = file(c);
		File part = new File(f.getPath() + ".part");
		try (FileOutputStream out = new FileOutputStream(part)) {
			out.write(toJson(list).getBytes(StandardCharsets.UTF_8));
			out.getFD().sync();
		} catch (JSONException e) {
			throw new IOException(e);
		}
		if (!part.renameTo(f)) {
			throw new IOException("cannot write " + f);
		}
	}

	static String toJson(List<Entry> list) throws JSONException {
		JSONArray a = new JSONArray();
		for (Entry e : list) {
			JSONArray phones = new JSONArray();
			for (Invitation.Phone p : e.invitation.phones) {
				JSONObject o = new JSONObject().put("number", p.number).put("label", p.label).put("tollFree", p.tollFree);
				if (p.oneTap != null) {
					o.put("oneTap", p.oneTap);
				}
				phones.put(o);
			}
			JSONArray codes = new JSONArray();
			for (Invitation.Code k : e.invitation.codes) {
				codes.put(new JSONObject().put("kind", k.kind.name()).put("digits", k.digits).put("rank", k.rank));
			}
			a.put(new JSONObject().put("id", e.id).put("name", e.name).put("number", e.number)
					.put("vendor", e.invitation.vendor.name()).put("phones", phones).put("codes", codes));
		}
		return a.toString(1);
	}

	static List<Entry> fromJson(String json) throws JSONException {
		List<Entry> list = new ArrayList<>();
		if (json.trim().isEmpty()) {
			return list;
		}
		JSONArray a = new JSONArray(json);
		for (int i = 0; i < a.length(); i++) {
			JSONObject o = a.getJSONObject(i);
			List<Invitation.Phone> phones = new ArrayList<>();
			JSONArray ps = o.getJSONArray("phones");
			for (int k = 0; k < ps.length(); k++) {
				JSONObject p = ps.getJSONObject(k);
				phones.add(new Invitation.Phone(p.getString("number"), p.getString("label"), p.getBoolean("tollFree"),
						p.has("oneTap") ? p.getString("oneTap") : null));
			}
			List<Invitation.Code> codes = new ArrayList<>();
			JSONArray cs = o.getJSONArray("codes");
			for (int k = 0; k < cs.length(); k++) {
				JSONObject c = cs.getJSONObject(k);
				codes.add(new Invitation.Code(Invitation.Kind.valueOf(c.getString("kind")), c.getString("digits"),
						c.getInt("rank")));
			}
			list.add(new Entry(o.getLong("id"), o.getString("name"), o.getString("number"),
					Invitation.of(Invitation.Vendor.valueOf(o.getString("vendor")), phones, codes)));
		}
		return list;
	}
}
