/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.util.Log;
import java.util.concurrent.Executor;
import org.json.JSONObject;

/**
 * Diagnostics for finding out how a camera behaves, only in a debuggable build (DEBUG=1 sh build.sh): the time
 * and outcome of every camera request and the sound level in the log, and single camera requests sent from adb:
 *
 *   adb shell am start -n org.minicam/.MainActivity --es request METHOD --es params JSON
 *
 * answered in the log (tag minicam, "request:"). A normal build has all of it off: its activity is exported, and
 * any app could otherwise send commands to the cameras through it.
 */
final class Diagnostics {
	private static final String TAG = "minicam";
	private static volatile boolean on;

	private Diagnostics() {
	}

	static void init(Context context) {
		on = (context.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
	}

	static boolean on() {
		return on;
	}

	static void log(String message) {
		if (on) {
			Log.i(TAG, message);
		}
	}

	/** Sends the request an adb intent carries to the camera on the screen; false when it carries none. */
	static boolean request(Intent intent, Cloud cloud, String deviceId, Executor executor) {
		String method = intent.getStringExtra("request");
		if (!on || method == null || deviceId == null) {
			return false;
		}
		String params = intent.getStringExtra("params");
		executor.execute(() -> {
			try {
				Log.i(TAG, "request: " + method + " -> " + cloud.request(deviceId, method,
						new JSONObject(params == null ? "{}" : params), 20000));
			} catch (Exception e) {
				Log.i(TAG, "request: " + method + " failed: " + e);
			}
		});
		return true;
	}

	/** The loudest sample of a stretch of sound and the gain on it, every 2 s. */
	static final class Level {
		private int peak;
		private long at;

		void sample(int value) {
			if (on) {
				peak = Math.max(peak, Math.abs(value));
			}
		}

		void report(float gain) {
			if (on && System.currentTimeMillis() - at > 2000) {
				Log.i(TAG, "sound: peak " + peak + " gain " + gain);
				at = System.currentTimeMillis();
				peak = 0;
			}
		}
	}
}
