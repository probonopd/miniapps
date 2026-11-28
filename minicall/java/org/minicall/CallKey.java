/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import android.content.Context;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Babyphone requests signed with this device's own key, by the minitunnel program in the APK (the same signing as
 * minitunnel's, under its own purpose, see minitunnel/internal/callsign). The phone signs its offer, which carries
 * its DTLS fingerprint, so that only the phone can complete the connection; the watched device checks it against
 * the key that its minicall.conf lists for that contact (babyphone-key=NAME KEY). The broker login alone therefore
 * no longer starts a babyphone.
 */
final class CallKey {
	private static final String TAG = "minicall";
	private static final long RUN_LIMIT_MS = 10_000;
	// A request is accepted once: its nonce is kept as long as minitunnel would still call the request fresh
	// (two minutes); each check runs in a new process, which cannot remember it.
	private static final long REPLAY_MS = 2 * 60_000;
	private final File program;
	private final File key;
	private final Map<String, Long> seen = new HashMap<>();
	private volatile String publicKey;

	CallKey(Context context) {
		program = new File(context.getApplicationInfo().nativeLibraryDir, "libminitunnel.so");
		key = new File(context.getFilesDir(), "babyphone.key");
	}

	/** This device's public key (created at the first call), for the watched device's babyphone-key= line. */
	String publicKey() throws IOException {
		if (publicKey == null) publicKey = run(null, "call-key", "--key", key.getPath()).trim();
		return publicKey;
	}

	/** The already known public key, or null before publicKey() ran. */
	String knownPublicKey() {
		return publicKey;
	}

	/** Signs payload (the offer, JSON) for the device at topic to; the result goes on MQTT as it is. */
	String sign(String to, String payload) throws IOException {
		publicKey();
		return run(payload, "call-sign", "--key", key.getPath(), "--to", to).trim();
	}

	/**
	 * Checks a signed request for this device (topic me) against one trusted key: the offer (JSON) when it is good,
	 * fresh and not seen before, else null (the reason is logged).
	 */
	String verify(String me, String trusted, String signed) {
		String out;
		try {
			out = run(signed, "call-verify", "--to", me, "--trusted", trusted);
		} catch (IOException e) {
			return null;
		}
		try {
			org.json.JSONObject c = new org.json.JSONObject(out);
			String nonce = c.getString("nonce");
			synchronized (seen) {
				long now = System.currentTimeMillis();
				for (Iterator<Map.Entry<String, Long>> it = seen.entrySet().iterator(); it.hasNext();) {
					if (now - it.next().getValue() > REPLAY_MS) it.remove();
				}
				if (seen.put(nonce, now) != null) {
					Log.w(TAG, "babyphone: a request seen before was refused (replay)");
					return null;
				}
			}
			return c.getString("payload");
		} catch (org.json.JSONException e) {
			Log.w(TAG, "babyphone: unreadable check result: " + e.getMessage());
			return null;
		}
	}

	/** Runs the program with stdin, returns stdout; an exit code other than 0 is an IOException with stderr. */
	private String run(String stdin, String... args) throws IOException {
		String[] cmd = new String[args.length + 1];
		cmd[0] = program.getPath();
		System.arraycopy(args, 0, cmd, 1, args.length);
		Process p = new ProcessBuilder(cmd).start();
		// Process.waitFor(timeout) needs Android 8; the Echo has 7.
		Thread watchdog = new Thread(() -> {
			try {
				Thread.sleep(RUN_LIMIT_MS);
				p.destroy();
			} catch (InterruptedException e) {
				// Ended in time.
			}
		});
		watchdog.start();
		try (OutputStream in = p.getOutputStream()) {
			if (stdin != null) in.write(stdin.getBytes(StandardCharsets.UTF_8));
		}
		String out = readAll(p.getInputStream());
		String err = readAll(p.getErrorStream());
		int code;
		try {
			code = p.waitFor();
		} catch (InterruptedException e) {
			p.destroy();
			throw new IOException("interrupted");
		} finally {
			watchdog.interrupt();
		}
		if (code != 0) {
			Log.w(TAG, "minitunnel " + args[0] + ": " + err.trim());
			throw new IOException(err.trim());
		}
		return out;
	}

	private static String readAll(InputStream in) throws IOException {
		ByteArrayOutputStream b = new ByteArrayOutputStream();
		byte[] buf = new byte[8192];
		for (int n; (n = in.read(buf)) > 0;) b.write(buf, 0, n);
		return new String(b.toByteArray(), StandardCharsets.UTF_8);
	}
}
