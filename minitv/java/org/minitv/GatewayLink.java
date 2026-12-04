/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitv;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.util.Log;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * minitv's MQTT, through minitunnel's gateway on the device (minitunnel/DESIGN.md, "MQTT gateway"): the device keeps
 * one broker connection for all its apps, so that the broker's free connection minutes carry about 20 devices. The
 * broker login lives with minitunnel; the device topic comes from it too.
 */
final class GatewayLink {
	interface Listener {
		/** The broker connection is up (again): subscribe and send the whole state. */
		void connected();

		void message(String topic, String payload, boolean retained);
	}

	private static final String SOCKET = "minitunnel-mqtt";
	/** minitunnel starts at boot like minitv, or is being updated: try again this often. */
	private static final long RETRY_MS = 10_000;

	private final Listener listener;
	private final String willPayload;
	private final AtomicLong ids = new AtomicLong();
	private final Map<Long, Ack> waiting = new ConcurrentHashMap<>();
	private volatile OutputStream out;
	private volatile String topic;
	private volatile boolean connected;
	private volatile boolean closed;
	/** Whether the missing gateway was logged already: once, not every RETRY_MS. */
	private boolean warned;
	private LocalSocket socket;

	private static final class Ack {
		final CountDownLatch done = new CountDownLatch(1);
		volatile boolean ok;
	}

	/** willPayload goes to {@code <topic>/status}, retained, when minitv or the whole device is gone unexpectedly. */
	GatewayLink(Listener listener, String willPayload) {
		this.listener = listener;
		this.willPayload = willPayload;
	}

	void start() {
		Thread t = new Thread(() -> {
			while (!closed) {
				session();
				if (closed) return;
				try {
					Thread.sleep(RETRY_MS);
				} catch (InterruptedException e) {
					return;
				}
			}
		}, "mqtt-gateway");
		t.setDaemon(true);
		t.start();
	}

	/** The device topic, or null before the gateway said it. */
	String topic() {
		return topic;
	}

	boolean isConnected() {
		return connected;
	}

	void publish(String topic, String payload, boolean retain) {
		try {
			line(new JSONObject().put("op", "pub").put("topic", topic).put("payload", payload).put("retain", retain));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Publishes and waits for the broker's confirmation; false if none came in time. */
	boolean publishConfirmed(String topic, String payload, boolean retain, long timeoutMs) {
		long id = ids.incrementAndGet();
		Ack ack = new Ack();
		waiting.put(id, ack);
		try {
			line(new JSONObject().put("op", "pub").put("topic", topic).put("payload", payload).put("retain", retain)
					.put("id", id));
			return ack.done.await(timeoutMs, TimeUnit.MILLISECONDS) && ack.ok;
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		} finally {
			waiting.remove(id);
		}
	}

	void subscribe(String filter) {
		try {
			line(new JSONObject().put("op", "sub").put("topic", filter));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
	}

	/** A clean end: no last will, then the link closes. */
	void close() {
		closed = true;
		try {
			line(new JSONObject().put("op", "bye"));
		} catch (JSONException e) {
			throw new IllegalStateException(e);
		}
		LocalSocket s = socket;
		if (s != null) {
			try {
				s.close();
			} catch (IOException e) {
				// Closing what is gone already.
			}
		}
	}

	private void session() {
		LocalSocket s = new LocalSocket();
		socket = s;
		try {
			s.connect(new LocalSocketAddress(SOCKET, LocalSocketAddress.Namespace.ABSTRACT));
			out = s.getOutputStream();
			warned = false;
			line(new JSONObject().put("op", "hello").put("name", "minitv"));
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
			for (String l; (l = in.readLine()) != null;) {
				JSONObject o = new JSONObject(l);
				switch (o.optString("op")) {
				case "hello":
					topic = o.getString("topic");
					// The device's will: also on the gateway's own broker connection, for a device that is gone.
					line(new JSONObject().put("op", "will").put("topic", topic + "/status").put("payload", willPayload)
							.put("retain", true).put("device", true));
					state(o.optBoolean("connected"));
					break;
				case "state":
					state(o.optBoolean("connected"));
					break;
				case "msg":
					listener.message(o.getString("topic"), o.optString("payload"), o.optBoolean("retain"));
					break;
				case "ack":
					Ack ack = waiting.get(o.optLong("id"));
					if (ack != null) {
						ack.ok = o.optBoolean("ok");
						ack.done.countDown();
					}
					if (!o.optBoolean("ok")) Log.w("minitv", "mqtt: " + o.optString("error"));
					break;
				default:
					break;
				}
			}
		} catch (IOException e) {
			if (!closed && !warned) {
				Log.w("minitv", "mqtt: no gateway (is minitunnel installed and running?): " + e.getMessage());
				warned = true;
			}
		} catch (JSONException e) {
			Log.w("minitv", "mqtt gateway: " + e.getMessage());
		} finally {
			out = null;
			connected = false;
			try {
				s.close();
			} catch (IOException e) {
				// Closing what is gone already.
			}
		}
	}

	private void state(boolean up) {
		connected = up;
		Log.i("minitv", up ? "mqtt: connected through the gateway, topic " + topic : "mqtt: broker away");
		if (up) listener.connected();
	}

	private synchronized void line(JSONObject o) {
		OutputStream stream = out;
		if (stream == null) return;
		try {
			stream.write((o.toString() + "\n").getBytes(StandardCharsets.UTF_8));
		} catch (IOException e) {
			// The reading side notices and reconnects.
		}
	}
}
