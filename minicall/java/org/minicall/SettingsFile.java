/*
 * Copyright (c) 2026 Simon Peter
 *
 * SPDX-License-Identifier: MIT
 */
package org.minicall;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The text of minicall.conf. Free of Android classes, so that its test runs on the PC. */
final class SettingsFile {
	private SettingsFile() {
	}

	/** The settings as key and value, in the file's order. */
	static List<String[]> lines(byte[] data) throws IOException {
		List<String[]> kv = new ArrayList<>();
		int n = 0;
		for (String line : new String(data, StandardCharsets.UTF_8).split("\n")) {
			n++;
			// A comment after a value needs a space before its #, so that a password may contain one.
			String l = line.split("\\s+#", 2)[0].trim();
			if (l.isEmpty() || l.startsWith("#")) continue;
			int eq = l.indexOf('=');
			if (eq <= 0) throw new IOException("line " + n + ": key=value expected");
			kv.add(new String[] {l.substring(0, eq).trim(), l.substring(eq + 1).trim()});
		}
		return kv;
	}

	/**
	 * The settings in old with the contacts, TVs and babyphone keys in extra behind them. Without root nobody can read
	 * the settings back from a device, so old is kept byte for byte, and what would change an entry of it is refused.
	 */
	static byte[] add(byte[] old, byte[] extra) throws IOException {
		List<String[]> have = lines(old);
		StringBuilder more = new StringBuilder();
		for (String[] e : lines(extra)) {
			String name = name(e);
			if (name == null) {
				throw new IOException("only contact=, tv= and babyphone-key= can be added, not " + e[0] + "=");
			}
			boolean known = false;
			for (String[] h : have) {
				if (!h[0].equals(e[0]) || !name.equalsIgnoreCase(name(h))) continue;
				if (!h[1].equals(e[1])) throw new IOException(e[0] + "=" + name + " is already there, with another value");
				known = true;
			}
			if (known) continue;
			have.add(e);
			more.append(e[0]).append('=').append(e[1]).append('\n');
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		out.write(old);
		if (more.length() > 0 && old.length > 0 && old[old.length - 1] != '\n') out.write('\n');
		out.write(more.toString().getBytes(StandardCharsets.UTF_8));
		return out.toByteArray();
	}

	/** The broker login: what a login file must give, all of it, and nothing else but its id. */
	private static final List<String> LOGIN_KEYS = Arrays.asList("mqtt-host", "mqtt-port", "mqtt-user",
			"mqtt-password", "mqtt-tls");

	/** The value of key in data, null when it is not there. */
	static String value(byte[] data, String key) throws IOException {
		for (String[] kv : lines(data)) {
			if (kv[0].equals(key)) {
				return kv[1];
			}
		}
		return null;
	}

	/**
	 * The settings in old with the broker login of login in place of theirs. Every other line stays byte for byte,
	 * comments too: without root nobody can read the settings back from a device to repair them. Refused: a login
	 * that is not complete, and settings without a broker login. (A value that this format cannot hold, one with a
	 * " #" in it, is cut when the login is read already; the sender refuses to send such a login, and the login is
	 * tried before it is kept.)
	 */
	static byte[] login(byte[] old, byte[] login) throws IOException {
		Map<String, String> next = new HashMap<>();
		for (String[] kv : lines(login)) {
			if (kv[0].equals("id")) {
				continue;
			}
			if (!LOGIN_KEYS.contains(kv[0])) {
				throw new IOException("only the broker login can be changed this way, not " + kv[0] + "=");
			}
			next.put(kv[0], kv[1]);
		}
		StringBuilder block = new StringBuilder();
		for (String key : LOGIN_KEYS) {
			if (!next.containsKey(key)) {
				throw new IOException(key + "= is missing");
			}
			block.append(key).append('=').append(next.get(key)).append('\n');
		}
		String text = new String(old, StandardCharsets.UTF_8);
		StringBuilder out = new StringBuilder();
		boolean placed = false;
		for (int start = 0; start < text.length(); ) {
			int nl = text.indexOf('\n', start);
			int end = nl < 0 ? text.length() : nl + 1;
			String raw = text.substring(start, end);
			start = end;
			String l = raw.split("\\s+#", 2)[0].trim();
			int eq = l.indexOf('=');
			if (l.startsWith("#") || eq <= 0 || !LOGIN_KEYS.contains(l.substring(0, eq).trim())) {
				out.append(raw);
			} else if (!placed) {
				// Where the old login was: what stands above it in the file keeps its meaning (a heading, a note).
				if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') {
					out.append('\n');
				}
				out.append(block);
				placed = true;
			}
		}
		if (!placed) {
			throw new IOException("the settings have no broker login to replace");
		}
		return out.toString().getBytes(StandardCharsets.UTF_8);
	}

	// The part before the address or key; null for a setting that is there only once.
	private static String name(String[] kv) {
		String v = kv[1];
		switch (kv[0]) {
			case "contact":
			case "tv": return v.substring(0, Math.max(0, v.indexOf('='))).trim();
			case "babyphone-key": return v.split("\\s+")[0];
			default: return null;
		}
	}

	/** Writes the whole file or, when it fails or the power goes, leaves the old one as it was. */
	static void write(File file, byte[] data) throws IOException {
		File next = new File(file.getPath() + ".new");
		try (FileOutputStream out = new FileOutputStream(next)) {
			out.write(data);
			out.getFD().sync();
		}
		if (!next.renameTo(file)) throw new IOException("could not replace " + file);
	}
}
