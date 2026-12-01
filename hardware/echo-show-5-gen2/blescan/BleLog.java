/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.os.Handler;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;

/**
 * A week of what was received, for questions like "which devices were here when": per device and minute how often
 * and how strong it was heard, and every distinct advertisement in runs: a run is one row with when it was first and
 * last heard, so that a value sent once (a scale after weighing) is kept, the repeats in between cost nothing, and
 * a device that stops sending or leaves ends its run. After GAP_S of silence the same advertisement starts a new
 * run. Collected in memory and written once a minute in one transaction, to spare the flash.
 *
 * Tables (times in Unix seconds, minute = time / 60):
 *   seen(minute, key, address, type, n, rssi_min, rssi_max, rssi_sum); type: see BleScan
 *   payload(key, address, hex, first, last, n, rssi_max), one row per run; rssi_max shows how close it came
 *   status(time, status)
 */
final class BleLog {
	private static final long FLUSH_MS = 60_000;
	private static final long KEEP_S = 7 * 24 * 3600;
	private static final long GAP_S = 300;
	/** Raised when the tables change; an older database is started anew (it holds a week at most). */
	private static final int VERSION = 4;
	/** Minutes without a sighting that end a session in sessions(). */
	private static final long SESSION_GAP_MIN = 5;

	private static final class Minute {
		final long minute;
		final String key;
		final String address;
		final int type;
		int n;
		int min = Integer.MAX_VALUE;
		int max = Integer.MIN_VALUE;
		long sum;

		Minute(long minute, String key, String address, int type) {
			this.minute = minute;
			this.key = key;
			this.address = address;
			this.type = type;
		}
	}

	private static final class Payload {
		final String key;
		final String address;
		final String hex;
		long first;
		long last;
		int n;
		int max = Integer.MIN_VALUE;

		Payload(String key, String address, String hex) {
			this.key = key;
			this.address = address;
			this.hex = hex;
		}
	}

	private final File file;
	private final Handler handler;
	private final Map<String, Minute> minutes = new HashMap<>();
	private final Map<String, Payload> payloads = new HashMap<>();
	private final Map<String, Long> statuses = new HashMap<>();
	private final Runnable flusher = new Runnable() {
		@Override
		public void run() {
			flush();
			handler.postDelayed(this, FLUSH_MS);
		}
	};
	private SQLiteDatabase db;
	private long pruned;

	BleLog(File file, Handler handler) {
		this.file = file;
		this.handler = handler;
	}

	void open() {
		db = SQLiteDatabase.openOrCreateDatabase(file, null);
		if (db.getVersion() != VERSION) {
			db.execSQL("DROP TABLE IF EXISTS seen");
			db.execSQL("DROP TABLE IF EXISTS payload");
			db.execSQL("DROP TABLE IF EXISTS status");
			db.setVersion(VERSION);
		}
		db.execSQL("CREATE TABLE IF NOT EXISTS seen (minute INTEGER, key TEXT, address TEXT, type INTEGER, n INTEGER,"
				+ " rssi_min INTEGER, rssi_max INTEGER, rssi_sum INTEGER, PRIMARY KEY (minute, key))");
		db.execSQL("CREATE TABLE IF NOT EXISTS payload (key TEXT, address TEXT, hex TEXT, first INTEGER,"
				+ " last INTEGER, n INTEGER, rssi_max INTEGER)");
		db.execSQL("CREATE INDEX IF NOT EXISTS payload_run ON payload (key, hex, last)");
		db.execSQL("CREATE TABLE IF NOT EXISTS status (time INTEGER, status TEXT)");
		db.execSQL("CREATE INDEX IF NOT EXISTS payload_last ON payload (last)");
		handler.postDelayed(flusher, FLUSH_MS);
	}

