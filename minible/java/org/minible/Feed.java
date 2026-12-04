/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minible;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.Looper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The advertisements from the root helper (blescan on the Echo Show) over its abstract socket "minible", handed to
 * the main thread. The helper scans only while someone is connected, so the feed runs only while the app is seen.
 */
final class Feed {
	interface Listener {
		void status(String status);

		void advertisement(String key, String address, int addressType, int rssi, String hex);

		/** The log's sessions, as asked for with ask(); see BleScan in the helper for the fields. */
		void sessions(JSONArray sessions);

		/** Every distinct advertisement of some devices, as asked for with askPayloads(). */
		void payloads(JSONArray payloads);

		/** Devices heard per minute, as asked for with ask(): which minutes the log listened in. */
		void coverage(JSONArray coverage);

		/** The scale's stored weigh-ins, as asked for with askWeighIns(). */
		void weighIns(JSONArray weighIns);

		/** The scale's battery states, [[time, state], ...], as asked for with askScaleBattery(). */
		void scaleBattery(JSONArray states);

		/** A reading while someone stands on the scale: weight in 0.01 kg, stable, the final one. */
		void scale(int weight, boolean stable, boolean last);
	}

	private static final long RETRY_MS = 3000;

	private final Handler main = new Handler(Looper.getMainLooper());
	private final Listener listener;
	private volatile boolean running;
	private volatile LocalSocket socket;
	private volatile OutputStream out;
	private final ExecutorService writer = Executors.newSingleThreadExecutor();
	private Thread thread;

	Feed(Listener listener) {
		this.listener = listener;
	}

	void start() {
		running = true;
		thread = new Thread("feed") {
			@Override
			public void run() {
				while (running) {
					read();
					if (running) {
						try {
							Thread.sleep(RETRY_MS);
						} catch (InterruptedException e) {
							return;
						}
					}
				}
			}
		};
		thread.start();
	}

	void stop() {
		running = false;
		LocalSocket s = socket;
		if (s != null) {
			try {
				s.close();
			} catch (IOException ignored) {
				// Closing only ends the reading.
			}
		}
		thread.interrupt();
	}

	/**
	 * Asks the helper for its log since the given Unix time: coverage() first, then sessions(), so that the
	 * sessions can be read against the minutes listened in.
	 */
	void ask(long since) {
		try {
			send(new JSONObject().put("q", "coverage").put("since", since));
			send(new JSONObject().put("q", "sessions").put("since", since));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Asks the helper for the scale's stored weigh-ins since then; the answer comes to weighIns(). */
	void askWeighIns(long since) {
		try {
			send(new JSONObject().put("q", "weighins").put("since", since));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Asks the helper for the scale's battery states since then; the answer comes to scaleBattery(). */
	void askScaleBattery(long since) {
		try {
			send(new JSONObject().put("q", "scalebattery").put("since", since));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Asks the helper for every distinct advertisement of these keys; the answer comes to payloads(). */
	void askPayloads(List<String> keys) {
		try {
			send(new JSONObject().put("q", "payloads").put("keys", new JSONArray(keys)));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * Hands the MiBeacon keys and the S200 tokens from the settings to the helper, which decrypts and logs in with
	 * them (no answer).
	 */
	void sendKeys(List<String> keys, List<String> tokens) {
		try {
			send(new JSONObject().put("q", "keys").put("keys", new JSONArray(keys)).put("tokens", new JSONArray(tokens)));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	private void send(final JSONObject q) {
		writer.execute(new Runnable() {
			@Override
			public void run() {
				OutputStream o = out;
				if (o == null) {
					return;
				}
				try {
					o.write((q.toString() + "\n").getBytes(StandardCharsets.UTF_8));
				} catch (IOException e) {
					// The reading side notices and reconnects.
				}
			}
		});
	}

	private void read() {
		LocalSocket s = new LocalSocket();
		socket = s;
		try {
			s.connect(new LocalSocketAddress("minible", LocalSocketAddress.Namespace.ABSTRACT));
			out = s.getOutputStream();
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
			String line;
			while ((line = in.readLine()) != null) {
				handle(new JSONObject(line));
			}
			post("helper ended");
		} catch (IOException e) {
			post(running ? "no helper (blescan not running?)" : "");
		} catch (JSONException e) {
			post("helper sent nonsense: " + e.getMessage());
		} finally {
			out = null;
			try {
				s.close();
			} catch (IOException ignored) {
				// Already closed.
			}
		}
	}

	private void handle(JSONObject o) throws JSONException {
		if (o.has("s")) {
			post(o.getString("s"));
			return;
		}
		if (o.has("scale")) {
			JSONObject r = o.getJSONObject("scale");
			final int w = r.getInt("w");
			final boolean stable = r.getBoolean("s");
			final boolean last = r.getBoolean("f");
			main.post(new Runnable() {
				@Override
				public void run() {
					listener.scale(w, stable, last);
				}
			});
			return;
		}
		if (o.has("weighins")) {
			final JSONArray w = o.getJSONArray("weighins");
			main.post(new Runnable() {
				@Override
				public void run() {
					listener.weighIns(w);
				}
			});
			return;
		}
		if (o.has("scalebattery")) {
			final JSONArray b = o.getJSONArray("scalebattery");
			main.post(new Runnable() {
				@Override
				public void run() {
					listener.scaleBattery(b);
				}
			});
			return;
		}
		if (o.has("coverage")) {
			final JSONArray coverage = o.getJSONArray("coverage");
			main.post(new Runnable() {
				@Override
				public void run() {
					listener.coverage(coverage);
				}
			});
			return;
		}
		if (o.has("payloads")) {
			final JSONArray payloads = o.getJSONArray("payloads");
			main.post(new Runnable() {
				@Override
				public void run() {
					listener.payloads(payloads);
				}
			});
			return;
		}
		if (o.has("sessions")) {
			final JSONArray sessions = o.getJSONArray("sessions");
			main.post(new Runnable() {
				@Override
				public void run() {
					listener.sessions(sessions);
				}
			});
			return;
		}
		final String key = o.getString("k");
		final String address = o.getString("a");
		final int addressType = o.getInt("c");
		final int rssi = o.getInt("r");
		final String hex = o.getString("d");
		main.post(new Runnable() {
			@Override
			public void run() {
				listener.advertisement(key, address, addressType, rssi, hex);
			}
		});
	}

	private void post(final String status) {
		main.post(new Runnable() {
			@Override
			public void run() {
				listener.status(status);
			}
		});
	}
}
