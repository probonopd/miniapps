/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minitv;

import android.content.Context;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Works the TV's own power and volume by talking to the device's adbd (Android wireless debugging) through the
 * bundled minitunnel helper: adbd runs the command as the shell user, which, unlike an ordinary app, may inject
 * key events and reboot. The app itself may not (SELinux forbids an untrusted app from injecting), and the TV's
 * Android TV Remote service refuses a connection from the same device, so going through local adbd is the only
 * on-device route to every power mode.
 *
 * A dedicated adb key, paired with this TV once and shipped in the app, authenticates. The wireless-debugging
 * port changes over time, so it is found over mDNS each time it is needed. Wireless debugging must be on; the
 * minitunnel gateway turns it on for its tunnels.
 */
final class Atv {
	private static final String TAG = "minitv.atv";
	static final int KEYCODE_VOLUME_UP = 24, KEYCODE_VOLUME_DOWN = 25, KEYCODE_SLEEP = 223;
	private static final long TIMEOUT_MS = 20000;
	private static final int DISCOVER_MS = 5000;

	private final Context ctx;
	private final File program;
	private final File key;
	// The last wireless-debugging port that worked; rediscovered when it stops working, because it changes.
	private volatile int port = -1;

	Atv(Context context) {
		ctx = context.getApplicationContext();
		program = new File(context.getApplicationInfo().nativeLibraryDir, "libminitunnel.so");
		key = new File(context.getFilesDir(), "adb-key");
		extractKey();
	}

	/** Whether the bundled adb key is present; without it, nothing here works. */
	boolean available() {
		return key.isFile();
	}

	/** Sends one Android key code to the TV through local adbd. */
	void key(int code) throws IOException {
		shell("input keyevent " + code);
	}

	/** Runs one shell command on the device as the shell user through local adbd; returns its output. */
	synchronized String shell(String cmd) throws IOException {
		if (!available()) {
			throw new IOException("the adb key is not bundled");
		}
		try {
			return run(cmd, port());
		} catch (IOException first) {
			// The wireless-debugging port may have changed since last time; rediscover once and retry.
			Log.w(TAG, "retrying after: " + first.getMessage());
			port = -1;
			return run(cmd, port());
		}
	}

	private int port() throws IOException {
		int p = port;
		if (p > 0) {
			return p;
		}
		p = AdbMdns.find(ctx, DISCOVER_MS);
		if (p <= 0) {
			throw new IOException("adb (wireless debugging) is not reachable");
		}
		port = p;
		return p;
	}

	private String run(String cmd, int p) throws IOException {
		Process proc = new ProcessBuilder(program.getPath(), "localadb", "127.0.0.1:" + p, key.getPath(), cmd).start();
		Thread watchdog = watchdog(proc);
		// Drain stderr on its own thread so a full pipe cannot deadlock the stdout read.
		final StringBuilder errBuf = new StringBuilder();
		Thread errThread = new Thread(() -> {
			try {
				errBuf.append(readAll(proc.getErrorStream()));
			} catch (IOException ignored) {
			}
		});
		errThread.setDaemon(true);
		errThread.start();
		String out = readAll(proc.getInputStream());
		int code;
		try {
			code = proc.waitFor();
		} catch (InterruptedException e) {
			proc.destroy();
			throw new IOException("interrupted");
		} finally {
			watchdog.interrupt();
		}
		try {
			errThread.join(1000);
		} catch (InterruptedException ignored) {
		}
		if (code != 0) {
			String err = errBuf.toString().trim();
			throw new IOException(err.isEmpty() ? "adb command failed" : err);
		}
		return out;
	}

	// The key ships as an asset and is copied to private storage once, where the helper can read it as a file.
	private void extractKey() {
		if (key.isFile()) {
			return;
		}
		try (InputStream in = ctx.getAssets().open("adb-key"); OutputStream out = new FileOutputStream(key)) {
			byte[] buf = new byte[4096];
			for (int n; (n = in.read(buf)) > 0;) {
				out.write(buf, 0, n);
			}
		} catch (IOException e) {
			// No key bundled (for example a CI build without the secret): power and volume over adb stay off.
			Log.w(TAG, "no bundled adb key: " + e);
		}
	}

	// Process.waitFor(timeout) needs Android 8; a watchdog thread works on the older devices too.
	private static Thread watchdog(Process p) {
		Thread t = new Thread(() -> {
			try {
				Thread.sleep(TIMEOUT_MS);
				p.destroy();
			} catch (InterruptedException e) {
				// Finished in time.
			}
		});
		t.setDaemon(true);
		t.start();
		return t;
	}

	private static String readAll(InputStream in) throws IOException {
		StringBuilder sb = new StringBuilder();
		byte[] buf = new byte[4096];
		for (int n; (n = in.read(buf)) > 0;) {
			sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
		}
		return sb.toString();
	}
}