	void advertisement(String key, String address, int type, int rssi, String hex) {
		long now = System.currentTimeMillis() / 1000;
		String mk = now / 60 + " " + key;
		Minute m = minutes.get(mk);
		if (m == null) {
			m = new Minute(now / 60, key, address, type);
			minutes.put(mk, m);
		}
		m.n++;
		m.min = Math.min(m.min, rssi);
		m.max = Math.max(m.max, rssi);
		m.sum += rssi;
		String pk = key + " " + hex;
		Payload p = payloads.get(pk);
		if (p == null) {
			p = new Payload(key, address, hex);
			p.first = now;
			payloads.put(pk, p);
		}
		p.last = now;
		p.n++;
		p.max = Math.max(p.max, rssi);
	}

	void status(String s) {
		statuses.put(s, System.currentTimeMillis() / 1000);
	}

	/**
	 * Per device its sessions since the given time: runs of minutes with no gap longer than SESSION_GAP_MIN, with
	 * the strongest signal, the device's latest advertisement (the app decodes it), and the mean signal of the
	 * session's first two minutes, its last two minutes and the median of its minutes: whether a device faded in and
	 * out (moving) or appeared and vanished at full strength (switched).
	 */
	JSONArray sessions(long since) {
		flush();
		Map<String, String> latest = new HashMap<>();
		Cursor c = db.rawQuery("SELECT key, hex, max(last) FROM payload WHERE last >= ? GROUP BY key",
				new String[] {Long.toString(since)});
		try {
			while (c.moveToNext()) {
				latest.put(c.getString(0), c.getString(1));
			}
		} finally {
			c.close();
		}
		JSONArray out = new JSONArray();
		c = db.rawQuery("SELECT key, address, type, minute, n, rssi_max, rssi_sum FROM seen WHERE minute >= ?"
				+ " ORDER BY key, minute",
				new String[] {Long.toString(since / 60)});
		try {
			JSONArray run = null;
			String key = null;
			long end = 0;
			List<Integer> means = new ArrayList<>();
			while (c.moveToNext()) {
				long minute = c.getLong(3);
				if (run == null || !c.getString(0).equals(key) || minute - end > SESSION_GAP_MIN) {
					if (run != null) {
						out.put(close(run, end, means));
					}
					means.clear();
					key = c.getString(0);
					run = new JSONArray().put(key).put(c.getString(1)).put(c.getInt(2)).put(minute * 60).put(0)
							.put(c.getInt(5)).put(0).put(latest.containsKey(key) ? latest.get(key) : "");
				}
				run.put(5, Math.max(run.getInt(5), c.getInt(5)));
				run.put(6, run.getInt(6) + c.getInt(4));
				means.add(Math.round(c.getLong(6) / (float) c.getInt(4)));
				end = minute;
			}
			if (run != null) {
				out.put(close(run, end, means));
			}
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		} finally {
			c.close();
		}
		return out;
	}

	/** Per minute since the given time, how many devices were heard; minutes with none are missing. */
	JSONArray coverage(long since) {
		flush();
		JSONArray out = new JSONArray();
		Cursor c = db.rawQuery("SELECT minute, count(*) FROM seen WHERE minute >= ? GROUP BY minute ORDER BY minute",
				new String[] {Long.toString(since / 60)});
		try {
			while (c.moveToNext()) {
				out.put(new JSONArray().put(c.getLong(0)).put(c.getInt(1)));
			}
		} finally {
			c.close();
		}
		return out;
	}

	/** Every run of every distinct advertisement of the given keys, oldest first. */
	JSONArray payloads(JSONArray keys) throws JSONException {
		flush();
		JSONArray out = new JSONArray();
		for (int i = 0; i < keys.length(); i++) {
			Cursor c = db.rawQuery("SELECT key, hex, first, last, n, rssi_max FROM payload WHERE key = ? ORDER BY first",
					new String[] {keys.getString(i)});
			try {
				while (c.moveToNext()) {
					out.put(new JSONArray().put(c.getString(0)).put(c.getString(1)).put(c.getLong(2)).put(c.getLong(3))
							.put(c.getInt(4)).put(c.getInt(5)));
				}
			} finally {
				c.close();
			}
		}
		return out;
	}

