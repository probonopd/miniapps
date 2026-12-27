/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;

/**
 * The way in for a new broker login from the owner's PC ("minitunnel NAME set-login"), over adb:
 * "am broadcast -n org.minicall/.LoginReceiver". Addressed by its component, a broadcast reaches this app and no
 * other, whatever else is installed, and the manifest lets only holders of WRITE_SECURE_SETTINGS send it (adb's
 * shell user and root, no app). The answer is the broadcast's result, which the system hands back to the sender.
 * All values are hex. The extra "op" says what is asked:
 *
 * key:    "pub" is the PC's public key for this login; the result is this app's (LoginBox).
 * login:  "box" is the login, sealed for the key pair of the "key" before it: the keys mqtt-host, mqtt-port,
 *         mqtt-user, mqtt-password and mqtt-tls of minicall.conf and a line id=, which names the change. The
 *         result is "taken"; the login is then tried (LoginChange), which takes longer than a broadcast may.
 * result: "id" names the change; the result is "wait ID", or the answer line of LoginChange.
 *
 * The password is never in a file outside the app, in a command line or in a log.
 */
public final class LoginReceiver extends BroadcastReceiver {
	private static final String TAG = "minicall";
	// A key pair that is not used at once is forgotten.
	private static final long KEY_MS = 120000;

	private static final Object LOCK = new Object();
	private static LoginBox box;
	private static byte[] peer;
	private static long keyTime;
	// The change that is being tried, and the answer to the last one.
	private static String trying;
	private static String answer;

	@Override
	public void onReceive(Context ctx, Intent intent) {
		String reply;
		try {
			reply = handle(ctx.getApplicationContext(), intent);
		} catch (GeneralSecurityException | IOException e) {
			Log.w(TAG, "login broadcast: " + e.getMessage());
			reply = "refused";
		}
		// Only an ordered broadcast ("am broadcast" sends one) has a result; setting it on another one throws.
		if (isOrderedBroadcast()) {
			setResultCode(1);
			setResultData(LoginBox.hex(reply.getBytes(StandardCharsets.UTF_8)));
		}
	}

	private static String handle(Context ctx, Intent intent) throws GeneralSecurityException, IOException {
		String op = String.valueOf(intent.getStringExtra("op"));
		synchronized (LOCK) {
			switch (op) {
				case "key":
					peer = LoginBox.unhex(intent.getStringExtra("pub"));
					box = new LoginBox();
					keyTime = System.currentTimeMillis();
					return "key " + LoginBox.hex(box.publicKey());
				case "login":
					if (box == null || System.currentTimeMillis() - keyTime > KEY_MS) {
						throw new GeneralSecurityException("no key for this login");
					}
					if (trying != null) {
						throw new IOException("another login is being tried");
					}
					byte[] login = box.open(peer, LoginBox.unhex(intent.getStringExtra("box")));
					// One login per key pair.
					box = null;
					String id = SettingsFile.value(login, "id");
					if (id == null || !id.matches("[0-9a-f]{32}")) {
						throw new IOException("a login without an id");
					}
					trying = id;
					forget(ctx);
					// Trying the login waits for the broker, longer than a broadcast may take. The call service
					// (a foreground service, started here if it is not running) keeps the process alive meanwhile,
					// and connects with the new login as soon as it is stored.
					try {
						CallService.start(ctx, new Intent(ctx, CallService.class));
					} catch (RuntimeException e) {
						// Newer Androids may refuse this from the background; the login is tried all the same,
						// and its answer is kept in a file.
						Log.w(TAG, "the call service could not be started: " + e.getMessage());
					}
					new Thread(() -> take(ctx, login, id), "login-change").start();
					return "taken";
				case "result":
					String want = String.valueOf(intent.getStringExtra("id"));
					if (want.equals(trying)) {
						return "wait " + want;
					}
					if (answer == null) {
						// The process was started anew since the login was tried.
						answer = stored(ctx);
					}
					if (answer != null && answer.split(" ", 3).length >= 2 && answer.split(" ", 3)[1].equals(want)) {
						return answer;
					}
					return "none " + want;
				default:
					throw new IOException("unknown op");
			}
		}
	}

	private static void take(Context ctx, byte[] login, String id) {
		// Whatever happens in there, the sender gets an answer and the next login is not refused as "another".
		String line = "fail " + id + " the login could not be tried";
		try {
			Settings now = Settings.parse(ctx, Settings.readAll(Settings.file(ctx)));
			LoginChange.Result r = LoginChange.take(ctx, now, login);
			line = r.answer;
			if (r.next != null) {
				CallService.loginTaken(r.next);
			}
		} catch (IOException e) {
			line = "fail " + id + " the app's settings cannot be read";
		} catch (RuntimeException e) {
			Log.e(TAG, "login change", e);
		} finally {
			// Kept in a file too (it holds no secret): a login that was stored must not be reported as lost
			// when Android ends the process before the sender has asked.
			try {
				SettingsFile.write(answerFile(ctx), (line + "\n").getBytes(StandardCharsets.UTF_8));
			} catch (IOException e) {
				Log.w(TAG, "the answer to the login change could not be kept: " + e.getMessage());
			}
			synchronized (LOCK) {
				answer = line;
				trying = null;
			}
		}
	}

	private static File answerFile(Context ctx) {
		return new File(ctx.getFilesDir(), "login.answer");
	}

	private static void forget(Context ctx) {
		File f = answerFile(ctx);
		if (f.exists() && !f.delete()) {
			Log.w(TAG, "could not delete " + f);
		}
	}

	private static String stored(Context ctx) {
		try {
			return new String(Settings.readAll(answerFile(ctx)), StandardCharsets.UTF_8).trim();
		} catch (IOException e) {
			return null;
		}
	}
}
