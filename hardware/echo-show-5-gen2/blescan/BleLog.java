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
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONException;

/**
 * A week of what was received, for questions like "which devices were here when": per device and minute how often
 * and how strong it was heard, and every distinct advertisement in runs: a run is one row with when it was first and
 * last heard, so that a value sent once (a scale after weighing) is kept, the repeats in between cost nothing, and
 * a device that stops sending or leaves ends its run. After GAP_S of silence the same advertisement starts a new
 * run.
 *
 * Written so as to spare the flash (the Echo's eMMC cannot be replaced):
 * <ul>
 * <li>once every FLUSH_MS, in one transaction; only finished minutes, so a minute's row is written once;</li>
 * <li>a run is written once, when it has ended (GAP_S of silence), not updated every minute; a run that goes on
 * longer is saved every CHECKPOINT_S, so that a crash loses at most that much of it;</li>
 * <li>with a write-ahead log (appending, no copy of every changed page into a journal) and synchronous=NORMAL;</li>
 * <li>with one index on payload (key, for the details of a device) instead of two that every update rewrote.</li>
 * </ul>
 * A query (the app asks once a minute while it is open) sees what is still only in memory: it is written inside a
 * transaction that is rolled back, so the flash does not see it. flushNow() writes everything at once, for a
 * shutdown and before a planned stop. A crash or a power cut loses at most FLUSH_MS; the app's coverage counts
 * those minutes as not listened.
 *
 * Tables (times in Unix seconds, minute = time / 60):
 *   seen(minute, key, address, type, n, rssi_min, rssi_max, rssi_sum); type: see BleScan
 *   payload(key, address, hex, first, last, n, rssi_max), one row per run; rssi_max shows how close it came
 *   status(time, status)
 *   weighins(scale_time, time, member, user_type, weight, flag): what a Xiaomi S200 stored (S200), weight in
 *   0.01 kg, time the real one (derived while the scale's clock is not set); every connection reads all the scale
 *   still holds, so the key keeps each once; written at once and never pruned: the owner's weight history, a few
 *   bytes a day, to be read out any time (BLE.md)
 *   scalebattery(time, state): the S200's battery as it reports it in each session, raw (0 enough, 1 low, 2 very
 *   low); kept like the weigh-ins, to see how its batteries go down over months
 */
final class BleLog {
	private static final long FLUSH_MS = 15 * 60_000;
	private static final long KEEP_S = 7 * 24 * 3600;
	private static final long GAP_S = 300;
	private static final long CHECKPOINT_S = 3600;
	private static final long PRUNE_S = 3600;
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
		/** The row once written (checkpoint), else -1. */
		long row = -1;
		long saved;

