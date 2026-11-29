/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minimirror;

import android.content.SharedPreferences;
import android.os.Handler;
import android.util.Log;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.miniapps.ui.Ui;

/**
 * Every setting the camera on the screen offers, from Android's camera stack ({@link CameraControls}) and from the
 * camera's driver ({@link V4l2}), kept per camera and put back when it is opened again: a USB camera forgets its
 * settings when it loses power. Used on the main thread; the helper is asked on a thread of its own.
 */
final class CameraSettings {
	interface Listener {
		/** The list of controls or a value in it changed. */
		void changed();

		/** A setting of Android's camera stack changed: the repeating request needs it. */
		void requestChanged();

		void failed(String why);

		/** The driver's settings were looked for (found or not): the next camera may start. */
		void settled();

		/** The device nodes other cameras on the screen use. */
		Set<String> claimed();
	}

	private static final String TAG = "minimirror";
	/** After the picture starts, so that the driver reports which device node streams. */
	private static final long FIND_DELAY_MS = 1000;

	private final String helper;
	private final SharedPreferences prefs;
	private final Handler main;
	private final Listener listener;
	private final Runnable find = this::find;
	// One thread for all talk with the helper, in order; the helper itself only on it.
	private final ExecutorService worker = Executors.newSingleThreadExecutor();
	private V4l2 v4l2;
	private CameraControls android;
	private String cameraId;
	// What the worker found; replaced as a whole on the main thread.
	private V4l2.Device device;
	private List<Control> driver = Collections.emptyList();

	CameraSettings(String helper, SharedPreferences prefs, Handler main, Listener listener) {
		this.helper = helper;
		this.prefs = prefs;
		this.main = main;
		this.listener = listener;
	}

	/** The camera is closed: the helper ends until the next one. */
	void stop() {
		main.removeCallbacks(find);
		worker.execute(() -> {
			if (v4l2 != null) {
				v4l2.close();
				v4l2 = null;
			}
		});
		android = null;
		device = null;
		driver = Collections.emptyList();
	}

	/** The camera's picture runs: its stack's settings with their saved values, then the driver's are looked up. */
	void started(String cameraId, CameraControls controls) {
		this.cameraId = cameraId;
		android = controls;
		for (Control c : controls.controls()) {
			c.value = prefs.getInt(prefKey("android." + cameraId, c), c.def);
		}
		listener.requestChanged();
		main.removeCallbacks(find);
		main.postDelayed(find, FIND_DELAY_MS);
	}

	CameraControls android() {
		return android;
	}

	/** Android's settings first, then the driver's. */
	List<Control> controls() {
		List<Control> all = new ArrayList<>();
		if (android != null) {
			all.addAll(android.controls());
		}
		all.addAll(driver);
		return all;
	}

	private static String prefKey(String owner, Control c) {
		return "control." + owner + "." + c.key;
	}

	private String owner(Control c) {
		return c.key.startsWith("v4l2:") ? "driver." + device.card : "android." + cameraId;
	}

	/** For good: the activity ends. */
	void destroy() {
		stop();
		worker.shutdown();
	}

	/** The device node of this camera's driver settings, or null. */
	String devicePath() {
		return device == null ? null : device.path;
	}

	/** The camera's name as its driver gives it, or null. */
	String deviceName() {
		return device == null ? null : device.card;
	}

	/**
	 * Which device node is this camera: the one that streams now and no other camera on the screen uses, or the
	 * only one there is. Otherwise no driver settings: better none than another camera's.
	 */
	private void find() {
		Set<String> claimed = listener.claimed();
		worker.execute(() -> {
			try {
				if (v4l2 == null) {
					v4l2 = new V4l2(helper);
				}
				List<V4l2.Device> all = v4l2.find();
				List<V4l2.Device> busy = new ArrayList<>();
				for (V4l2.Device d : all) {
					if (d.busy && !claimed.contains(d.path)) {
						busy.add(d);
					}
				}
				List<V4l2.Device> unclaimed = new ArrayList<>();
				for (V4l2.Device d : all) {
					if (!claimed.contains(d.path)) {
						unclaimed.add(d);
					}
				}
				// Some drivers do not refuse a format while streaming: then only a single camera left is certain.
				V4l2.Device d = busy.size() == 1 ? busy.get(0) : unclaimed.size() == 1 ? unclaimed.get(0) : null;
				if (d == null) {
					Log.i(TAG, all.size() + " camera devices, " + busy.size() + " streaming: no driver settings");
					main.post(listener::settled);
					return;
				}
				List<Control> controls = v4l2.list(d);
				// Twice, as one setting can block another until it is in place (manual focus needs autofocus off).
				String owner = "driver." + d.card;
				for (int pass = 0; pass < 2; pass++) {
					for (Control c : controls) {
						String k = prefKey(owner, c);
						if (prefs.contains(k) && c.type != Control.BUTTON && !c.readOnly()) {
							v4l2.set(d, c, prefs.getInt(k, c.def));
						}
					}
				}
				List<Control> now = v4l2.list(d);
				Log.i(TAG, now.size() + " driver settings of " + d.path + " (" + d.driver + ", " + d.card + ")");
				main.post(() -> {
					if (android != null) {
						device = d;
						driver = now;
						listener.changed();
					}
					listener.settled();
				});
			} catch (IOException | RuntimeException e) {
				Log.i(TAG, "driver settings: " + e);
				main.post(listener::settled);
			}
		});
	}

	void set(Control c, int value) {
		if (c.readOnly()) {
			return;
		}
		if (c.type != Control.BUTTON) {
			c.value = value;
			prefs.edit().putInt(prefKey(owner(c), c), value).apply();
		}
		if (!c.key.startsWith("v4l2:")) {
			listener.requestChanged();
			listener.changed();
			return;
		}
		listener.changed();
		V4l2.Device d = device;
		worker.execute(() -> {
			try {
				String error = v4l2.set(d, c, value);
				// Read back: the driver may round the value, and other settings can turn active or inactive.
				List<Control> now = v4l2.list(d);
				main.post(() -> {
					if (d == device) {
						driver = now;
						listener.changed();
					}
					if (error != null) {
						listener.failed(Names.of(c) + ": " + error);
					}
				});
			} catch (IOException | RuntimeException e) {
				main.post(() -> listener.failed(Names.of(c) + ": " + e.getMessage()));
			}
		});
	}

	/** Everything back to the camera's own defaults, and nothing saved any more. */
	void reset() {
		SharedPreferences.Editor edit = prefs.edit();
		for (Control c : controls()) {
			edit.remove(prefKey(owner(c), c));
			if (!c.key.startsWith("v4l2:")) {
				c.value = c.def;
			}
		}
		edit.apply();
		listener.requestChanged();
		V4l2.Device d = device;
		List<Control> mine = driver;
		if (d == null) {
			listener.changed();
			return;
		}
		worker.execute(() -> {
			try {
				for (int pass = 0; pass < 2; pass++) {
					for (Control c : mine) {
						if (c.type != Control.BUTTON && !c.readOnly()) {
							v4l2.set(d, c, c.def);
						}
					}
				}
				List<Control> now = v4l2.list(d);
				main.post(() -> {
					if (d == device) {
						driver = now;
						listener.changed();
					}
				});
			} catch (IOException | RuntimeException e) {
				main.post(() -> listener.failed(Ui.word("Zurücksetzen: ", "Reset: ") + e.getMessage()));
			}
		});
	}
}
