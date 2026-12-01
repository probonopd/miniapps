/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitv;

import android.content.Context;
import android.os.Environment;
import android.os.PowerManager;
import android.util.Log;
import java.io.File;
import java.io.IOException;

/**
 * Display dark and back, for saving power while the TV only listens (radio, voice control). An app may not set
 * the brightness below Android's own minimum; on the Echo Show the root service echoscreen (echo-show-2gen
 * repository) watches this file and sets Android's lowest brightness while it exists. Elsewhere the file does
 * nothing.
 */
final class Screen {
	private static final String TAG = "minitv";

	private Screen() {
	}

	// The card's root by its old name: the Echo Show runs Android 7, and the root service looks there.
	@SuppressWarnings("deprecation")
	static File flag() {
		return new File(new File(Environment.getExternalStorageDirectory(), "minitv"), "screen-off");
	}

	/**
	 * Ends sleep or a screensaver (the Echo Show's clock is one): window flags only light a sleeping display for an
	 * activity that starts, and a screensaver stays in front of it. A wake lock that wakes is the app's way to do it;
	 * it is held only for {@code ms}, the window keeps the display on afterwards (FLAG_KEEP_SCREEN_ON).
	 */
	@SuppressWarnings("deprecation")
	static void wake(Context context, String tag, long ms) {
		PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
		power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, tag).acquire(ms);
	}

	static boolean isOff() {
		return flag().exists();
	}

	static void setOff(boolean off) throws IOException {
		File f = flag();
		if (off) {
			File dir = f.getParentFile();
			if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot create " + dir);
			if (!f.exists() && !f.createNewFile()) throw new IOException("cannot create " + f);
		} else if (f.exists() && !f.delete()) {
			throw new IOException("cannot delete " + f);
		}
		Log.i(TAG, "screen " + (off ? "off" : "on"));
	}

	/** The card's root, where the root services look for their markers (as in {@link #flag}). */
	@SuppressWarnings("deprecation")
	static File requests() {
		return Environment.getExternalStorageDirectory();
	}

	/** Asks the wake word service (root) to stop the apps a voice command opened: the marker it watches for. */
	static void quitApps(File requests) {
		try {
			new File(requests, "wake.quit").createNewFile();
		} catch (IOException e) {
			Log.w(TAG, "cannot ask to quit the other apps: " + e.getMessage());
		}
	}
}
