/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicam;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.HashMap;
import java.util.Map;

/**
 * The cloud session (tokens, no password) in the app's private storage, so that only the first start needs the
 * login and the email code. Not in any backup: the manifest has allowBackup off.
 */
final class SessionStore {
	private static final String[] KEYS = {"email", "token", "refreshToken", "terminalUUID", "appServer",
			"accountBase"};
	// The camera last on the screen, so the next start opens it again when it is online; kept out of KEYS so the
	// session save and load never touch it.
	private static final String LAST_CAMERA = "lastCamera";
	private final SharedPreferences prefs;

	SessionStore(Context context) {
		prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE);
	}

	Map<String, String> load() {
		Map<String, String> m = new HashMap<>();
		for (String k : KEYS) {
			m.put(k, prefs.getString(k, ""));
		}
		return m;
	}

	void save(Map<String, String> state) {
		SharedPreferences.Editor e = prefs.edit();
		for (String k : KEYS) {
			e.putString(k, state.getOrDefault(k, ""));
		}
		// commit, not apply: rotated tokens must be on disk before the old ones stop working.
		e.commit();
	}

	/** The id of the camera last shown, or "" when none was saved. */
	String lastCamera() {
		return prefs.getString(LAST_CAMERA, "");
	}

	void saveLastCamera(String id) {
		prefs.edit().putString(LAST_CAMERA, id).apply();
	}

	void clear() {
		prefs.edit().clear().commit();
	}
}