	private static JSONArray close(JSONArray run, long endMinute, List<Integer> means) throws JSONException {
		int n = means.size();
		List<Integer> sorted = new ArrayList<>(means);
		Collections.sort(sorted);
		int first = n > 1 ? (means.get(0) + means.get(1)) / 2 : means.get(0);
		int last = n > 1 ? (means.get(n - 2) + means.get(n - 1)) / 2 : means.get(n - 1);
		return run.put(4, endMinute * 60 + 59).put(8, first).put(9, last).put(10, sorted.get(n / 2));
	}

	private void flush() {
		long now = System.currentTimeMillis() / 1000;
		db.beginTransaction();
		try {
			// Android 7's SQLite (3.9) has no upsert: update, and insert where nothing was there yet.
			SQLiteStatement seenUpdate = db.compileStatement("UPDATE seen SET n = n + ?, rssi_min = min(rssi_min, ?),"
					+ " rssi_max = max(rssi_max, ?), rssi_sum = rssi_sum + ? WHERE minute = ? AND key = ?");
			SQLiteStatement seenInsert = db.compileStatement("INSERT INTO seen VALUES (?, ?, ?, ?, ?, ?, ?, ?)");
			for (Minute m : minutes.values()) {
				seenUpdate.bindLong(1, m.n);
				seenUpdate.bindLong(2, m.min);
				seenUpdate.bindLong(3, m.max);
				seenUpdate.bindLong(4, m.sum);
				seenUpdate.bindLong(5, m.minute);
				seenUpdate.bindString(6, m.key);
				if (seenUpdate.executeUpdateDelete() == 0) {
					seenInsert.bindLong(1, m.minute);
					seenInsert.bindString(2, m.key);
					seenInsert.bindString(3, m.address);
					seenInsert.bindLong(4, m.type);
					seenInsert.bindLong(5, m.n);
					seenInsert.bindLong(6, m.min);
					seenInsert.bindLong(7, m.max);
					seenInsert.bindLong(8, m.sum);
					seenInsert.executeInsert();
				}
			}
			// Continues the run that was still going GAP_S before this minute's first sighting.
			SQLiteStatement payloadUpdate = db.compileStatement("UPDATE payload SET last = ?, n = n + ?, rssi_max = max(rssi_max, ?) WHERE rowid ="
					+ " (SELECT rowid FROM payload WHERE key = ? AND hex = ? AND last >= ? ORDER BY last DESC LIMIT 1)");
			SQLiteStatement payloadInsert = db.compileStatement("INSERT INTO payload VALUES (?, ?, ?, ?, ?, ?, ?)");
			for (Payload p : payloads.values()) {
				payloadUpdate.bindLong(1, p.last);
				payloadUpdate.bindLong(2, p.n);
				payloadUpdate.bindLong(3, p.max);
				payloadUpdate.bindString(4, p.key);
				payloadUpdate.bindString(5, p.hex);
				payloadUpdate.bindLong(6, p.first - GAP_S);
				if (payloadUpdate.executeUpdateDelete() == 0) {
					payloadInsert.bindString(1, p.key);
					payloadInsert.bindString(2, p.address);
					payloadInsert.bindString(3, p.hex);
					payloadInsert.bindLong(4, p.first);
					payloadInsert.bindLong(5, p.last);
					payloadInsert.bindLong(6, p.n);
					payloadInsert.bindLong(7, p.max);
					payloadInsert.executeInsert();
				}
			}
			SQLiteStatement status = db.compileStatement("INSERT INTO status VALUES (?, ?)");
			for (Map.Entry<String, Long> e : statuses.entrySet()) {
				status.bindLong(1, e.getValue());
				status.bindString(2, e.getKey());
				status.executeInsert();
			}
			if (now - pruned > 3600) {
				db.execSQL("DELETE FROM seen WHERE minute < ?", new Object[] {(now - KEEP_S) / 60});
				db.execSQL("DELETE FROM payload WHERE last < ?", new Object[] {now - KEEP_S});
				db.execSQL("DELETE FROM status WHERE time < ?", new Object[] {now - KEEP_S});
				pruned = now;
			}
			db.setTransactionSuccessful();
		} finally {
			db.endTransaction();
		}
		minutes.clear();
		payloads.clear();
		statuses.clear();
	}
}
