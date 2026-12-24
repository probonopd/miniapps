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
import java.util.List;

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
