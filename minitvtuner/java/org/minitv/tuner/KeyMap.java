package org.minitv.tuner;

import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What the keys do on this device, where it differs from the built-in assignment: /sdcard/minitv-keys.conf, lines of
 * KEYCODE_NAME=function or scan:NUMBER=function. A key that is not in the file keeps its built-in function.
 */
final class KeyMap {
	static final String FILE = "minitv-keys.conf";

	// Functions no Android key stands for; Android's own key codes are never negative.
	static final int CHANNEL_LIST = -1;
	static final int RADIO = -2;
	static final int INFO = -3;
	static final int NOTHING = -4;

	/** KeyEvent.keyCodeFromString, which exists only on a device. */
	interface Names {
		int code(String name);
	}

	private static final Map<String, Integer> FUNCTIONS = new HashMap<>();
	static {
		for (int i = 0; i <= 9; i++) FUNCTIONS.put(String.valueOf(i), KeyEvent.KEYCODE_0 + i);
		FUNCTIONS.put("ok", KeyEvent.KEYCODE_DPAD_CENTER);
		FUNCTIONS.put("back", KeyEvent.KEYCODE_BACK);
		FUNCTIONS.put("up", KeyEvent.KEYCODE_DPAD_UP);
		FUNCTIONS.put("down", KeyEvent.KEYCODE_DPAD_DOWN);
		FUNCTIONS.put("left", KeyEvent.KEYCODE_DPAD_LEFT);
		FUNCTIONS.put("right", KeyEvent.KEYCODE_DPAD_RIGHT);
		FUNCTIONS.put("channel-up", KeyEvent.KEYCODE_CHANNEL_UP);
		FUNCTIONS.put("channel-down", KeyEvent.KEYCODE_CHANNEL_DOWN);
		FUNCTIONS.put("volume-up", KeyEvent.KEYCODE_VOLUME_UP);
		FUNCTIONS.put("volume-down", KeyEvent.KEYCODE_VOLUME_DOWN);
		FUNCTIONS.put("home-apps", KeyEvent.KEYCODE_MENU);
		FUNCTIONS.put("call", KeyEvent.KEYCODE_PROG_GREEN);
		FUNCTIONS.put("channel-list", CHANNEL_LIST);
		FUNCTIONS.put("radio", RADIO);
		FUNCTIONS.put("info", INFO);
		FUNCTIONS.put("none", NOTHING);
	}

	private final Map<Integer, Integer> byCode = new HashMap<>();
	private final Map<Integer, Integer> byScan = new HashMap<>();
	/** The lines that were left out, and why. */
	final List<String> problems = new ArrayList<>();

	static KeyMap parse(BufferedReader r, Names names) throws IOException {
		KeyMap map = new KeyMap();
		for (String line; (line = r.readLine()) != null;) {
			int comment = line.indexOf('#');
			if (comment >= 0) line = line.substring(0, comment);
			line = line.trim();
			if (line.isEmpty()) continue;
			String problem = map.add(line, names);
			if (problem != null) map.problems.add(line + ": " + problem);
		}
		return map;
	}

	/** Returns what is wrong with the line, null when it was taken. */
	private String add(String line, Names names) {
		int equals = line.indexOf('=');
		if (equals < 0) return "no =";
		String key = line.substring(0, equals).trim().toUpperCase(Locale.ROOT);
		Integer function = FUNCTIONS.get(line.substring(equals + 1).trim().toLowerCase(Locale.ROOT));
		if (function == null) return "no such function";
		if (key.startsWith("SCAN:")) {
			String scan = key.substring(5).trim();
			// 0 is what keys without a scan code have, so it would mean many keys at once.
			if (!scan.matches("[1-9][0-9]{0,8}")) return "no such scan code";
			// Linux's KEY_BACK, see below.
			if (scan.equals("158")) return "Back cannot be changed";
			byScan.put(Integer.parseInt(scan), function);
			return null;
		}
		int code = names.code(key.startsWith("KEYCODE_") ? key : "KEYCODE_" + key);
		if (code <= KeyEvent.KEYCODE_UNKNOWN) return "no such key";
		// The way out of everything: a wrong file must not lock anyone in.
		if (code == KeyEvent.KEYCODE_BACK) return "Back cannot be changed";
		byCode.put(code, function);
		return null;
	}

	/** The key code whose function the key has here, or one of the functions above. */
	int of(int code, int scan) {
		if (code == KeyEvent.KEYCODE_BACK) return code;
		Integer function = byScan.get(scan);
		if (function == null) function = byCode.get(code);
		return function == null ? code : function;
	}

	int size() {
		return byCode.size() + byScan.size();
	}
}