		Payload(String key, String address, String hex) {
			this.key = key;
			this.address = address;
			this.hex = hex;
		}
	}

	private final File file;
	private final Handler handler;
	private final Map<String, Minute> minutes = new HashMap<>();
	/** Open runs, by key and advertisement. */
	private final Map<String, Payload> runs = new HashMap<>();
	private final List<long[]> statusTimes = new ArrayList<>();
	private final List<String> statusTexts = new ArrayList<>();
	/** Runs that ended between writes, waiting for the next one. */
	private final List<Payload> ended = new ArrayList<>();
	private final Runnable flusher = new Runnable() {
		@Override
		public void run() {
			write(false);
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
		db.enableWriteAheadLogging();
		// With a write-ahead log, NORMAL loses nothing on a crash of this process, only possibly the last
		// transaction on a power cut, and saves a flush to the flash per transaction.
		db.rawQuery("PRAGMA synchronous = NORMAL", null).close();
		db.execSQL("CREATE TABLE IF NOT EXISTS seen (minute INTEGER, key TEXT, address TEXT, type INTEGER, n INTEGER,"
				+ " rssi_min INTEGER, rssi_max INTEGER, rssi_sum INTEGER, PRIMARY KEY (minute, key))");
		db.execSQL("CREATE TABLE IF NOT EXISTS payload (key TEXT, address TEXT, hex TEXT, first INTEGER,"
				+ " last INTEGER, n INTEGER, rssi_max INTEGER)");
		db.execSQL("CREATE TABLE IF NOT EXISTS status (time INTEGER, status TEXT)");
		// scale_time: the scale's own clock, the key that keeps each record once however often it is read (time may
		// be derived from it, differently each session; see S200.realTimes).
		db.execSQL("CREATE TABLE IF NOT EXISTS weighins (scale_time INTEGER, time INTEGER, member INTEGER,"
				+ " user_type INTEGER, weight INTEGER, flag INTEGER, PRIMARY KEY (scale_time, member, weight))");
		// Earlier names of it, from 2026-12-04: weighin (keyed on the scale's time as if it were real, test rows
		// only) and weighin2 (this layout, whose rows move over).
		db.execSQL("CREATE TABLE IF NOT EXISTS scalebattery (time INTEGER, state INTEGER)");
		db.execSQL("DROP TABLE IF EXISTS weighin");
		Cursor old = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'weighin2'", null);
		boolean move = old.moveToFirst();
		old.close();
		if (move) {
			db.execSQL("INSERT OR IGNORE INTO weighins SELECT * FROM weighin2");
			db.execSQL("DROP TABLE weighin2");
		}
		// The indexes of the earlier layout were rewritten by every run update; one on key serves the details.
		db.execSQL("DROP INDEX IF EXISTS payload_run");
		db.execSQL("DROP INDEX IF EXISTS payload_last");
		db.execSQL("CREATE INDEX IF NOT EXISTS payload_key ON payload (key)");
		// Copies left from a clock set before this code ran.
		mergeClockSet();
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
		Payload p = runs.get(pk);
		if (p != null && now - p.last > GAP_S) {
			// The old run ended unseen between two writes: it is written with the next one; a new one starts.
			ended.add(p);
			p = null;
		}
		if (p == null) {
			p = new Payload(key, address, hex);
			p.first = now;
			p.saved = now;
			runs.put(pk, p);
		}
		p.last = now;
		p.n++;
		p.max = Math.max(p.max, rssi);
	}


	void status(String s) {
		statusTimes.add(new long[] {System.currentTimeMillis() / 1000});
		statusTexts.add(s);
	}

	/** Everything to the flash now: before a shutdown or a planned stop. */
	void flushNow() {
		write(true);
	}

	/**
	 * Writes in one transaction: finished minutes (all with everything), ended runs, runs due for a checkpoint
	 * (all open runs with everything), statuses, and once an hour the pruning. preview: write all of it but roll it
	 * back, for a query to see the latest without the flash seeing it.
	 */
	private void write(boolean everything) {
		write(everything, false);
	}

	private void write(boolean everything, boolean preview) {
		long now = System.currentTimeMillis() / 1000;
		long thisMinute = now / 60;
		db.beginTransaction();
		try {
			SQLiteStatement seenInsert = db.compileStatement("INSERT OR REPLACE INTO seen VALUES (?, ?, ?, ?, ?, ?, ?, ?)");
			List<String> written = new ArrayList<>();
			for (Map.Entry<String, Minute> e : minutes.entrySet()) {
				Minute m = e.getValue();
				if (m.minute >= thisMinute && !everything && !preview) {
					continue;
				}
				seenInsert.bindLong(1, m.minute);
				seenInsert.bindString(2, m.key);
				seenInsert.bindString(3, m.address);
				seenInsert.bindLong(4, m.type);
				seenInsert.bindLong(5, m.n);
				seenInsert.bindLong(6, m.min);
				seenInsert.bindLong(7, m.max);
				seenInsert.bindLong(8, m.sum);
				seenInsert.executeInsert();
				written.add(e.getKey());
			}
			SQLiteStatement insert = db.compileStatement("INSERT INTO payload VALUES (?, ?, ?, ?, ?, ?, ?)");
			SQLiteStatement update = db.compileStatement(
					"UPDATE payload SET last = ?, n = ?, rssi_max = ? WHERE rowid = ?");
			List<Payload> done = new ArrayList<>(ended);
			for (Iterator<Payload> i = runs.values().iterator(); i.hasNext();) {
				Payload p = i.next();
				boolean over = now - p.last > GAP_S;
				boolean due = now - p.saved >= CHECKPOINT_S;
				if (over || due || everything || preview) {
					long row = save(p, insert, update);
					if (!preview) {
						p.row = row;
						p.saved = now;
						if (over) {
							i.remove();
						}
					}
				}
			}
			for (Payload p : done) {
				save(p, insert, update);
			}
			SQLiteStatement status = db.compileStatement("INSERT INTO status VALUES (?, ?)");
			for (int i = 0; i < statusTimes.size(); i++) {
				status.bindLong(1, statusTimes.get(i)[0]);
				status.bindString(2, statusTexts.get(i));
				status.executeInsert();
			}
			if (preview) {
				// Rolled back: the flash sees nothing of it.
				return;
			}
			if (now - pruned > PRUNE_S) {
				db.execSQL("DELETE FROM seen WHERE minute < ?", new Object[] {(now - KEEP_S) / 60});
				db.execSQL("DELETE FROM payload WHERE last < ?", new Object[] {now - KEEP_S});
				db.execSQL("DELETE FROM status WHERE time < ?", new Object[] {now - KEEP_S});
				pruned = now;
			}
			db.setTransactionSuccessful();
			for (String k : written) {
				// The current minute stays: it goes on, and the next write replaces its row with the full counts.
				if (minutes.get(k).minute < thisMinute) {
					minutes.remove(k);
				}
			}
			ended.removeAll(done);
			statusTimes.clear();
			statusTexts.clear();
		} finally {
			db.endTransaction();
		}
	}

	/** A run as a row: inserted the first time, updated after a checkpoint. Returns its row. */
	private static long save(Payload p, SQLiteStatement insert, SQLiteStatement update) {
		if (p.row >= 0) {
			update.bindLong(1, p.last);
			update.bindLong(2, p.n);
			update.bindLong(3, p.max);
			update.bindLong(4, p.row);
			update.executeUpdateDelete();
			return p.row;
		}
		insert.bindString(1, p.key);
		insert.bindString(2, p.address);
		insert.bindString(3, p.hex);
		insert.bindLong(4, p.first);
		insert.bindLong(5, p.last);
		insert.bindLong(6, p.n);
		insert.bindLong(7, p.max);
		return insert.executeInsert();
	}

	/** Runs a query on the log as it would be if everything in memory were written, without writing it. */
	private interface Query<T> {
		T run() throws JSONException;
	}

	private <T> T withPending(Query<T> q) throws JSONException {
		db.beginTransaction();
		try {
			write(false, true);
			return q.run();
		} finally {
			// Never successful: rolled back.
			db.endTransaction();
		}
	}

	/**
	 * Per device its sessions since the given time: runs of minutes with no gap longer than SESSION_GAP_MIN, with
	 * the strongest signal, the device's latest advertisement (the app decodes it), and the mean signal of the
	 * session's first two minutes, its last two minutes and the median of its minutes: whether a device faded in and
	 * out (moving) or appeared and vanished at full strength (switched).
	 */
	JSONArray sessions(final long since) throws JSONException {
		return withPending(new Query<JSONArray>() {
			@Override
			public JSONArray run() throws JSONException {
				return sessionsNow(since);
			}
		});
	}

	private JSONArray sessionsNow(long since) throws JSONException {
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
		} finally {
			c.close();
		}
		return out;
	}

	/** Stores weigh-ins read from the scale; ones already stored stay as they are. Returns the new ones. */
	List<S200.WeighIn> weighIns(List<S200.WeighIn> records) {
		List<S200.WeighIn> added = new ArrayList<>();
		db.beginTransaction();
		try {
			SQLiteStatement insert = db.compileStatement("INSERT OR IGNORE INTO weighins VALUES (?, ?, ?, ?, ?, ?)");
			for (S200.WeighIn w : records) {
				insert.bindLong(1, w.scaleTime);
				insert.bindLong(2, w.time);
				insert.bindLong(3, w.member);
				insert.bindLong(4, w.userType);
				insert.bindLong(5, w.weight);
				insert.bindLong(6, w.flag);
				if (insert.executeInsert() != -1) {
					added.add(w);
				}
			}
			mergeClockSet();
			db.setTransactionSuccessful();
		} finally {
			db.endTransaction();
		}
		return added;
	}

	/**
	 * When its clock is set, the scale moves its stored weigh-ins to the new clock (seen 2026-12-04): each one read
	 * before with its old time comes again with the real one. All moved by the same amount, which pairs them: the
	 * most common difference between a real and an old time of the same member and weight. The old copy goes.
	 */
	private void mergeClockSet() {
		Map<Long, Integer> differences = new HashMap<>();
		Cursor c = db.rawQuery("SELECT n.scale_time - o.scale_time FROM weighins n JOIN weighins o"
				+ " ON n.member = o.member AND n.weight = o.weight WHERE n.scale_time >= ? AND o.scale_time < ?",
				new String[] {Long.toString(S200.PLAUSIBLE_S), Long.toString(S200.PLAUSIBLE_S)});
		long offset = 0;
		int most = 0;
		try {
			while (c.moveToNext()) {
				long d = c.getLong(0);
				Integer n = differences.get(d);
				int count = n == null ? 1 : n + 1;
				differences.put(d, count);
				if (count > most) {
					most = count;
					offset = d;
				}
			}
		} finally {
			c.close();
		}
		// One pair alone could be chance: two weigh-ins of the same weight at any distance.
		if (most < 2) {
			return;
		}
		db.execSQL("DELETE FROM weighins WHERE scale_time < ? AND EXISTS (SELECT 1 FROM weighins n"
				+ " WHERE n.scale_time = weighins.scale_time + ? AND n.member = weighins.member"
				+ " AND n.weight = weighins.weight)", new Object[] {S200.PLAUSIBLE_S, offset});
	}

	/**
	 * Puts everything committed so far into the database file and onto flash (a write-ahead log commit with
	 * synchronous NORMAL can be lost in a power cut): before weigh-ins are deleted on the scale. False if it
	 * could not complete.
	 */
	boolean sync() {
		Cursor c = db.rawQuery("PRAGMA wal_checkpoint(FULL)", null);
		try {
			// Column 0 is 1 when a reader kept the checkpoint from completing: then nothing is acknowledged.
			return c.moveToFirst() && c.getInt(0) == 0;
		} finally {
			c.close();
		}
	}

	/** Two weigh-ins of the same weight this close are one weighing (see scaleState). */
	static final long SAME_WEIGHING_S = 120;

	/** The scale's battery state from a session, as it reported it. */
	void scaleBattery(long time, int state) {
		db.execSQL("INSERT INTO scalebattery VALUES (?, ?)", new Object[] {time, state});
	}

	/**
	 * What goes to MQTT about the scale: the newest non-empty weigh-ins, newest first, each with the battery state the
	 * session that read it found (the first reading at or after it; else the newest there is), and that newest.
	 */
	JSONObject scaleState(int count) throws JSONException {
		JSONArray list = new JSONArray();
		Cursor c = db.rawQuery("SELECT time, weight, (SELECT state FROM scalebattery WHERE time >= w.time ORDER BY time"
				+ " LIMIT 1) FROM weighins w WHERE weight > 0 ORDER BY time DESC", null);
		Integer newest = newestBattery();
		long keptTime = -1;
		int keptWeight = -1;
		try {
			while (c.moveToNext() && list.length() < count) {
				// The scale keeps some weigh-ins twice, a fixed time apart (seen: 74 s, 2026-12-15): one weighing.
				if (c.getInt(1) == keptWeight && keptTime - c.getLong(0) <= SAME_WEIGHING_S) {
					continue;
				}
				keptTime = c.getLong(0);
				keptWeight = c.getInt(1);
				Integer state = c.isNull(2) ? newest : Integer.valueOf(c.getInt(2));
				JSONObject w = new JSONObject().put("time", c.getLong(0)).put("weight", c.getInt(1) / 100.0);
				if (state != null) {
					w.put("battery", battery(state));
				}
				list.put(w);
			}
		} finally {
			c.close();
		}
		JSONObject o = new JSONObject().put("weighins", list);
		if (newest != null) {
			o.put("battery", battery(newest));
		}
		return o;
	}

	private Integer newestBattery() {
		Cursor c = db.rawQuery("SELECT state FROM scalebattery ORDER BY time DESC LIMIT 1", null);
		try {
			return c.moveToNext() ? Integer.valueOf(c.getInt(0)) : null;
		} finally {
			c.close();
		}
	}

	private static String battery(int state) {
		return S200.BATTERY[Math.min(Math.max(state, 0), S200.BATTERY.length - 1)];
	}

	/** The scale's battery states since the given time, oldest first: [[time, state], ...]. */
	JSONArray scaleBattery(long since) throws JSONException {
		JSONArray out = new JSONArray();
		Cursor c = db.rawQuery("SELECT time, state FROM scalebattery WHERE time >= ? ORDER BY time",
				new String[] {Long.toString(since)});
		try {
			while (c.moveToNext()) {
				out.put(new JSONArray().put(c.getLong(0)).put(c.getInt(1)));
			}
		} finally {
			c.close();
		}
		return out;
	}

	/** Weigh-ins since the given time, oldest first. Kept for good, unlike the rest of the log. */
	JSONArray weighIns(long since) throws JSONException {
		JSONArray out = new JSONArray();
		Cursor c = db.rawQuery("SELECT time, member, user_type, weight, flag FROM weighins WHERE time >= ? ORDER BY time",
				new String[] {Long.toString(since)});
		try {
			while (c.moveToNext()) {
				out.put(new JSONArray().put(c.getLong(0)).put(c.getLong(1)).put(c.getInt(2)).put(c.getInt(3))
						.put(c.getInt(4)));
			}
		} finally {
			c.close();
		}
		return out;
	}

	/** Per minute since the given time, how many devices were heard; minutes with none are missing. */
	JSONArray coverage(final long since) throws JSONException {
		return withPending(new Query<JSONArray>() {
			@Override
			public JSONArray run() throws JSONException {
				JSONArray out = new JSONArray();
				Cursor c = db.rawQuery(
						"SELECT minute, count(*) FROM seen WHERE minute >= ? GROUP BY minute ORDER BY minute",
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
		});
	}

	/** Every run of every distinct advertisement of the given keys, oldest first. */
	JSONArray payloads(final JSONArray keys) throws JSONException {
		return withPending(new Query<JSONArray>() {
			@Override
			public JSONArray run() throws JSONException {
				JSONArray out = new JSONArray();
				for (int i = 0; i < keys.length(); i++) {
					Cursor c = db.rawQuery(
							"SELECT key, hex, first, last, n, rssi_max FROM payload WHERE key = ? ORDER BY first",
							new String[] {keys.getString(i)});
					try {
						while (c.moveToNext()) {
							out.put(new JSONArray().put(c.getString(0)).put(c.getString(1)).put(c.getLong(2))
									.put(c.getLong(3)).put(c.getInt(4)).put(c.getInt(5)));
						}
					} finally {
						c.close();
					}
				}
				return out;
			}
		});
	}

	private static JSONArray close(JSONArray run, long endMinute, List<Integer> means) throws JSONException {
		int n = means.size();
		List<Integer> sorted = new ArrayList<>(means);
		Collections.sort(sorted);
		int first = n > 1 ? (means.get(0) + means.get(1)) / 2 : means.get(0);
		int last = n > 1 ? (means.get(n - 2) + means.get(n - 1)) / 2 : means.get(n - 1);
		return run.put(4, endMinute * 60 + 59).put(8, first).put(9, last).put(10, sorted.get(n / 2));
	}
}
