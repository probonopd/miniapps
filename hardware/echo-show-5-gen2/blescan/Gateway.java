/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.util.Log;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Publishes the helper's state over MQTT through minitunnel's gateway (minitunnel/DESIGN.md, "MQTT gateway"), so
 * that the device keeps one broker connection. Only retained state: the newest value per topic is kept here and
 * sent again whenever the gateway or its broker connection comes back, so nothing needs a queue.
 */
final class Gateway {
	private static final String TAG = "blescan";
	private static final String SOCKET = "minitunnel-mqtt";
	/** minitunnel may not run yet (boot) or be updating: try again this often. */
	private static final long RETRY_MS = 30_000;

	/** Retained state by topic below the device topic. */
	private final Map<String, String> state = new LinkedHashMap<>();
	private OutputStream out;
	private String deviceTopic;
	private boolean connected;

	/** Starts the connection thread. */
	void start() {
		Thread t = new Thread("gateway") {
			@Override
			public void run() {
				while (true) {
					session();
					try {
						Thread.sleep(RETRY_MS);
					} catch (InterruptedException e) {
						return;
					}
				}
			}
		};
		t.setDaemon(true);
		t.start();
	}

	/** Keeps a retained value of a topic below the device topic and sends it now if it can. */
	synchronized void publish(String topic, String payload) {
		state.put(topic, payload);
		if (connected) {
			send(topic, payload);
		}
	}

	private void session() {
		LocalSocket s = new LocalSocket();
		try {
			s.connect(new LocalSocketAddress(SOCKET, LocalSocketAddress.Namespace.ABSTRACT));
			synchronized (this) {
				out = s.getOutputStream();
				line(new JSONObject().put("op", "hello").put("name", "blescan"));
			}
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
			for (String l; (l = in.readLine()) != null;) {
				JSONObject o = new JSONObject(l);
				switch (o.optString("op")) {
				case "hello":
					synchronized (this) {
						deviceTopic = o.getString("topic");
					}
					up(o.optBoolean("connected"));
					break;
				case "state":
					up(o.optBoolean("connected"));
					break;
				case "ack":
					if (!o.optBoolean("ok")) {
						Log.w(TAG, "gateway: not published: " + o.optString("error"));
					}
					break;
				default:
					break;
				}
			}
		} catch (IOException e) {
			// minitunnel not running (yet): the next try is in RETRY_MS.
		} catch (JSONException e) {
			Log.w(TAG, "gateway: " + e.getMessage());
		} finally {
			synchronized (this) {
				out = null;
				connected = false;
			}
			try {
				s.close();
			} catch (IOException e) {
				// Closing a socket that is gone.
			}
		}
	}

	/** The broker connection went up or down; when up, everything goes out again. */
	private synchronized void up(boolean now) {
		connected = now;
		if (now) {
			for (Map.Entry<String, String> e : state.entrySet()) {
				send(e.getKey(), e.getValue());
			}
		}
	}

	private void send(String topic, String payload) {
		try {
			// An id asks for an ack: a refusal (topic, broker away) is then logged.
			line(new JSONObject().put("op", "pub").put("topic", deviceTopic + "/" + topic).put("payload", payload)
					.put("retain", true).put("id", 1));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	private void line(JSONObject o) {
		if (out == null) {
			return;
		}
		try {
			out.write((o.toString() + "\n").getBytes(StandardCharsets.UTF_8));
		} catch (IOException e) {
			// The reading side notices and reconnects.
			out = null;
		}
	}
}
